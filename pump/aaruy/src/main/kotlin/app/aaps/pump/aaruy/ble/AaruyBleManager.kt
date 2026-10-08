package app.aaps.pump.aaruy.ble

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.ble.BleTransportListener
import app.aaps.pump.aaruy.protocol.AaruyFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Owns one AARUY BLE link: connect → discover services → enable notifications → hand frames to
 * [AaruySession].
 *
 * [connected] flips when the GATT link comes up, [ready] only once notifications are live — commands
 * must wait for [ready], or the pump may never see them (see the descriptor-vs-write collision in the
 * Equil driver). The connect attempt is bounded by [connectTimeoutMs] with [MAX_RETRIES] retries, per
 * docs/aaruy/protocol.md.
 */
class AaruyBleManager(
    private val aapsLogger: AAPSLogger,
    private val transport: AaruyBleTransport,
    private val scope: CoroutineScope,
    private val connectTimeoutMs: Long = 15_000
) : BleTransportListener {

    private val session = AaruySession(aapsLogger) { transport.gatt.writeCharacteristic(it) }

    /** Frames received from the pump (decoded, reassembled). */
    val frames: SharedFlow<AaruyFrame> = session.frames

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private var address: String? = null
    private var retriesLeft = 0
    private var timeoutJob: Job? = null

    init {
        transport.setListener(this)
    }

    fun connect(mac: String) {
        address = mac
        retriesLeft = MAX_RETRIES
        startLink()
    }

    fun disconnect() {
        timeoutJob?.cancel()
        timeoutJob = null
        transport.gatt.disconnect()
        transport.gatt.close()
        cleanup()
    }

    fun read(opcode: Int) = session.read(opcode)

    fun write(opcode: Int, payload: ByteArray) = session.write(opcode, payload)

    // --- BleTransportListener ---

    override fun onConnectionStateChanged(connected: Boolean) {
        _connected.value = connected
        if (connected) {
            transport.gatt.discoverServices()
        } else {
            cleanup()
        }
    }

    override fun onServicesDiscovered(success: Boolean) {
        if (success) {
            transport.gatt.enableNotifications()
        } else {
            aapsLogger.debug(LTag.PUMPBTCOMM, "Aaruy: service discovery failed")
            transport.gatt.disconnect()
        }
    }

    override fun onDescriptorWritten() {
        timeoutJob?.cancel()
        timeoutJob = null
        session.reset()
        _ready.value = true
        aapsLogger.debug(LTag.PUMPBTCOMM, "Aaruy: link ready")
    }

    override fun onCharacteristicChanged(data: ByteArray) = session.onBytes(data)

    override fun onCharacteristicWritten() = session.onWritten()

    // --- Connect lifecycle ---

    private fun startLink() {
        val mac = address ?: return
        _connected.value = false
        _ready.value = false
        session.reset()
        transport.scanAddress = mac
        transport.gatt.connect(mac)
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(connectTimeoutMs)
            if (_ready.value) return@launch
            aapsLogger.debug(LTag.PUMPBTCOMM, "Aaruy: connect timeout, retries left $retriesLeft")
            transport.gatt.disconnect()
            transport.gatt.close()
            if (retriesLeft-- > 0) startLink() else cleanup()
        }
    }

    private fun cleanup() {
        timeoutJob?.cancel()
        timeoutJob = null
        session.reset()
        _connected.value = false
        _ready.value = false
    }

    companion object {

        const val MAX_RETRIES = 2
    }
}
