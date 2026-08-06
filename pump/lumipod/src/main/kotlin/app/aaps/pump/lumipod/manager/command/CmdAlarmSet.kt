package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.data.AlarmMode
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CmdAlarmSet(
    var mode: Int,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_ALARM)
        buf.putInt(mode)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun getEventType(): EquilHistoryRecord.EventType? =
        when (mode) {
            AlarmMode.MUTE.command            -> EquilHistoryRecord.EventType.SET_ALARM_MUTE
            AlarmMode.TONE.command            -> EquilHistoryRecord.EventType.SET_ALARM_TONE
            AlarmMode.TONE_AND_SHAKE.command  -> EquilHistoryRecord.EventType.SET_ALARM_TONE_AND_SHAK
            AlarmMode.SHAKE.command           -> EquilHistoryRecord.EventType.SET_ALARM_SHAKE
            else                              -> null
        }
}
