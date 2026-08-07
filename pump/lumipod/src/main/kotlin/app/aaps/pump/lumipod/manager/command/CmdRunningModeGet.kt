package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec

class CmdRunningModeGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_TIME)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        val mode = plaintext[2].toInt() and 0xff
        aapsLogger.debug(LTag.PUMPCOMM, "CmdRunningModeGet mode=$mode")
        equilManager.setRunMode(mode)
        equilManager.setLastDataTime(System.currentTimeMillis())
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
