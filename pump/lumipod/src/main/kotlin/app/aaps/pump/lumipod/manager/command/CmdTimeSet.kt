package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec

class CmdTimeSet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    override fun buildPayload(): ByteArray =
        LumipodOperationalCodec.buildSetTimePayload()

    override fun getEventType(): EquilHistoryRecord.EventType = EquilHistoryRecord.EventType.SET_TIME
}
