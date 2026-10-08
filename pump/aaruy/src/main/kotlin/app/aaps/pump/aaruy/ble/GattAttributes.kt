package app.aaps.pump.aaruy.ble

import java.util.UUID

/**
 * GATT UUIDs used by the AARUY pump (see docs/aaruy/protocol.md).
 *
 * Data runs over the Nordic UART Service (NUS); DFU and Device Information are only listed for the
 * update/info flows and are not used by the command path yet.
 */
object GattAttributes {

    const val SERVICE_NUS = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
    const val NUS_WRITE = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
    const val NUS_NOTIFY = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

    const val SERVICE_DEVICE_INFO = "0000180a-0000-1000-8000-00805f9b34fb"
    const val CHAR_FIRMWARE = "00002a26-0000-1000-8000-00805f9b34fb"
    const val CHAR_MODEL = "00002a27-0000-1000-8000-00805f9b34fb"

    const val SERVICE_DFU = "0000fe59-0000-1000-8000-00805f9b34fb"
    const val DFU_CONTROL = "8ec90001-f315-4f60-9fb8-838830daea50"
    const val DFU_PACKET = "8ec90002-f315-4f60-9fb8-838830daea50"

    val characteristicConfigDescriptor: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}
