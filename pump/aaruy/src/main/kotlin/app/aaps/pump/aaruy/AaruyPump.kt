package app.aaps.pump.aaruy

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.pump.aaruy.protocol.AaruyCommands
import app.aaps.pump.aaruy.protocol.AaruyFrame
import app.aaps.pump.aaruy.protocol.AaruyPayloads
import app.aaps.pump.aaruy.protocol.AaruyUnits
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class AaruyCommandResult { SUCCESS, REJECTED, TIMEOUT }

/**
 * Pump-side state built from the frames the pump pushes, plus the dosing commands this app sends.
 *
 * Sits above [AaruyBleManager]: it consumes decoded frames and drives the read/write channel, so it can
 * be tested with a plain [SharedFlow] and two lambdas, no BLE.
 *
 * **Unverified against hardware.** The payloads come from the decompiled protocol (docs/aaruy/protocol.md),
 * but the pump's command acknowledgement is not mapped: a command is treated as accepted on the first
 * status/confirm/error frame. Every dosing path MUST be confirmed on a real pump (motor ran, dose
 * delivered) before it is exposed to users.
 */
class AaruyPump(
    private val aapsLogger: AAPSLogger,
    frames: SharedFlow<AaruyFrame>,
    private val sendRead: (Int) -> Unit,
    private val sendWrite: (Int, ByteArray) -> Unit,
    scope: CoroutineScope,
    private val now: () -> Long
) {

    private val _lastDataTime = MutableStateFlow(0L)
    val lastDataTime: StateFlow<Long> = _lastDataTime.asStateFlow()

    private val _reservoirLevel = MutableStateFlow(PumpInsulin(0.0))
    val reservoirLevel: StateFlow<PumpInsulin> = _reservoirLevel.asStateFlow()

    private val _runningStatus = MutableStateFlow(0)
    val runningStatus: StateFlow<Int> = _runningStatus.asStateFlow()

    private val _serial = MutableStateFlow("")
    val serial: StateFlow<String> = _serial.asStateFlow()

    @Volatile private var pendingAck: CompletableDeferred<AaruyFrame>? = null
    private val ackLock = Any()

    init {
        scope.launch { frames.collect(::onFrame) }
    }

    /** Ask the pump for everything needed to build a full status. */
    fun requestStatus() {
        sendRead(AaruyCommands.READ_BASIC_PARAM)
        sendRead(AaruyCommands.READ_CURRENT_STATUS)
        sendRead(AaruyCommands.READ_SERIAL)
    }

    /** Push our wall clock into the pump (its serial used in every command). */
    fun syncTime() = sendWrite(AaruyCommands.WRITE_SET_TIME, AaruyPayloads.buildSetTime(secondsNow()))

    // --- dosing ---

    /** Normal bolus: [total] units, all immediate ([immediate] = total, no extended part). */
    suspend fun bolus(total: Double, immediate: Double, delayMinutes: Int): AaruyCommandResult =
        command(AaruyCommands.WRITE_BOLUS, AaruyPayloads.buildBolus(secondsNow(), total, immediate, delayMinutes))

    /** Extended bolus: whole dose spread over [delayMinutes] (immediate part 0). */
    suspend fun extendedBolus(total: Double, delayMinutes: Int): AaruyCommandResult =
        bolus(total = total, immediate = 0.0, delayMinutes = delayMinutes)

    suspend fun cancelBolus(): AaruyCommandResult =
        command(AaruyCommands.WRITE_CANCEL_BOLUS, AaruyPayloads.buildCancelBolus(secondsNow()))

    suspend fun setTempBasal(rate: Double, durationMinutes: Int): AaruyCommandResult =
        command(AaruyCommands.WRITE_TEMP_BASAL, AaruyPayloads.buildTempBasal(secondsNow(), set = true, rate = rate, durationMinutes = durationMinutes))

    suspend fun cancelTempBasal(): AaruyCommandResult =
        command(AaruyCommands.WRITE_TEMP_BASAL, AaruyPayloads.buildTempBasal(secondsNow(), set = false, rate = 0.0, durationMinutes = 0))

    suspend fun startBasal(): AaruyCommandResult =
        command(AaruyCommands.WRITE_START_BASAL, AaruyPayloads.buildStartBasal(secondsNow()))

    /**
     * Send a command and wait for the pump's first status/confirm/error frame. There is no real command
     * correlation in the protocol (see the class note), so this only tells accepted-vs-error-vs-timeout.
     */
    suspend fun command(opcode: Int, payload: ByteArray, timeoutMs: Long = CMD_TIMEOUT_MS): AaruyCommandResult {
        val ack = CompletableDeferred<AaruyFrame>()
        synchronized(ackLock) { pendingAck = ack }
        return try {
            sendWrite(opcode, payload)
            val frame = withTimeout(timeoutMs) { ack.await() }
            if (frame.opcode == AaruyCommands.RESP_ERROR) AaruyCommandResult.REJECTED else AaruyCommandResult.SUCCESS
        } catch (_: TimeoutCancellationException) {
            AaruyCommandResult.TIMEOUT
        } finally {
            synchronized(ackLock) { pendingAck = null }
        }
    }

    private fun onFrame(frame: AaruyFrame) {
        when (frame.opcode) {
            AaruyCommands.RESP_CURRENT_STATUS -> {
                val status = AaruyPayloads.parseCurrentStatus(frame.payload)
                _runningStatus.value = status.runningStatus
                _reservoirLevel.value = PumpInsulin(AaruyUnits.fromMilliUnits(status.remainAmount))
                _lastDataTime.value = now()
            }

            AaruyCommands.RESP_SERIAL -> {
                _serial.value = ByteBuffer.wrap(frame.payload).order(ByteOrder.LITTLE_ENDIAN).short.toInt().toString()
            }

            // Pump wants an ack before it will accept the next command.
            AaruyCommands.RESP_CONFIRM_WARN -> sendWrite(AaruyCommands.WRITE_CONFIRM_REPLY, AaruyPayloads.buildSingleByte(1))

            AaruyCommands.RESP_ERROR -> aapsLogger.debug(LTag.PUMPBTCOMM, "AARUY: pump error frame")

            else -> aapsLogger.debug(LTag.PUMPBTCOMM, "AARUY: unhandled frame opcode ${frame.opcode}")
        }
        if (frame.opcode in ACK_OPCODES) {
            synchronized(ackLock) { pendingAck }?.takeIf { !it.isCompleted }?.complete(frame)
        }
    }

    private fun secondsNow(): Int = AaruyUnits.secondsSinceBase(now())

    companion object {

        const val CMD_TIMEOUT_MS = 10_000L

        private val ACK_OPCODES = setOf(AaruyCommands.RESP_CURRENT_STATUS, AaruyCommands.RESP_CONFIRM_WARN, AaruyCommands.RESP_ERROR)
    }
}
