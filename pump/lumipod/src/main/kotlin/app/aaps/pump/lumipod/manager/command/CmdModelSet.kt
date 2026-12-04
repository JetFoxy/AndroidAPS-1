package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.data.RunMode
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdModelSet(
    var mode: Int,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    // Confirmed by the official fill capture: SET_MODE -> RUN uses port 0404.

    fun getMode(): RunMode =
        when (mode) {
            0    -> RunMode.SUSPEND
            1    -> RunMode.RUN
            // Observed on a live pump as *stopped*, not running (see K.3.3 / PLAN L.3). Only feeds
            // getEventType() below today, but a wrong mapping here would mislead the next reader.
            2    -> RunMode.STOP
            else -> RunMode.SUSPEND
        }

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_TIME)
        buf.putInt(mode)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun getEventType(): EquilHistoryRecord.EventType? =
        when (getMode()) {
            RunMode.RUN     -> EquilHistoryRecord.EventType.RESUME_DELIVERY
            RunMode.SUSPEND -> EquilHistoryRecord.EventType.SUSPEND_DELIVERY
            else            -> null
        }

    // PLAN M.4.1: `02 00` (CmdRunningModeGet) cannot be trusted -- the pump answers it with a
    // static 20-byte descriptor regardless of state (M.4.0, wire-verified byte-for-byte identical
    // to the official app's request). Deriving runMode from this SET's own ack is the same
    // confidence level the driver already applies elsewhere: a bolus is recorded as delivered on
    // its ack without a read-back. This is only reached when the response decrypted successfully
    // (see LumipodOperationalCmd.decodeEquilPacket/handleParsedResponse) -- a failed or unparsed
    // exchange calls fail() instead and never invokes this, so the previous stored mode is left
    // untouched.
    override fun parseOperationalResponse(plaintext: ByteArray) {
        // The ack carries a status byte at payload[0]: `06 00 01` is success. It is NOT always 01 --
        // across every capture we hold, `06 00` answered with `95` once (46 x 01, 1 x 95), while every
        // other subtype was 01 without exception. A pump that accepts the frame but refuses the
        // transition would otherwise leave AAPS believing delivery is running when it is not, which
        // is exactly the failure M.4 exists to avoid: runMode gates all dosing.
        val status = if (plaintext.size > 6) plaintext[6].toInt() and 0xff else -1
        if (status != ACK_OK) {
            aapsLogger.warn(LTag.PUMPCOMM, "CmdModelSet mode=$mode NOT acked (status=$status); run mode left unchanged")
            return
        }
        val resolvedMode = getMode()
        aapsLogger.debug(LTag.PUMPCOMM, "CmdModelSet ack mode=$mode -> runMode=$resolvedMode")
        equilManager.setRunMode(resolvedMode)
    }

    companion object {

        private const val ACK_OK = 0x01
    }
}
