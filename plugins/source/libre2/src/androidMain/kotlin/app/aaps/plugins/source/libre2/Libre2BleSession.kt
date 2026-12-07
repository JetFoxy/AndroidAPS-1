// GATT sequence adapted from JugglucoNG Libre2GattCallback (GPL-3.0-or-later, (C) 2021 Jaap Korthals
// Altes). The authentication that used to call the vendor library now runs on the ported Kotlin
// crypto in this module. Untested against a sensor.
@file:Suppress("DEPRECATION")

package app.aaps.plugins.source.libre2

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import java.io.IOException
import java.util.UUID

/** Everything a BLE link needs to log in to one sensor. */
internal class Libre2Pairing(
    val uid: ByteArray,
    val patchInfo: ByteArray,
    /** The 10- or 12-byte enable-streaming record; unused for the first generation. */
    val auth: ByteArray,
    val generation2: Boolean,
    /** Sensor time at enable-streaming, in seconds since 2010-01-01; first generation unlock only. */
    val enabledAtSeconds: Long,
    /** Sensor start in seconds since 2010-01-01, or 0 when unknown. */
    val sensorStartSeconds: Long,
    val address: String,
)

/**
 * One BLE link to a sensor. Gen2 authenticates with Speck + CMK over [LOGIN] and decrypts frames;
 * the first generation writes a fixed unlock payload and the frames arrive in clear.
 *
 * [onFrame] receives 46 bytes and whether they are already decrypted (Gen2) or must still go
 * through the legacy BL E cipher (first generation).
 */
