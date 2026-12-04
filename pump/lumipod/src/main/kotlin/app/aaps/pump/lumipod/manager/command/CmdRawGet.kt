package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * P.T2 of doc/LUMIPOD_TONE_GET_PROBE_PLAN_2026-11-25.md: read-only raw GET for a caller-supplied
 * port/subtype. Used only to look for an undocumented pump-side tone/vibration field; it cannot
 * send a SET, never writes pump state, and uses a short timeout so a 192-probe sweep is feasible.
 */
class CmdRawGet(
    portHex: String,
    private val subtype: Byte,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    public override val wirePort: String = portHex

    /** Stored verbatim for the sweep log; null while the request is still in flight. */
    var lastPlaintext: ByteArray? = null
        private set

    init {
        timeOut = 2500
    }

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, subtype)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        lastPlaintext = plaintext
        aapsLogger.debug(
            LTag.PUMPCOMM,
            "P.T GET port=$wirePort sub=%02x len=${plaintext.size} hex=${Utils.bytesToHex(plaintext)}".format(subtype)
        )
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
