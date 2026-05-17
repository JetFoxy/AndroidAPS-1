package app.aaps.pump.apexcn.connectivity

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.content.Context
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.apexcn.interfaces.ApexCnBluetoothCallback
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.apexcn.utils.keys.ApexCnStringKey
import java.util.UUID
import javax.inject.Inject

class ApexCnBluetooth @Inject constructor(
	private val context: Context,
	private val aapsLogger: AAPSLogger,
	private val preferences: Preferences
) {

	private val bluetoothAdapter: BluetoothAdapter? = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
	private var callback: ApexCnBluetoothCallback? = null

	// FIXME: Replace with real xindanna BLE UUIDs from APK decompilation
	// These are temporary placeholders from apex pump
	private val serviceUuid = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
	private val txCharacteristicUuid = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
	private val rxCharacteristicUuid = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")

	private var gattConnection: android.bluetooth.BluetoothGatt? = null
	private var isConnecting = false
	private var buffer = ByteArray(0)

	fun setCallback(cb: ApexCnBluetoothCallback) {
		callback = cb
	}

	fun connect() {
		if (isConnecting || gattConnection != null) return

		val serialNumber = preferences.get(ApexCnStringKey.SerialNumber)
		if (serialNumber.isEmpty()) {
			aapsLogger.error(LTag.PUMP, "Cannot connect: no serial number configured")
			return
		}

		isConnecting = true
		aapsLogger.debug(LTag.PUMP, "Searching for pump: $serialNumber")

		val device = bluetoothAdapter?.bondedDevices?.firstOrNull {
			it.name?.contains(serialNumber) == true
		}

		if (device == null) {
			aapsLogger.error(LTag.PUMP, "Pump not found in bonded devices")
			isConnecting = false
			return
		}

		aapsLogger.debug(LTag.PUMP, "Found pump: ${device.name} (${device.address})")

		try {
			gattConnection = device.connectGatt(context, false, gattCallback)
		} catch (e: Exception) {
			aapsLogger.error(LTag.PUMP, "Failed to connect GATT", e)
			isConnecting = false
		}
	}

	fun disconnect() {
		try {
			gattConnection?.close()
		} catch (e: Exception) {
			aapsLogger.error(LTag.PUMP, "Error closing GATT", e)
		}
		gattConnection = null
		isConnecting = false
		callback?.onDisconnect()
	}

	fun send(data: ByteArray) {
		val characteristic = gattConnection?.getService(serviceUuid)
			?.getCharacteristic(txCharacteristicUuid)

		if (characteristic == null) {
			aapsLogger.error(LTag.PUMP, "TX characteristic not found")
			return
		}

		try {
			// Split into chunks if needed (BLE has ~20 byte limit typically)
			val chunkSize = 20
			for (i in data.indices step chunkSize) {
				val chunk = data.sliceArray(i until minOf(i + chunkSize, data.size))
				characteristic.value = chunk
				gattConnection?.writeCharacteristic(characteristic)
			}
		} catch (e: Exception) {
			aapsLogger.error(LTag.PUMP, "Failed to send data", e)
		}
	}

	private val gattCallback = object : BluetoothGattCallback() {
		override fun onConnectionStateChange(gatt: android.bluetooth.BluetoothGatt, status: Int, newState: Int) {
			when (newState) {
				android.bluetooth.BluetoothProfile.STATE_CONNECTED -> {
					aapsLogger.debug(LTag.PUMP, "GATT connected, discovering services")
					isConnecting = false
					gatt.discoverServices()
				}
				android.bluetooth.BluetoothProfile.STATE_DISCONNECTED -> {
					aapsLogger.debug(LTag.PUMP, "GATT disconnected")
					isConnecting = false
					callback?.onDisconnect()
				}
			}
		}

		override fun onServicesDiscovered(gatt: android.bluetooth.BluetoothGatt, status: Int) {
			if (status != android.bluetooth.BluetoothGatt.GATT_SUCCESS) {
				aapsLogger.error(LTag.PUMP, "Service discovery failed: $status")
				return
			}

			aapsLogger.debug(LTag.PUMP, "Services discovered")
			val service = gatt.getService(serviceUuid)
			if (service == null) {
				aapsLogger.error(LTag.PUMP, "Service UUID not found")
				return
			}

			val rxChar = service.getCharacteristic(rxCharacteristicUuid)
			if (rxChar == null) {
				aapsLogger.error(LTag.PUMP, "RX characteristic not found")
				return
			}

			try {
				gatt.setCharacteristicNotification(rxChar, true)
				val descriptor = rxChar.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
				if (descriptor != null) {
					descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
					gatt.writeDescriptor(descriptor)
				}
				aapsLogger.debug(LTag.PUMP, "Notification enabled for RX characteristic")
				callback?.onConnect()
			} catch (e: Exception) {
				aapsLogger.error(LTag.PUMP, "Failed to enable notifications", e)
			}
		}

		override fun onCharacteristicChanged(
			gatt: android.bluetooth.BluetoothGatt,
			characteristic: BluetoothGattCharacteristic,
			value: ByteArray
		) {
			processData(value)
		}

		override fun onDescriptorWrite(
			gatt: android.bluetooth.BluetoothGatt,
			descriptor: BluetoothGattDescriptor,
			status: Int
		) {
			aapsLogger.debug(LTag.PUMP, "Descriptor write status: $status")
		}
	}

	private fun processData(data: ByteArray) {
		buffer += data

		// Process complete packets from buffer
		var startIdx = 0
		while (startIdx < buffer.size) {
			// Look for SOP byte (0xEF or 0xED)
			while (startIdx < buffer.size && buffer[startIdx] != 0xEF.toByte() && buffer[startIdx] != 0xED.toByte()) {
				startIdx++
			}

			if (startIdx >= buffer.size) {
				buffer = byteArrayOf()
				break
			}

			// Check if we have enough data for a complete packet
			// Minimum: 1(SOP) + 1(opcode) + 1(seq) + 1(con) + 2(CRC) = 6 bytes
			if (startIdx + 6 > buffer.size) {
				buffer = buffer.sliceArray(startIdx until buffer.size)
				break
			}

			// Try to parse packet starting at startIdx
			val packetData = buffer.sliceArray(startIdx until buffer.size)
			val packet = CnPacket.decode(packetData)

			if (packet != null) {
				// Valid packet found
				val packetSize = 5 + packet.payload.size + 2  // SOP + opcode + seq + conEnd + payload + CRC
				buffer = buffer.sliceArray((startIdx + packetSize) until buffer.size)
				startIdx = 0

				aapsLogger.debug(LTag.PUMP, "Received packet: opcode=0x${packet.opcode.toString(16).padStart(2, '0')}")
				callback?.onData(packetData.sliceArray(0 until packetSize))
			} else {
				startIdx++
			}
		}
	}
}