@SuppressLint("MissingPermission")
internal class Libre2BleSession(
    private val context: Context,
    private val handler: Handler,
    private val pairing: Libre2Pairing,
    private val reserveCounter: () -> Int,
    private val random: (ByteArray) -> Unit,
    private val onConnected: () -> Unit,
    private val onFrame: (frame: ByteArray, decrypted: Boolean) -> Unit,
    private val onFailure: (Exception) -> Unit,
    /** The sensor rejects our login record; only a fresh NFC scan can pair it again. */
    private val onPairingLost: () -> Unit = {},
    /** The sensor refused our login record once; the client decides when that is final. */
    private val onAuthRejected: () -> Unit = {},
    /** Reason, complete frames and duration of a link that had reached streaming. */
    private val onLinkEnd: (String, Int, Long) -> Unit = { _, _, _ -> },
    private val onStage: (String, Int?, Long) -> Unit = { _, _, _ -> },
) {
    private enum class Stage { CONNECTING, DISCOVERING, LOGIN_NOTIFY, CHALLENGE, PROOF, UNLOCK, RAW_NOTIFY, STREAMING }

    private var stage = Stage.CONNECTING
        set(value) {
            field = value
            onStage(value.name, null, elapsed())
        }

    private var gatt: BluetoothGatt? = null
    private var stopped = false
    private var exchange: Libre2Gen2Exchange? = null
    private var proofPrefix: ByteArray? = null
    private val assembler = Libre2PacketAssembler()
    private var lastCompleteFrameAt = 0L
    private var openedAt = 0L
    private var linkWasUp = false
    private var linkPackets = 0
    private var authRejected = false
    private val deadline = Runnable { checkDeadline() }

    /** Milliseconds since [connect], so a slow first callback can be told from a slow sensor. */
    private fun elapsed(): Long = if (openedAt == 0L) 0L else SystemClock.elapsedRealtime() - openedAt

    fun connect() {
        permitted()
        openedAt = SystemClock.elapsedRealtime()
        val connection = pairing.address
            .let { address -> requireNotNull(deviceFor(address)) { "No Libre2 device for the saved address" } }
            .let { device -> device.connectGatt(context, false, callback, android.bluetooth.BluetoothDevice.TRANSPORT_LE) }
            ?: throw IOException("Cannot open the Libre2 GATT link")
        gatt = connection
        arm(HANDSHAKE_TIMEOUT_MS)
    }

    /** One line per link, so a stream that went quiet can be told from one the sensor dropped. */
    private fun endLink(reason: String) {
        if (!linkWasUp) return
        linkWasUp = false
        onLinkEnd(reason, linkPackets, elapsed())
        linkPackets = 0
    }

    fun close() {
        if (stopped) return
        stopped = true
        endLink("closed")
        handler.removeCallbacks(deadline)
        exchange?.close()
        exchange = null
        assembler.reset()
        val connection = gatt
        gatt = null
        if (connection != null) {
            runCatching { connection.disconnect() }
            runCatching { connection.close() }
        }
    }

    private fun deviceFor(address: String) =
        context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.getRemoteDevice(address)

    private fun permitted() {
        if (Build.VERSION.SDK_INT >= 31 &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Bluetooth connect permission is required")
        }
    }

    private fun arm(ms: Long) {
        handler.removeCallbacks(deadline)
        handler.postDelayed(deadline, ms)
    }

    private fun armStreamDeadline() {
        val remaining = STREAM_TIMEOUT_MS - (SystemClock.elapsedRealtime() - lastCompleteFrameAt)
        arm(remaining.coerceAtLeast(1))
    }

    private fun checkDeadline() {
        if (stopped) return
        when (stage) {
            Stage.STREAMING -> {
                val remaining = STREAM_TIMEOUT_MS - (SystemClock.elapsedRealtime() - lastCompleteFrameAt)
                if (remaining <= 0) fail(IOException("Libre2 watchdog: no complete frame for $STREAM_TIMEOUT_MS ms"))
                else arm(remaining)
            }
            else -> fail(IOException("Libre2 Bluetooth handshake timed out (stage=${stage.name})"))
        }
    }

    private fun dispatch(connection: BluetoothGatt, block: () -> Unit) {
        if (!handler.post {
                if (stopped || connection !== gatt) return@post
                try {
                    permitted()
                    block()
                } catch (error: Exception) {
                    fail(error)
                }
            }
        ) {
            fail(IOException("Libre2 callback could not be dispatched"))
        }
    }

    private fun characteristic(uuid: UUID): BluetoothGattCharacteristic {
        val connection = gatt ?: throw IOException("Libre2 is disconnected")
        return connection.getService(SERVICE)?.getCharacteristic(uuid)
            ?: throw IOException("Libre2 characteristic $uuid is missing")
    }

    private fun write(uuid: UUID, value: ByteArray) {
        val connection = gatt ?: throw IOException("Libre2 is disconnected")
        val target = characteristic(uuid)
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            connection.writeCharacteristic(target, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            target.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            target.value = value
            @Suppress("DEPRECATION")
            connection.writeCharacteristic(target)
        }
        if (!accepted) throw IOException("Libre2 write to $uuid was rejected")
        arm(HANDSHAKE_TIMEOUT_MS)
    }

    private fun subscribe(uuid: UUID) {
        val connection = gatt ?: throw IOException("Libre2 is disconnected")
        val target = characteristic(uuid)
        if (!connection.setCharacteristicNotification(target, true)) {
            throw IOException("Cannot enable Libre2 notifications")
        }
        val descriptor = target.getDescriptor(CCCD) ?: throw IOException("Libre2 notification descriptor is missing")
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            connection.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            connection.writeDescriptor(descriptor)
        }
        if (!accepted) throw IOException("Libre2 notification write was rejected")
        arm(HANDSHAKE_TIMEOUT_MS)
    }

    private fun authenticate(challenge: ByteArray) {
        require(challenge.size == Libre2Gen2Protocol.BLE_CHALLENGE_BYTES) { "Invalid Libre2 security challenge" }
        val provisioning = Libre2Gen2Provisioning.parse(pairing.auth)
            ?: throw IOException("Libre2 enable-streaming record is invalid")
        val slot = provisioning.rootSlot ?: throw IOException("Libre2 root slot ${provisioning.storedRootSlot} is unsupported")
        val session = Libre2Gen2Exchange.open(slot, pairing.uid, ble = true)
            ?: throw IOException("Libre2 sensor key could not be derived")
        exchange?.close()
        exchange = session
        val hostRandom = ByteArray(Libre2Gen2Protocol.RANDOM_BYTES).also(random)
        val payload = session.buildBleRequest(provisioning, challenge, hostRandom)
            ?: throw IOException("Libre2 BLE authentication challenge was rejected")
        require(payload.size == Libre2Gen2Protocol.AUTH_REQUEST_BYTES) { "Invalid Libre2 security request" }
        proofPrefix = null
        stage = Stage.PROOF
        write(LOGIN, payload)
    }

    private fun acceptProof(proof: ByteArray) {
        val session = exchange ?: throw IOException("Libre2 authentication was not started")
        if (!session.acceptAuthentication(proof)) {
            authRejected = true
            throw IOException("Libre2 rejected BLE authentication")
        }
        stage = Stage.RAW_NOTIFY
        subscribe(RAW)
    }

    private fun notify(uuid: UUID, value: ByteArray, receivedAt: Long) {
        if (uuid == LOGIN && pairing.generation2) {
            when (stage) {
                Stage.CHALLENGE -> authenticate(value)
                Stage.PROOF -> {
                    if (value.size == 7) {
                        require(proofPrefix == null) { "Duplicate Libre2 security fragment" }
                        proofPrefix = value
                    } else {
                        require(value.size == 18 && proofPrefix != null) { "Invalid Libre2 security fragment sequence" }
                        acceptProof(proofPrefix!! + value)
                        proofPrefix = null
                    }
                }
                else -> Unit
            }
            return
        }
        if (uuid != RAW || stage != Stage.STREAMING) return
        val packet = assembler.accept(value, receivedAt) ?: return
        ++linkPackets
        lastCompleteFrameAt = receivedAt
        armStreamDeadline()
        if (!pairing.generation2) {
            onFrame(packet, false)
            return
        }
        val session = exchange ?: throw IOException("Libre2 link has no session key")
        val decrypted = session.decryptBleFrame(packet) ?: throw IOException("Libre2 BLE frame decryption failed")
        onFrame(decrypted, true)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(connection: BluetoothGatt, status: Int, newState: Int) = dispatch(connection) {
            onStage(stage.name, status, elapsed())
            // Juggluco resets the pairing when a first-generation link dies right after enable-data
            // and no frame ever arrived; that is the sensor refusing the stored unlock record.
            if (status == STATUS_REMOTE_TERMINATED && !pairing.generation2 && linkPackets == 0) {
                pairingLost()
                return@dispatch
            }
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                throw IOException("Libre2 Bluetooth disconnected (status=$status, stage=${stage.name})")
            }
            if (newState == BluetoothProfile.STATE_CONNECTED && stage == Stage.CONNECTING) {
                stage = Stage.DISCOVERING
                if (!connection.discoverServices()) throw IOException("Cannot discover Libre2 services")
                arm(HANDSHAKE_TIMEOUT_MS)
            }
        }

        override fun onServicesDiscovered(connection: BluetoothGatt, status: Int) = dispatch(connection) {
            onStage(stage.name, status, elapsed())
            if (stage != Stage.DISCOVERING) return@dispatch
            if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("Libre2 service discovery failed")
            characteristic(LOGIN)
            characteristic(RAW)
            if (pairing.generation2) {
                stage = Stage.LOGIN_NOTIFY
                subscribe(LOGIN)
            } else {
                val key = Libre2Gen1Crypto.streamingUnlockPayload(
                    pairing.uid, pairing.patchInfo, pairing.enabledAtSeconds.toInt(), reserveCounter(),
                ) ?: throw IOException("Libre2 unlock payload could not be built")
                stage = Stage.UNLOCK
                write(LOGIN, key)
            }
        }

        override fun onDescriptorWrite(connection: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = dispatch(connection) {
            onStage(stage.name, status, elapsed())
            if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("Libre2 notification setup failed")
            when {
                descriptor.characteristic.uuid == LOGIN && stage == Stage.LOGIN_NOTIFY -> {
                    stage = Stage.CHALLENGE
                    write(LOGIN, byteArrayOf(0x20))
                }
                descriptor.characteristic.uuid == RAW && stage == Stage.RAW_NOTIFY -> {
                    stage = Stage.STREAMING
                    linkWasUp = true
                    lastCompleteFrameAt = SystemClock.elapsedRealtime()
                    connection.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
                    armStreamDeadline()
                    onConnected()
                }
            }
        }

        override fun onCharacteristicWrite(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) = dispatch(connection) {
            onStage(stage.name, status, elapsed())
            if (status != BluetoothGatt.GATT_SUCCESS) {
                // A rejected unlock write is the sensor refusing the stored login record.
                if (stage == Stage.UNLOCK) authRejected = true
                throw IOException("Libre2 GATT write failed")
            }
            if (characteristic.uuid == LOGIN && stage == Stage.UNLOCK) {
                stage = Stage.RAW_NOTIFY
                subscribe(RAW)
            }
        }

        @Deprecated("Required on API levels without the value overload")
        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val value = characteristic.value?.copyOf() ?: return
            val receivedAt = SystemClock.elapsedRealtime()
            dispatch(connection) { notify(characteristic.uuid, value, receivedAt) }
        }

        override fun onCharacteristicChanged(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf()
            val receivedAt = SystemClock.elapsedRealtime()
            dispatch(connection) { notify(characteristic.uuid, copy, receivedAt) }
        }
    }

    private fun fail(error: Exception) {
        if (stopped) return
        val rejected = authRejected
        authRejected = false
        endLink(error.message ?: "failed")
        close()
        // Only a rejected login counts: a radio problem must not drop the pairing.
        if (rejected) onAuthRejected() else onFailure(error)
    }

    private fun pairingLost() {
        if (stopped) return
        endLink("pairing lost")
        close()
        onPairingLost()
    }

    companion object {
        /** The stream watchdog window from JugglucoNG PR #937. */
        private const val STREAM_TIMEOUT_MS = 150_000L
        private const val STATUS_REMOTE_TERMINATED = 19
        private const val HANDSHAKE_TIMEOUT_MS = 30_000L
        private val SERVICE = UUID.fromString("0000fde3-0000-1000-8000-00805f9b34fb")
        private val LOGIN = UUID.fromString("0000f001-0000-1000-8000-00805f9b34fb")
        private val RAW = UUID.fromString("0000f002-0000-1000-8000-00805f9b34fb")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
