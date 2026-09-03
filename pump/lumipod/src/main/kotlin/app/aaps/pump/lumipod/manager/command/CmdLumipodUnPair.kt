package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * Operational unpair command — tells the pump to forget this pairing at the protocol level.
 * Sent through the active session envelope.
 *
 * Native equivalent: [BleController.unpair] (BleOperation.UNPAIR=5 /
 * Global.OPERATION_UNPAIR=8), which is a BleController-level (not PumpController-
 * level) command. Since we cannot call native JNI methods, we approximate it as a
 * session-envelope SET command with a dedicated subtype.
 *
 * Even if the pump does not recognize this subtype (it is not in the official
 * PumpOperation set), the caller's fallback — BLE disconnect + local credential
 * clear — guarantees cleanup regardless.
 */
class CmdLumipodUnPair(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    // Port is unknown; keep the base fallback until an official capture confirms it.

    override fun buildPayload(): ByteArray {
        aapsLogger.debug(LTag.PUMPCOMM, "CmdLumipodUnPair: sending unpair")
        return byteArrayOf(LumipodOperationalCodec.CMD_SET, SUBTYPE_UNPAIR)
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null

    companion object {
        /** Not in the official PumpOperation set — a dedicated OOB unpair subtype. */
        const val SUBTYPE_UNPAIR: Byte = 0xF0.toByte()
    }
}
