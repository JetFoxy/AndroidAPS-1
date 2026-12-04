package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.database.EquilTempBasalRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdTempBasalSet(
    var insulin: Double,
    var duration: Int,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    var cancel: Boolean = false

    private val pumpTime: Int = duration * 60
    private val step: Int = computeStep(insulin, pumpTime)

    override fun buildPayload(): ByteArray {
        val actualStep = if (cancel) 0 else step
        val actualTime = if (cancel) 0 else pumpTime
        aapsLogger.debug(LTag.PUMPCOMM, "CmdTempBasalSet rate=$insulin duration=${duration}min step=$actualStep cancel=$cancel")
        val buf = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_TEMP_BASAL)
        buf.putInt(actualStep)
        buf.putInt(actualTime)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun getEventType(): EquilHistoryRecord.EventType =
        if (cancel) EquilHistoryRecord.EventType.CANCEL_TEMPORARY_BASAL else EquilHistoryRecord.EventType.SET_TEMPORARY_BASAL

    override fun fillHistoryRecord(record: EquilHistoryRecord) {
        if (!cancel) record.tempBasalRecord = EquilTempBasalRecord(duration * 60 * 1000, insulin, System.currentTimeMillis())
    }

    companion object {
        fun computeStep(rateUnitsPerHour: Double, durationSeconds: Int): Int {
            val rateMilliUnits = (rateUnitsPerHour.toFloat() * 1000.0f).toLong().coerceIn(0L, 0xFFFFFFFFL)
            val k = ((rateMilliUnits + 24L) * 0x51eb851fL) ushr 35
            var w8 = (k * (durationSeconds.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
            w8 = (w8 * 25L) and 0xFFFFFFFFL
            val t1 = ((w8 * 0x91a2b3c5L) ushr 41) and 0xFFFFFFFFL
            val t1Rounded = t1 and 0x7ffffcL
            val w8b = (t1Rounded + 24L) and 0xFFFFFFFFL
            val t2 = w8b * 0xa3d70a4L
            return ((t2 ushr 32) and 0xFFFFFFFFL).toInt()
        }
    }
}
