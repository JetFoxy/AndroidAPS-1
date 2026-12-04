package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * SET_SMART (`0x2300`) — writes the pod's smart/auto-mode state on
 * [LumipodOperationalCodec.PORT_SMART] as a 4-byte LE int (0/1). Transcribed from
 * `BleController::send(port=3, cmd=1, subtype=0, data, len=4)`; see
 * `doc/LUMIPOD_SMARTMODE_OFF_PLAN_2026-11-25.md` and
 * `doc/LUMIPOD_PARSER_SMARTMODE_FINDINGS_2026-11-24.md`.
 *
 * The ack layout follows [CmdInsulinChange] (`[4]=CMD_ACK`, `[5]=subtype`); `cmdSuccess` is still
 * set by [LumipodOperationalCmd.handleParsedResponse] for any successfully decrypted reply, as it
 * is for `CmdEventConfirmSet`/`CmdSettingSet`.
 */
class CmdSmartModeSet(
    private val enable: Boolean,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    // Widened for the port-safety test: this subtype means something else on PORT_CONFIG.
    public override val wirePort: String = LumipodOperationalCodec.PORT_SMART

    /** True only for an ack with this subtype and status `0x01` — see [parseOperationalResponse]. */
    var ackOk: Boolean = false
        private set

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_SMART_SET)
        buf.putInt(if (enable) 1 else 0)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun parseOperationalResponse(plaintext: ByteArray) {
        ackOk = false
        if (plaintext.size < 7 || plaintext[4] != LumipodOperationalCodec.CMD_ACK || plaintext[5] != LumipodOperationalCodec.SUBTYPE_SMART_SET) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdSmartModeSet invalid response length=${plaintext.size}")
            return
        }
        val status = plaintext[6].toInt() and 0xff
        if (status != ACK_OK) {
            // SET_MODE's ack has been seen answering 0x95 instead of 0x01 (CmdModelSet). The base
            // still completes the command on any decrypted reply, so expose the refusal here rather
            // than let the caller log a successful disable that never happened.
            aapsLogger.warn(LTag.PUMPCOMM, "CmdSmartModeSet enable=$enable NOT acked (status=$status); smart mode may still be ON")
            return
        }
        ackOk = true
        aapsLogger.debug(LTag.PUMPCOMM, "CmdSmartModeSet ack enable=$enable status=$status")
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null

    companion object {
        private const val ACK_OK = 0x01
    }
}
