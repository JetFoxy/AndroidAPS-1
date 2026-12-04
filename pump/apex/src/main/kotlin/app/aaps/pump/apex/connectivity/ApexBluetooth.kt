package app.aaps.pump.apex.connectivity

import app.aaps.pump.apex.interfaces.ApexBluetoothCallback
import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ActivityCompat
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.utils.toHex
import app.aaps.pump.apex.ApexDriverStatus
import app.aaps.pump.apex.ApexTrace
import app.aaps.pump.apex.R
import app.aaps.pump.apex.connectivity.commands.device.DeviceCommand
import app.aaps.pump.apex.connectivity.commands.device.SetBluetoothPassword
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import app.aaps.pump.apex.utils.keys.ApexStringKey
import java.util.UUID
import java.util.concurrent.Executors
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@SingleIn(AppScope::class)
class ApexBluetooth @Inject constructor(
    val aapsLogger: AAPSLogger,
    val preferences: Preferences,
    val context: Context,
    val uiInteraction: UiInteraction,
    val apexDriverStatus: ApexDriverStatus,
    val notificationManager: NotificationManager,
    private val apexTrace: ApexTrace,
) : ApexBluetoothIO {
    /** Phase 0 state snapshot for this layer — see [ApexTrace]. */
    private val traceState: String
        get() = "ble=${_status.name} gatt=${if (bluetoothGatt != null) "y" else "-"}" +
            " connId=$connectionId failures=$consecutiveConnectFailures"

    private fun trace(event: String, detail: String = "") = apexTrace.event(event, traceState, detail)

    companion object {
        private val READ_SERVICE = ParcelUuid.fromString("0000FFE0-0000-1000-8000-00805F9B34FB")
        private val WRITE_SERVICE = ParcelUuid.fromString("0000FFE5-0000-1000-8000-00805F9B34FB")

        private val READ_UUID = UUID.fromString("0000FFE4-0000-1000-8000-00805F9B34FB")
        private val WRITE_UUID = UUID.fromString("0000FFE9-0000-1000-8000-00805F9B34FB")
        private val CCC_UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

        private const val WRITE_DELAY_MS = 1500

        /** How long to wait for the pump's answer on `0xFFC2` before falling back — see [beginAuth]. */
        private const val AUTH_ANSWER_TIMEOUT_MS = 5000L

        /**
         * What [send] should log for one outgoing chunk. [SetBluetoothPassword]'s own `toString()`
         * already redacts to `******`, but that string is never what reached the log here — this
         * call site logged the raw serialized bytes directly, which for that one command embeds the
         * new password's digits in plain hex. Every other command's bytes are not a secret and are
         * logged as-is, unchanged.
         */
        @androidx.annotation.VisibleForTesting
        fun loggableChunk(command: DeviceCommand, chunk: ByteArray): String =
            if (command is SetBluetoothPassword) "<redacted: ${command}>" else chunk.toHex()
    }

    private val bluetoothAdapter = context.getSystemService(BluetoothManager::class.java).adapter
    private var callback: ApexBluetoothCallback? = null

    // Dedicated pool, not shared with ApexService's serviceScope: this class is @Singleton and
    // must outlive any single ApexService instance, but dispatching callback?.onConnect() here
    // can run ApexService's blocking handshake I/O (~110s worst case per the comment on
    // ApexService.apexDispatcher), so it needs its own unbounded pool rather than a bounded or
    // shared one. Same Phase 1 fix as ApexService.apexDispatcher — see [shutdown].
    private val bleDispatcher = Executors.newCachedThreadPool { r -> Thread(r, "ApexBluetooth-worker") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + bleDispatcher)
    private var connectTimeoutJob: Job? = null
    private var scanTimeoutJob: Job? = null

    /** Called from [app.aaps.pump.apex.ApexService.onDestroy]. */
    fun shutdown() {
        scope.cancel()
        bleDispatcher.close()
    }

    private var bluetoothDevice: BluetoothDevice? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var readCharacteristic: BluetoothGattCharacteristic? = null
    private var authWriteCharacteristic: BluetoothGattCharacteristic? = null
    private var authNotifyCharacteristic: BluetoothGattCharacteristic? = null
    private var authTimeoutJob: Job? = null

    /**
     * Whether this connection's password handshake has already reached a conclusion — either the
     * pump answered, or [beginAuth]'s watchdog gave up on it. Guards against the verdict and the
     * watchdog both subscribing to the data characteristic. Reset per connection in onMtuChanged.
     */
    @Volatile private var authResolved = false

    /**
     * Set when [onAuthVerdict] sees [PasswordAuth.Verdict.REJECTED], cleared once the following
     * data-notification subscription resolves. A rejected FFC0 verdict is not, by itself, proof
     * the pump's data channel is actually gated by it — a 2026-09-09 field capture (a generic BLE
     * client doing no FFC0 handshake at all) showed the data-notify CCCD subscribing and streaming
     * real command responses on a pump that had just rejected this exact handshake. So a rejection
     * no longer disconnects outright; it proceeds to [enableDataNotifications] exactly like the
     * no-answer fallback, and the string resource here is only shown to the user if that
     * subscription is *itself* refused — see the `onDescriptorWrite` handling for `READ_UUID`.
     */
    @Volatile private var pendingPasswordRejectionMessage: Int? = null

    // The rejection message never changes between attempts; re-posting it on every retry only
    // spams the notification shade (2026-11-21 field log: 858 posts in 2h during a pump-side
    // auth lockout). A cooldown keeps one instance on screen while retries continue silently.
    private val passwordNoticeGate = PasswordNoticeGate()

    private var mtu: Int = 512

    private val readMutex = Any()
    private var lastCommand: PumpCommand? = null

    // The ApexBluetoothIO surface: since the Phase 2 actor cutover this is the sole inbound path
    // — ApexCommandActor collects `incoming` directly, and ApexBluetoothCallback no longer has an
    // onPumpCommand for onPumpData() to also call.
    //
    // UNLIMITED + trySend is mandatory, not a tuning choice: onPumpData() runs on the Bluetooth
    // stack's own callback thread inside synchronized(readMutex), so a suspending emit there would
    // park that thread under the monitor — a deadlock class this driver has never had (plan doc, A5).
    private val incomingChannel = Channel<PumpCommand>(Channel.UNLIMITED)
    override val incoming: Flow<PumpCommand> = incomingChannel.receiveAsFlow()

    private val connectedState = MutableStateFlow(false)
    override val connected: Flow<Boolean> = connectedState.asStateFlow()

    // Single write point for the status, so connectedState can never drift out of sync with it —
    // there are 11 assignment sites and a per-site update would only need one of them missed.
    @Volatile private var statusBacking: Status = Status.DISCONNECTED
    private var _status: Status
        get() = statusBacking
        set(value) {
            statusBacking = value
            connectedState.value = value == Status.CONNECTED
        }

    // Tracks consecutive onConnect() failures (e.g. Get Version timeout).
    // After 3 failures we clear the cached BT address to force a fresh scan and
    // a new GATT client_if — this clears stale Android GATT state accumulated
    // from many rapid reconnect cycles.
    private var consecutiveConnectFailures = 0

    fun markConnectSuccess() { consecutiveConnectFailures = 0 }

    fun markConnectFailed() {
        consecutiveConnectFailures++
        aapsLogger.warn(LTag.PUMPBTCOMM, "onConnect failed (consecutive: $consecutiveConnectFailures)")
        if (consecutiveConnectFailures >= 3) {
            consecutiveConnectFailures = 0
            trace("connect.failureStreak.reset", "clearing cached BT address")
            aapsLogger.error(LTag.PUMPBTCOMM, "3 consecutive onConnect failures — clearing BT address to force fresh scan")
            preferences.put(ApexStringKey.BluetoothAddress, "")
        }
    }

    val status: Status
        get() = _status

    /** Timestamp of the last traffic in either direction; [send] paces writes off it. */
    private var prevCommandMs = SystemClock.uptimeMillis()

    // Phase 2 commit 1: real Mutex, actually withLock()ed everywhere (previously an Any() JVM
    // monitor — see ponytail's history on this line). A Mutex is NOT reentrant like a JVM monitor
    // was, so every acquisition site was audited for nested re-entry before this swap: none of the
    // 8 sites call back into connectionLock while already holding it. Sites already running inside
    // an ApexBluetooth coroutine (`scope.launch{}`) use plain withLock(); sites on a raw callback
    // thread (GATT/scan callbacks) or a non-suspend caller (send/connect/disconnect, still called
    // synchronously from ApexService — that cutover is Phase 2's actor commit, not this one) wrap
    // withLock() in runBlocking{}, identical blocking-the-caller-thread behaviour to the old
    // synchronized() block, just on the new lock type. See doc/APEX_CONCURRENCY_REWRITE_PLAN.md, A4.
    private val connectionLock = Mutex()
    private var connectionId: Int = 0

    fun setCallback(callback: ApexBluetoothCallback) {
        this.callback = callback
    }

    /**
     * Push the write-pacing clock forward on inbound data, so [send] leaves [WRITE_DELAY_MS]
     * after the pump's last packet — not just after our last write. Matters while the pump is
     * streaming chunked history at us.
     *
     * ponytail: this used to be guarded by `if (!connectionLock.isLocked)`, but connectionLock was
     * a kotlinx Mutex that nothing ever lock()ed, so isLocked was permanently false and the guard
     * never fired. Behaviour below is therefore exactly what has been running on real pumps since
     * 2025-04; the guard is dropped rather than made live, which would be an untested timing change.
     */
    private fun tickDelay() {
        prevCommandMs = SystemClock.uptimeMillis()
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    override suspend fun send(command: DeviceCommand) = connectionLock.withLock {
        if (checkBT())  {
            aapsLogger.error(LTag.PUMPBTCOMM, "Tried to invoke command but BT is not ready")
            return@withLock
        }
        if (status != Status.CONNECTED) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Tried to invoke command but pump is disconnected")
            return@withLock
        }
        if (writeCharacteristic == null) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Tried to invoke command but the write characteristic is null")
            return@withLock
        }
        if (bluetoothGatt == null) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Tried to invoke command but GATT is null")
            return@withLock
        }

        // Now a real delay() (Phase 2 actor cutover, A4 option 2): send() is suspend and the only
        // caller is the actor's single consumer coroutine, so the write-pacing wait no longer
        // blocks a synchronized ApexService thread. prevCommandMs stays owned here — tickDelay()
        // also advances it from inbound data on the BLE callback thread.
        val delta = WRITE_DELAY_MS - SystemClock.uptimeMillis() + prevCommandMs
        if (delta > 0) delay(delta)
        prevCommandMs = SystemClock.uptimeMillis()

        val data = command.serialize()
        var start = 0
        while (start < data.size) {
            val end = min(start + mtu, data.size)
            val chunk = data.copyOfRange(start, end)

            aapsLogger.debug(LTag.PUMPBTCOMM, "DEVICE[$start] -> ${loggableChunk(command, chunk)}")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                bluetoothGatt!!.writeCharacteristic(
                    writeCharacteristic!!,
                    chunk,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            } else {
                writeCharacteristic!!.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                writeCharacteristic!!.setValue(chunk)
                bluetoothGatt!!.writeCharacteristic(writeCharacteristic!!)
            }

            start = end
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(): Unit = runBlocking { connectionLock.withLock {
        if (_status != Status.DISCONNECTED) {
            aapsLogger.debug(LTag.PUMPBTCOMM, "Already connecting! Ignoring repeated request")
            return@withLock trace("connect.ignored.notDisconnected")
        }

        trace("connect.request")
        aapsLogger.debug(LTag.PUMPBTCOMM, "Connect")
        if (checkBT()) return@withLock trace("connect.abort.noPermission")
        _status = Status.CONNECTING
        connectionId++
        if (preferences.get(ApexStringKey.BluetoothAddress).isNotEmpty()) return@withLock reconnect()

        // Use device-name filter (includes serial) when serial is known, so we
        // never pick up a different APEX pump nearby after a BT address reset.
        val serial = preferences.get(ApexStringKey.SerialNumber)
        val filters = if (serial.isNotEmpty()) scanFilters() else genericScanFilters()
        aapsLogger.debug(LTag.PUMPBTCOMM, "Scan started (serial=${serial.ifEmpty { "unknown" }})")
        bluetoothAdapter.bluetoothLeScanner?.startScan(filters, scanSettings, scanCallback)
        startScanTimeout()
    } }

    // Mirrors setupGatt()'s connectTimeoutJob: the scan phase otherwise waits on
    // onScanResult/onScanFailed forever if the BLE stack never calls either back (a real,
    // field-observed 14-minute stall, see the 2026-08-18 incident in
    // doc/APEX_CONCURRENCY_REWRITE_PLAN.md — connect()'s own "already connecting" guard means
    // nothing else can break that deadlock). bluetoothGatt == null is the signal we're still in
    // the scan sub-phase and haven't moved on to setupGatt() (which has its own watchdog).
    private fun startScanTimeout() {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = scope.launch {
            delay(25000)
            if (status == Status.CONNECTING && bluetoothGatt == null) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Connecting | Timed out waiting for scan result")
                trace("scan.timeout", "after=25000ms")
                connectionLock.withLock {
                    stopScan()
                    _status = Status.DISCONNECTED
                }
                scope.launch { callback?.onDisconnect() }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect(): Unit = runBlocking { connectionLock.withLock {
        aapsLogger.debug(LTag.PUMPBTCOMM, "Disconnecting")
        apexDriverStatus.updateConnectionState(ApexDriverStatus.ConnectionState.Disconnecting)
        scanTimeoutJob?.cancel()
        stopScan()
        if (bluetoothGatt != null) {
            closeGatt()
            // State and onDisconnect() are signalled via the GATT STATE_DISCONNECTED callback.
        } else {
            _status = Status.DISCONNECTED
            apexDriverStatus.updateConnectionState(ApexDriverStatus.ConnectionState.Disconnected)
        }
    } }

    private fun checkBT(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            val msg = context.getString(app.aaps.core.ui.R.string.need_connect_permission)
            notificationManager.post(
                NotificationId.BLUETOOTH_PERMISSION_MISSING,
                msg,
                level = NotificationLevel.IMPORTANT)
            aapsLogger.error(LTag.PUMPBTCOMM, "No Bluetooth permission!")
            return true
        }

        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ||
            ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            val msg = context.getString(app.aaps.core.ui.R.string.location_permission_not_granted)
            notificationManager.post(
                NotificationId.BLUETOOTH_PERMISSION_MISSING,
                msg,
                level = NotificationLevel.IMPORTANT)
            aapsLogger.error(LTag.PUMPBTCOMM, "No coarse/fine location permission!")
            return true
        }

        if (bluetoothAdapter == null) {
            aapsLogger.error(LTag.PUMPBTCOMM, "No Bluetooth adapter!")
            return true
        }
        return false
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun reconnect() {
        aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Setting up GATT")
        apexDriverStatus.updateConnectionState(ApexDriverStatus.ConnectionState.Connecting)
        bluetoothDevice = bluetoothAdapter!!.getRemoteDevice(preferences.get(ApexStringKey.BluetoothAddress))
        setupGatt()
    }

    @SuppressLint("MissingPermission")
    private fun setupGatt() {
        // Do not allow multiple GATTs
        if (bluetoothGatt != null) closeGatt()
        bluetoothGatt = bluetoothDevice!!.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)

        if (bluetoothGatt == null) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Connecting | Failed to set up GATT")
            _status = Status.DISCONNECTED
            return
        }

        // Cancel-and-replace instead of the old prevConnId staleness check (same pattern
        // ApexService.heartbeatJob/unreachableWatchdogJob use) — a fresh setupGatt() call always
        // supersedes any timeout still pending from a previous one.
        connectTimeoutJob?.cancel()
        connectTimeoutJob = scope.launch {
            delay(25000)

            if (status == Status.CONNECTING) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Connecting | Timed out setting up GATT")
                trace("gatt.connectTimeout", "after=25000ms")
                connectionLock.withLock { closeGatt() }
                // Android may not deliver STATE_DISCONNECTED for phantom connections (device
                // never responded to the GATT connect request). Fire onDisconnect() directly
                // so the reconnect loop always restarts after a timeout. If STATE_DISCONNECTED
                // does arrive later, Case C in the callback fires a second onDisconnect() which
                // is safe — the second call is idempotent under existing guards.
                scope.launch { callback?.onDisconnect() }
            }
        }
    }

    private fun onPumpData(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        aapsLogger.debug(LTag.PUMPBTCOMM, "PUMP <- ${value.toHex()}")
        tickDelay()
        when (characteristic.uuid) {
            PasswordAuth.NOTIFY_UUID -> onAuthVerdict(value)

            READ_UUID -> synchronized(readMutex) {
                // Update command or create new one
                if (lastCommand?.isCompleteCommand() == false) {
                    lastCommand!!.update(value)
                } else if (value.size > PumpCommand.MIN_SIZE) {
                    lastCommand = if (value[0] == PumpCommand.MARKER) {
                        PumpCommand(value)
                    } else {
                        // Doesn't start on a frame boundary — look for one inside this same
                        // notification rather than parsing from the wrong offset (which verify()
                        // would very likely, but not certainly, catch anyway).
                        val offset = PumpCommand.findMarker(value)
                        if (offset in 1 until value.size && value.size - offset > PumpCommand.MIN_SIZE) {
                            aapsLogger.warn(LTag.PUMPBTCOMM, "Resyncing on marker byte, dropping $offset leading byte(s)")
                            PumpCommand(value.copyOfRange(offset, value.size))
                        } else {
                            aapsLogger.error(LTag.PUMPBTCOMM, "Got ${value.size} byte(s) with no marker byte — discarding")
                            null
                        }
                    }
                } else {
                    aapsLogger.error(LTag.PUMPBTCOMM, "Got invalid command of length ${value.size}")
                }

                while (lastCommand != null && lastCommand!!.isCompleteCommand()) {
                    if (!lastCommand!!.verify()) {
                        aapsLogger.error(LTag.PUMPBTCOMM, "[${lastCommand!!.id?.name}] Command checksum is invalid! Expected ${lastCommand!!.checksum.toHex()}")
                        return
                    }

                    incomingChannel.trySend(lastCommand!!)  // see the incoming/UNLIMITED note above
                    lastCommand = lastCommand!!.trailing
                }
            }
        }
    }

    /**
     * The firmware the user has pinned in settings, or [FirmwareVersion.AUTO] if the stored value
     * is not a name this build knows. `valueOf` throws on an unknown name, and this runs on the
     * Bluetooth stack's callback thread where an escaping exception would take out the callback
     * rather than surface anywhere useful — a preference written by a newer build and then rolled
     * back is enough to hit it.
     */
    private fun pinnedFirmware(): FirmwareVersion {
        val stored = preferences.get(ApexStringKey.FirmwareVer)
        return FirmwareVersion.entries.find { it.name == stored } ?: FirmwareVersion.AUTO
    }

    /**
     * Step one of the `0xFFC0` handshake: subscribe to the answer characteristic. The password
     * itself goes out from onDescriptorWrite once this CCCD write is acknowledged — writing it
     * before we are subscribed would race the pump's answer.
     */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun beginAuth(gatt: BluetoothGatt) {
        val notify = authNotifyCharacteristic ?: return
        aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Password service present, subscribing to auth notifications")
        gatt.setCharacteristicNotification(notify, true)
        val ccc = notify.getDescriptor(CCC_UUID)
        if (ccc == null) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Auth notify characteristic has no CCC descriptor")
            disconnect()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(ccc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            ccc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(ccc)
        }

        // A pump that exposes FFC0 but never answers on it must not be left hanging until the
        // 25-second connect watchdog kills the link and the reconnect loop starts over — that is
        // the very failure mode this change exists to remove, and inflicting it on a pump that
        // simply predates authorisation would be a regression. On silence, fall back to exactly
        // the old behaviour, five seconds later. A rejection is different: it is a definite
        // answer, and onAuthVerdict still disconnects on it.
        //
        // Cancel-and-replace, same idiom as connectTimeoutJob. Deliberately does not take
        // connectionLock: the Mutex is not reentrant and enableDataNotifications does not need it.
        authTimeoutJob?.cancel()
        authTimeoutJob = scope.launch {
            delay(AUTH_ANSWER_TIMEOUT_MS)
            if (authResolved) return@launch
            if (bluetoothGatt !== gatt) return@launch
            authResolved = true
            aapsLogger.warn(LTag.PUMPBTCOMM, "No password answer in ${AUTH_ANSWER_TIMEOUT_MS}ms — pump likely predates authorisation, subscribing anyway")
            trace("auth.noAnswer", "after=${AUTH_ANSWER_TIMEOUT_MS}ms")
            enableDataNotifications(gatt)
        }
    }

    /**
     * Step two: write the password. Twelve ASCII bytes, the six digits repeated — see [PasswordAuth].
     */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun writeAuthPassword(gatt: BluetoothGatt) {
        val characteristic = authWriteCharacteristic ?: return
        val payload = PasswordAuth.buildPayload(preferences.get(ApexStringKey.BluetoothPassword))
        // Deliberately not logged as bytes: this is the user's pump password.
        aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Writing pump password (${payload.size} bytes)")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(characteristic, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        } else {
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            characteristic.setValue(payload)
            gatt.writeCharacteristic(characteristic)
        }
    }

    /**
     * Step four (three is the pump's answer): the original behaviour — subscribe to the data
     * characteristic. Reached either straight from onMtuChanged when the pump exposes no password
     * service, or from an accepted verdict.
     */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun enableDataNotifications(gatt: BluetoothGatt) {
        aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Requesting data notifications")
        gatt.setCharacteristicNotification(readCharacteristic, true)
        val ccc = readCharacteristic!!.getDescriptor(CCC_UUID)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(ccc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            ccc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            gatt.writeDescriptor(ccc)
        }
    }

    /**
     * The pump's answer to the password write. Acceptance proceeds straight to the `0xFFE4`
     * subscription; a rejection does too — it is not, on its own, proof that subscription will
     * fail (see [pendingPasswordRejectionMessage]'s doc for the 2026-09-09 field evidence). Only a
     * subsequent refusal of the `0xFFE4` CCCD write itself is treated as confirmed protection.
     */
    private fun onAuthVerdict(value: ByteArray) {
        val gatt = bluetoothGatt
        if (gatt == null) {
            aapsLogger.debug(LTag.PUMPBTCOMM, "Auth verdict arrived with no active GATT — ignoring")
            return
        }
        if (authResolved) {
            // The watchdog already gave up and subscribed, or a verdict was already acted on.
            // Acting twice would issue a second CCCD write on a link that is already past this.
            aapsLogger.debug(LTag.PUMPBTCOMM, "Auth verdict arrived after the handshake was already resolved — ignoring")
            return
        }
        authResolved = true
        when (PasswordAuth.parseVerdict(value)) {
            PasswordAuth.Verdict.ACCEPTED  -> {
                aapsLogger.debug(LTag.PUMPBTCOMM, "Pump password accepted")
                trace("auth.accepted")
                notificationManager.dismiss(NotificationId.WRONG_PUMP_PASSWORD)
                // Whatever path got here worked, so any pending fallback bookkeeping is stale.
                preferences.put(ApexBooleanKey.BluetoothPasswordAlternateTried, false)
                enableDataNotifications(gatt)
            }

            PasswordAuth.Verdict.REJECTED  -> {
                // Two very different situations reach this branch, and telling them apart is the
                // difference between an actionable message and a dead end. A pump leaves the
                // factory on DEFAULT_PIN; the official client authorises with that on its first
                // connection and then writes a password of its own choosing (35/A1/35), after
                // which the pump shows it as "B/P" on its own status screen. So a rejection while
                // we are still sending the default means the pump has been claimed by the
                // official client and the user has to read that number off the pump — not that
                // they typed something wrong.
                val sentDefault = PasswordAuth.normalisePin(preferences.get(ApexStringKey.BluetoothPassword)) == PasswordAuth.DEFAULT_PIN
                val autoSet = preferences.get(ApexBooleanKey.BluetoothPasswordAutoSet)
                aapsLogger.error(LTag.PUMPBTCOMM, "Pump rejected the Bluetooth password (default sent: $sentDefault, auto-set: $autoSet)")
                trace("auth.rejected", "sentDefault=$sentDefault autoSet=$autoSet")

                if (autoSet && !sentDefault) {
                    // We generated this password and wrote it ourselves, and the pump has never
                    // heard of it. Before assuming the write never landed, try the one other thing
                    // it could plausibly hold: the literal wire payload, in case this pump's
                    // firmware stores the change write verbatim instead of subtracting the offset
                    // back off (see PasswordAuth.literalCandidate — never captured on an Apex pump,
                    // this is a cheap one-time hedge, not a confirmed firmware quirk). Only after
                    // that also fails do we conclude the write never landed and revert to the
                    // factory default. Silent on purpose: nothing here needs the user, and both
                    // steps retry automatically on the next connection.
                    if (!preferences.get(ApexBooleanKey.BluetoothPasswordAlternateTried)) {
                        val currentPin = PasswordAuth.normalisePin(preferences.get(ApexStringKey.BluetoothPassword))
                        val alternate = PasswordAuth.literalCandidate(currentPin)
                        aapsLogger.warn(LTag.PUMPBTCOMM, "Password we set ourselves was refused — trying the literal payload as a fallback before reverting to the default")
                        trace("auth.rejected.alternate")
                        preferences.put(ApexStringKey.BluetoothPassword, alternate)
                        preferences.put(ApexBooleanKey.BluetoothPasswordAlternateTried, true)
                    } else {
                        aapsLogger.warn(LTag.PUMPBTCOMM, "Password we set ourselves was refused — the write never landed; reverting to the default")
                        trace("auth.rejected.rollback")
                        preferences.put(ApexStringKey.BluetoothPassword, PasswordAuth.DEFAULT_PIN)
                        preferences.put(ApexBooleanKey.BluetoothPasswordAutoSet, false)
                        preferences.put(ApexBooleanKey.BluetoothPasswordAlternateTried, false)
                    }
                }

                // Do not disconnect on this alone — see pendingPasswordRejectionMessage's doc.
                // Proceed exactly like the no-answer fallback; onDescriptorWrite's status check on
                // the data-notify CCCD write is what actually confirms whether this pump gates its
                // data channel on FFC0 at all.
                pendingPasswordRejectionMessage =
                    if (sentDefault) R.string.apex_bt_password_required else R.string.apex_wrong_bt_password
                enableDataNotifications(gatt)
            }

            PasswordAuth.Verdict.MALFORMED -> {
                aapsLogger.error(LTag.PUMPBTCOMM, "Malformed auth answer of length ${value.size}")
                trace("auth.malformed", "len=${value.size}")
                disconnect()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        aapsLogger.debug(LTag.PUMPBTCOMM, "Scan stopped")
        bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        aapsLogger.debug(LTag.PUMPBTCOMM, "Closing GATT")

        // Disconnect first, then clear Android's GATT attribute cache.
        // refresh() must be called after disconnect() so the BLE stack has already
        // released the connection before we wipe the service-discovery cache.
        // 300ms after refresh() mirrors Blueberry's timing and gives the stack time
        // to fully process the cache clear before a new connectGatt() is issued.
        bluetoothGatt?.disconnect()
        try {
            bluetoothGatt?.javaClass?.getMethod("refresh")?.invoke(bluetoothGatt)
        } catch (_: Exception) {}
        // Stays SystemClock.sleep. closeGatt() is called from onConnectionStateChange's Case A
        // on the Bluetooth stack's own callback thread, inside a runBlocking { connectionLock.
        // withLock {} } (see below) — a real delay() there would still block that thread exactly
        // like this sleep does, so there's no payoff to converting until closeGatt() itself needs
        // to be suspend, which is Phase 2's actor commit, not this one.
        SystemClock.sleep(300)
        bluetoothGatt?.close()
        authTimeoutJob?.cancel()
        authWriteCharacteristic = null
        authNotifyCharacteristic = null
        pendingPasswordRejectionMessage = null
        bluetoothGatt = null
        _status = Status.DISCONNECTED
    }

    @SuppressLint("MissingPermission")
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt?, status: Int, newState: Int) {
            super.onConnectionStateChange(gatt, status, newState)
            when (newState) {
                BluetoothGatt.STATE_DISCONNECTING -> {
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Disconnecting")
                }
                BluetoothGatt.STATE_DISCONNECTED -> {
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Disconnected (status=$status)")

                    // Status 147 (0x93) typically means device already connected elsewhere.
                    // Clear stored BT address to force rediscovery.
                    if (status == 147 && preferences.get(ApexStringKey.BluetoothAddress).isNotEmpty()) {
                        aapsLogger.warn(LTag.PUMPBTCOMM, "Device already connected elsewhere (status 147). Clearing stored BT address and will rediscover pump.")
                        preferences.put(ApexStringKey.BluetoothAddress, "")
                    }

                    // Three-way check to correctly handle concurrent disconnect/reconnect scenarios:
                    //
                    //  Case A — bluetoothGatt == gatt (normal disconnect):
                    //    This GATT is still current. Close it and signal the service.
                    //
                    //  Case B — bluetoothGatt != null && bluetoothGatt != gatt (new GATT racing):
                    //    disconnect(isReconnect=true) closed the old GATT and immediately called
                    //    connect(), which set up a NEW GATT before this callback could run.
                    //    Don't close or signal onDisconnect: the new connection is in progress.
                    //
                    //  Case C — bluetoothGatt == null (closeGatt() already ran externally):
                    //    Either the 25-second connect-timeout thread called closeGatt(), or
                    //    disconnect() ran under its own lock before this callback arrived.
                    //    _status is already DISCONNECTED; still signal the service so it restarts
                    //    the reconnect loop (without this, the 25s timeout leaves no spawnLoop).
                    runBlocking { connectionLock.withLock {
                        trace(
                            "gatt.disconnected",
                            "status=$status case=" + when {
                                bluetoothGatt == gatt -> "A-current"
                                bluetoothGatt != null -> "B-staleNewGattActive"
                                else -> "C-afterExternalClose"
                            }
                        )
                        when {
                            bluetoothGatt == gatt -> {
                                apexDriverStatus.updateConnectionState(ApexDriverStatus.ConnectionState.Disconnected)
                                closeGatt()  // sets _status = DISCONNECTED
                                // launch{} doesn't suspend the caller, so calling it from under
                                // connectionLock is safe — only delay() inside the lock would not be.
                                scope.launch { callback?.onDisconnect() }
                            }
                            bluetoothGatt != null -> {
                                aapsLogger.debug(LTag.PUMPBTCOMM, "Stale GATT callback — new GATT already active, ignoring")
                            }
                            else -> {
                                aapsLogger.debug(LTag.PUMPBTCOMM, "GATT callback after external closeGatt() — signalling service")
                                apexDriverStatus.updateConnectionState(ApexDriverStatus.ConnectionState.Disconnected)
                                scope.launch { callback?.onDisconnect() }
                            }
                        }
                    } }
                }
                BluetoothGatt.STATE_CONNECTING -> {
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting")
                }
                BluetoothGatt.STATE_CONNECTED -> {
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Connected, discovering services")
                    _status = Status.CONNECTING
                    bluetoothGatt?.discoverServices()
                }
            }
        }

        @Suppress("DEPRECATION")
        override fun onMtuChanged(gatt: BluetoothGatt?, mtu: Int, status: Int) {
            super.onMtuChanged(gatt, mtu, status)

            // Same staleness hazard onConnectionStateChange's Case B guards against: a callback
            // for a GATT that reconnect() has already superseded must not tear down the new one.
            if (gatt != bluetoothGatt) {
                aapsLogger.debug(LTag.PUMPBTCOMM, "Stale GATT callback (onMtuChanged) — new GATT already active, ignoring")
                return
            }

            writeCharacteristic = gatt?.getService(WRITE_SERVICE.uuid)?.getCharacteristic(WRITE_UUID)
            readCharacteristic = gatt?.getService(READ_SERVICE.uuid)?.getCharacteristic(READ_UUID)

            if (status != BluetoothGatt.GATT_SUCCESS || writeCharacteristic == null || readCharacteristic == null) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Failed to update MTU")
                disconnect()
                return
            }

            _status = Status.CONNECTING
            this@ApexBluetooth.mtu = mtu
            aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Updated MTU=$mtu, requesting notification")

            authWriteCharacteristic = gatt!!.getService(PasswordAuth.SERVICE_UUID)?.getCharacteristic(PasswordAuth.WRITE_UUID)
            authNotifyCharacteristic = gatt.getService(PasswordAuth.SERVICE_UUID)?.getCharacteristic(PasswordAuth.NOTIFY_UUID)
            authResolved = false

            // Authorisation only exists in firmware 1.1.1.0 / protocol 4.12. A user who has pinned
            // an older firmware must not have the handshake attempted at all — those pumps connect
            // fine today. With AUTO (the default) the version cannot be known yet: Get Version
            // needs the very notifications this handshake unlocks, so the pump's own FFC0 service
            // is the only signal available here, and beginAuth's watchdog covers a wrong guess.
            val pinnedFw = pinnedFirmware()
            if (PasswordAuth.protocolMayRequireAuth(pinnedFw) &&
                authWriteCharacteristic != null && authNotifyCharacteristic != null) {
                beginAuth(gatt)
            } else {
                // No password service, or a firmware that predates it: behave exactly as before.
                aapsLogger.debug(LTag.PUMPBTCOMM, "Skipping password handshake (fw=${pinnedFw.name}) — subscribing to data notifications directly")
                enableDataNotifications(gatt)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt != bluetoothGatt) {
                aapsLogger.debug(LTag.PUMPBTCOMM, "Stale GATT callback (onServicesDiscovered) — new GATT already active, ignoring")
                return
            }

            if (status != BluetoothGatt.GATT_SUCCESS) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Failed to discover services")
                disconnect()
                return
            }

            // Log all discovered services and characteristics for debugging
            val services = gatt.services ?: emptyList()
            aapsLogger.debug(LTag.PUMPBTCOMM, "Discovered ${services.size} service(s):")
            for (service in services) {
                val chars = service.characteristics?.joinToString(", ") { it.uuid.toString().substring(4, 8).uppercase() } ?: "none"
                aapsLogger.debug(LTag.PUMPBTCOMM, "  Service ${service.uuid.toString().substring(4, 8).uppercase()}: [$chars]")
            }

            if (gatt.getService(READ_SERVICE.uuid) == null || gatt.getService(WRITE_SERVICE.uuid) == null) {
                aapsLogger.error(LTag.PUMPBTCOMM, "R/W services were not found!")
                disconnect()
                return
            }

            _status = Status.CONNECTING
            aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Requested services, requesting MTU")
            gatt.requestMtu(512)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt?, descriptor: BluetoothGattDescriptor?, status: Int) {
            super.onDescriptorWrite(gatt, descriptor, status)

            // This callback had no staleness guard before, which was survivable while it only
            // flipped a status flag. It now issues a characteristic write, so a callback for a
            // superseded GATT must not reach the pump on the new link's behalf.
            if (gatt == null || gatt != bluetoothGatt) {
                aapsLogger.debug(LTag.PUMPBTCOMM, "Stale GATT callback (onDescriptorWrite) — ignoring")
                return
            }

            when (descriptor?.characteristic?.uuid) {
                PasswordAuth.NOTIFY_UUID -> {
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Auth notification status: $status")
                    writeAuthPassword(gatt)
                }

                READ_UUID                -> scope.launch {
                    // Acquire a partial WakeLock so Android Doze mode cannot throttle this coroutine
                    // during the 2-second FW 4.11 compatibility delay. Without it, the delay()
                    // can stretch to 50-90s on a sleeping phone, causing GetStatus timeouts and
                    // spurious zombie-connection reconnects. Doze immunity comes from the wakelock,
                    // not from which primitive does the waiting, so delay() is a like-for-like swap
                    // for the old SystemClock.sleep(2000).
                    val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AAPS:ApexBleDescriptorWrite")
                    wakeLock.acquire(10_000L)
                    try {
                        aapsLogger.debug(LTag.PUMPBTCOMM, "Connecting | Notification status: $status")
                        val rejectionMessage = pendingPasswordRejectionMessage
                        pendingPasswordRejectionMessage = null

                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            // If we got here after a rejected FFC0 verdict, this is the actual
                            // confirmation this pump does gate its data channel on it — the
                            // 2026-09-09 field capture proved a rejected verdict alone isn't enough
                            // (see pendingPasswordRejectionMessage's doc). Otherwise it's an
                            // ordinary CCCD failure, unrelated to the password.
                            if (rejectionMessage != null) {
                                aapsLogger.error(LTag.PUMPBTCOMM, "Data notification subscription refused after a rejected password (status=$status) — pump genuinely enforces it")
                                trace("auth.rejected.confirmed", "status=$status")
                                if (passwordNoticeGate.tryPost(SystemClock.elapsedRealtime())) {
                                    notificationManager.post(NotificationId.WRONG_PUMP_PASSWORD, TextRef.AndroidRes(rejectionMessage))
                                }
                            } else {
                                aapsLogger.error(LTag.PUMPBTCOMM, "Data notification subscription refused (status=$status)")
                            }
                            disconnect()
                            return@launch
                        }

                        if (rejectionMessage != null) {
                            // The data channel subscribed fine despite the rejected verdict — this
                            // pump doesn't actually gate on FFC0. Clear any stale notice from an
                            // earlier cycle rather than leave it hanging around as a false alarm.
                            aapsLogger.debug(LTag.PUMPBTCOMM, "Data notifications enabled despite a rejected FFC0 verdict — this pump does not gate on it")
                            trace("auth.rejected.harmless")
                            notificationManager.dismiss(NotificationId.WRONG_PUMP_PASSWORD)
                        }

                        gatt.setCharacteristicNotification(readCharacteristic, true)
                        prevCommandMs = SystemClock.uptimeMillis()
                        delay(2000)  // Required for FW 4.11 BLE stack compatibility
                        if (_status != Status.DISCONNECTED) {
                            _status = Status.CONNECTED
                            trace("gatt.ready", "notifications enabled")
                            scope.launch { callback?.onConnect() }
                            aapsLogger.debug(LTag.PUMPBTCOMM, "Connected")
                        }
                    } finally {
                        wakeLock.release()
                    }
                }

                else                     ->
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Descriptor write for unexpected characteristic ${descriptor?.characteristic?.uuid}")
            }
        }

        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            super.onCharacteristicRead(gatt, characteristic, status)
            onPumpData(characteristic, characteristic.value)
        }

        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            super.onCharacteristicChanged(gatt, characteristic)
            onPumpData(characteristic, characteristic.value)
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            onPumpData(characteristic, value)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            onPumpData(characteristic, value)
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        @Synchronized
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            super.onScanResult(callbackType, result)
            if (result == null) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Scan results empty $callbackType")
                // Must stop the scan here, not just reset status — otherwise this callback
                // stays registered with the BLE stack and every subsequent startScan() call
                // fails with SCAN_FAILED_ALREADY_STARTED (errorCode=1), forever.
                scanTimeoutJob?.cancel()
                stopScan()
                runBlocking { connectionLock.withLock {
                    _status = Status.DISCONNECTED
                } }
                return
            }
            val configuredSerial = preferences.get(ApexStringKey.SerialNumber)
            if (!ApexScanFilter.isOurPump(result.device.name, configuredSerial)) {
                if (result.device.name?.startsWith(ApexScanFilter.NAME_PREFIX) == true) {
                    // Keep scanning — someone else's APEX pump passed the service-UUID filter.
                    // The 2026-11-21 field log caught this live: a second pump APEX32310111 in
                    // radio range captured the rediscovery after a status=147 address wipe
                    // because matching used the name prefix only.
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Got APEX device with a different serial (${result.device.name}) — ignoring")
                    trace("scan.reject.serial", "name=${result.device.name}")
                } else {
                    // Keep scanning — this device passed the service-UUID filter but isn't ours.
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Got non-pump device (${result.device.name}) — ignoring")
                }
                return
            }

            trace("scan.match", "name=${result.device.name}")
            aapsLogger.debug(LTag.PUMPBTCOMM, "Found device ${result.device.name}")
            scanTimeoutJob?.cancel()
            stopScan()
            preferences.put(ApexStringKey.BluetoothAddress, result.device.address)
            // Extract serial number from device name if not already set
            if (preferences.get(ApexStringKey.SerialNumber).isEmpty()) {
                val deviceName = result.device.name ?: ""
                if (deviceName.startsWith("APEX")) {
                    val serial = deviceName.substring(4)
                    if (serial.isNotEmpty()) {
                        preferences.put(ApexStringKey.SerialNumber, serial)
                        aapsLogger.debug(LTag.PUMPBTCOMM, "Extracted serial number from device name: $serial")
                    }
                }
            }
            reconnect()
        }

        @SuppressLint("MissingPermission")
        @Synchronized
        override fun onScanFailed(errorCode: Int) {
            super.onScanFailed(errorCode)
            trace("scan.failed", "errorCode=$errorCode")
            aapsLogger.error(LTag.PUMPBTCOMM, "Scan failed $errorCode")
            // Same fix as the null-result branch above: without stopScan() here, this
            // callback stays registered and every retry re-fails with the same errorCode
            // (SCAN_FAILED_ALREADY_STARTED=1) — field logs showed 24+ minutes of this,
            // never recovering on its own (2026-08-21 field log, connId 717->1028+).
            scanTimeoutJob?.cancel()
            stopScan()
            runBlocking { connectionLock.withLock {
                _status = Status.DISCONNECTED
            } }
            return
        }
    }

    private fun scanFilters() = listOf(
        ScanFilter.Builder()
            .setDeviceName("APEX${preferences.get(ApexStringKey.SerialNumber)}")
            .build(),
        ScanFilter.Builder()
            .setServiceUuid(READ_SERVICE)
            .build(),
        ScanFilter.Builder()
            .setServiceUuid(WRITE_SERVICE)
            .build(),
    )

    private fun genericScanFilters() = listOf(
        ScanFilter.Builder()
            .setServiceUuid(READ_SERVICE)
            .build(),
        ScanFilter.Builder()
            .setServiceUuid(WRITE_SERVICE)
            .build(),
    )

    private val scanSettings = ScanSettings.Builder()
        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        .build()

    enum class Status {
        DISCONNECTED,
        CONNECTING,
        CONNECTED;

        fun toLocalString(rh: ResourceHelper): String = when (this) {
            DISCONNECTED -> rh.gs(R.string.overview_connection_status_disconnected)
            CONNECTING -> rh.gs(R.string.overview_connection_status_connecting)
            CONNECTED -> rh.gs(R.string.overview_connection_status_connected)
        }
    }
}