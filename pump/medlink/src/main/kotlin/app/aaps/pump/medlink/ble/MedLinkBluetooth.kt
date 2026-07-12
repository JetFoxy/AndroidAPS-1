package app.aaps.pump.medlink.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.medlink.protocol.MedLinkCommandType
import app.aaps.pump.medlink.protocol.MedLinkPumpMessage
import dagger.android.HasAndroidInjector
import java.util.UUID
import java.util.concurrent.LinkedBlockingDeque
import javax.inject.Inject

/**
 * BLE GATT layer for Med-Link dongle communication.
 *
 * BLE UUIDs (from APK GattAttributes):
 *   Service:         0000ffe0-0000-1000-8000-00805f9b34fb
 *   Data/Notify:     0000ffe1-0000-1000-8000-00805f9b34fb  (write + notify)
 *   Version:         30d99dc9-7c91-4295-a051-0a104d238cf2  (read)
 *
 * Device names to scan for: "MEDLINK", "MED-LINK", "MED-LINK-2", "MED-LINK-3", "HMSoft"
 */
@SuppressLint("MissingPermission")
class MedLinkBluetooth @Inject constructor(
    private val injector: HasAndroidInjector,
    private val aapsLogger: AAPSLogger,
    private val context: Context,
) {

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        val DATA_UUID: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        val VERSION_UUID: UUID = UUID.fromString("30d99dc9-7c91-4295-a051-0a104d238cf2")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        val DEVICE_NAMES = setOf("MEDLINK", "MED-LINK", "MED-LINK-2", "MED-LINK-3", "HMSoft")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var bluetoothGatt: BluetoothGatt? = null
    private var dataCharacteristic: BluetoothGattCharacteristic? = null

    private val commandQueue: LinkedBlockingDeque<MedLinkPumpMessage> = LinkedBlockingDeque()
    private var currentCommand: MedLinkPumpMessage? = null

    var onConnected: (() -> Unit)? = null
    var onDisconnected: (() -> Unit)? = null
    var onCharacteristicChanged: ((answer: String, lastCharacteristic: String) -> Unit)? = null

    var isConnected = false
        private set
    var lastCharacteristic = ""
        private set

    // --- Scan ---

    fun startScan(targetMac: String?, onFound: (BluetoothDevice) -> Unit) {
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val scanner = btManager.adapter?.bluetoothLeScanner ?: run {
            aapsLogger.error(LTag.PUMPBTCOMM, "BLE scanner unavailable")
            return
        }

        val filters = if (!targetMac.isNullOrBlank()) {
            listOf(ScanFilter.Builder().setDeviceAddress(targetMac).build())
        } else {
            DEVICE_NAMES.map { name -> ScanFilter.Builder().setDeviceName(name).build() }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanner.startScan(filters, settings, object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                scanner.stopScan(this)
                onFound(result.device)
            }

            override fun onScanFailed(errorCode: Int) {
                aapsLogger.error(LTag.PUMPBTCOMM, "BLE scan failed: $errorCode")
            }
        })
    }

    // --- Connect ---

    fun connect(device: BluetoothDevice) {
        aapsLogger.info(LTag.PUMPBTCOMM, "Connecting to ${device.address}")
        bluetoothGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, gattCallback)
        }
    }

    fun disconnect() {
        aapsLogger.info(LTag.PUMPBTCOMM, "Disconnecting")
        bluetoothGatt?.disconnect()
        bluetoothGatt?.close()
        bluetoothGatt = null
        dataCharacteristic = null
        isConnected = false
        commandQueue.clear()
        currentCommand = null
    }

    // --- Commands ---

    fun enqueueCommand(message: MedLinkPumpMessage) {
        commandQueue.add(message)
        if (currentCommand == null) executeNextCommand()
    }

    private fun executeNextCommand() {
        if (!isConnected) return
        currentCommand = commandQueue.poll() ?: return
        val msg = currentCommand!!
        val bytes = msg.toBytes()
        aapsLogger.debug(LTag.PUMPBTCOMM, ">> ${String(bytes).trim()}")
        writeCharacteristic(bytes)
    }

    fun commandCompleted() {
        currentCommand = null
        if (commandQueue.isNotEmpty()) {
            mainHandler.postDelayed({ executeNextCommand() }, 200)
        }
    }

    private fun writeCharacteristic(data: ByteArray) {
        val gatt = bluetoothGatt ?: return
        val ch = dataCharacteristic ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(ch, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        } else {
            @Suppress("DEPRECATION")
            ch.value = data
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(ch)
        }
    }

    // --- GATT callbacks ---

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            aapsLogger.info(LTag.PUMPBTCOMM, "onConnectionStateChange status=$status newState=$newState")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                aapsLogger.info(LTag.PUMPBTCOMM, "GATT connected, discovering services")
                gatt.discoverServices()
            } else {
                isConnected = false
                dataCharacteristic = null
                onDisconnected?.invoke()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Service discovery failed: $status")
                return
            }
            val service = gatt.getService(SERVICE_UUID) ?: run {
                aapsLogger.error(LTag.PUMPBTCOMM, "Med-Link service not found")
                return
            }
            val ch = service.getCharacteristic(DATA_UUID) ?: run {
                aapsLogger.error(LTag.PUMPBTCOMM, "Data characteristic not found")
                return
            }
            dataCharacteristic = ch
            enableNotifications(gatt, ch)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == CCCD_UUID) {
                aapsLogger.info(LTag.PUMPBTCOMM, "Notifications enabled")
                // 2000ms delay needed for FW compatibility (same pattern as Apex)
                SystemClock.sleep(2000)
                isConnected = true
                onConnected?.invoke()
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                characteristic.value
            } else {
                @Suppress("DEPRECATION")
                characteristic.value
            }
            val answer = String(value ?: return, Charsets.UTF_8)
            aapsLogger.debug(LTag.PUMPBTCOMM, "<< $answer")
            val prev = lastCharacteristic
            lastCharacteristic = answer
            onCharacteristicChanged?.invoke(answer, prev)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                aapsLogger.error(LTag.PUMPBTCOMM, "Characteristic write failed: $status")
            }
        }
    }

    private fun enableNotifications(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        gatt.setCharacteristicNotification(ch, true)
        val descriptor = ch.getDescriptor(CCCD_UUID) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
    }

    fun sendConnectCommand() {
        enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.GetState, btSleepMs = 1500))
    }
}
