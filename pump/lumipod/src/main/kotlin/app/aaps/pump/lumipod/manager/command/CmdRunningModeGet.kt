package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdRunningModeGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_MODE

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_TIME)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 6 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_TIME) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdRunningModeGet invalid response length=${plaintext.size}")
            return
        }
        val payloadSize = plaintext.size - 6
        if (payloadSize != 4) {
            // The pump returns a static 20-byte descriptor on the FIRST `02 00` of a fresh
            // connection and only the real 4-byte mode on a subsequent query (PLAN L.1). Every
            // AAPS read is a first query -- connect, read, disconnect -- so without a re-query
            // runMode would never update and every bolus would be refused forever.
            aapsLogger.debug(LTag.PUMPCOMM, "CmdRunningModeGet status payload length=$payloadSize; requerying for mode")
            requeryRequested = true
            return
        }
        val mode = (plaintext[6].toInt() and 0xff) or
            ((plaintext[7].toInt() and 0xff) shl 8) or
            ((plaintext[8].toInt() and 0xff) shl 16) or
            ((plaintext[9].toInt() and 0xff) shl 24)
        aapsLogger.debug(LTag.PUMPCOMM, "CmdRunningModeGet mode=$mode")
        equilManager.setRunMode(mode)
        equilManager.setLastDataTime(System.currentTimeMillis())
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
