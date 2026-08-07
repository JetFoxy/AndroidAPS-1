package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.data.RunMode
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CmdModelSet(
    var mode: Int,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    fun getMode(): RunMode =
        when (mode) {
            0    -> RunMode.SUSPEND
            1    -> RunMode.RUN
            2    -> RunMode.RUN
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
}
