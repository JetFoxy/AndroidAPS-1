package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * GET_SMART_MODE (`0x1307`) — reads the pod's smart/auto-mode state on
 * [LumipodOperationalCodec.PORT_SMART]. The official handler (`PumpModel.java:434-437`) takes one
 * byte from `message.getData()[0]`; see `doc/LUMIPOD_SMARTMODE_OFF_PLAN_2026-11-25.md` and
 * `doc/LUMIPOD_PARSER_SMARTMODE_FINDINGS_2026-11-24.md`.
 *
 * Unlike [CmdRunningModeGet], a malformed reply is NOT re-queried: every read here is advisory and
 * the caller (pairing / status poll) decides what to do with a missing [value].
 */
class CmdSmartModeGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    // Widened so the port-safety test can assert this never lands on PORT_CONFIG, where 0x07 is PRIMING.
    public override val wirePort: String = LumipodOperationalCodec.PORT_SMART

    /** Smart state read from the reply, or null when no valid one-byte reply arrived. */
    var value: Int? = null
        private set

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_SMART_STATE)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        value = null
        if (plaintext.size < 6 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_SMART_STATE) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdSmartModeGet invalid response length=${plaintext.size}")
            return
        }
        val payloadSize = plaintext.size - 6
        value = when (payloadSize) {
            1    -> plaintext[6].toInt() and 0xff
            // HW 2026-11-25: this pod answers GET_SMART_MODE with a 4-byte LE int, not the
            // single byte the official 2.4.2 handler reads (same 1-or-4 shape as P.R3 GET_MODE).
            4    -> (plaintext[6].toInt() and 0xff) or
                ((plaintext[7].toInt() and 0xff) shl 8) or
                ((plaintext[8].toInt() and 0xff) shl 16) or
                ((plaintext[9].toInt() and 0xff) shl 24)
            else -> {
                aapsLogger.debug(LTag.PUMPCOMM, "CmdSmartModeGet state payload length=$payloadSize; expected 1 or 4")
                return
            }
        }
        aapsLogger.debug(LTag.PUMPCOMM, "CmdSmartModeGet state=$value")
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
