package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/** One fill motor step sent while the user holds the fill button. */
class CmdFillAction(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    var progress: Int = 0
        private set

    override fun buildPayload(): ByteArray = ByteBuffer.allocate(6)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put(LumipodOperationalCodec.CMD_GET)
        .put(LumipodOperationalCodec.SUBTYPE_PRIMING)
        .putInt(PARAMETER)
        .array()

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 10 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_PRIMING) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdFillAction invalid response length=${plaintext.size}")
            return
        }
        progress = (plaintext[6].toInt() and 0xff) or
            ((plaintext[7].toInt() and 0xff) shl 8) or
            ((plaintext[8].toInt() and 0xff) shl 16) or
            ((plaintext[9].toInt() and 0xff) shl 24)
        // Only the invalid-length branch above used to log anything, which made it impossible to
        // tell from the log whether drop detection had fired, read zero, or never parsed at all
        // (PLAN L.3).
        aapsLogger.debug(LTag.PUMPCOMM, "CmdFillAction progress=$progress")
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null

    companion object {
        const val PARAMETER: Int = 120
    }
}
