package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CmdLargeBasalSet(
    var insulin: Double,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    override fun buildPayload(): ByteArray {
        val rateValue = (insulin * LumipodOperationalCodec.RATE_SCALE).toInt()
        val durationHalfSec = rateValue / 8
        aapsLogger.debug(LTag.PUMPCOMM, "CmdLargeBasalSet insulin=$insulin rateValue=$rateValue durationHalfSec=$durationHalfSec")
        val buf = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_BOLUS)
        buf.putInt(rateValue)
        buf.putInt(durationHalfSec)
        buf.putLong(0)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun getEventType(): EquilHistoryRecord.EventType =
        if (insulin == 0.0) EquilHistoryRecord.EventType.CANCEL_BOLUS else EquilHistoryRecord.EventType.SET_BOLUS

    companion object {
        private const val BIG_RATE: Float = 0.5f

        private fun fcvtzu(x: Float): Long = when {
            x.isNaN() || x <= 0f -> 0L
            x >= 4294967295.0f -> 0xFFFFFFFFL
            else -> x.toLong()
        }

        fun computeBolusFields(
            numBolus: Double,
            extraAmount: Double = 0.0,
            intervalSeconds: Int = 0,
            bigRate: Float = BIG_RATE
        ): IntArray {
            val doseMU = fcvtzu(numBolus.toFloat() * 1000.0f)
            val extraMU = fcvtzu(extraAmount.toFloat() * 1000.0f)
            val a = (((doseMU + 24L) / 25L) * 25L) and 0xFFFFFFFFL
            val diff = (a - extraMU) and 0xFFFFFFFFL
            val w9 = if (a <= extraMU) 0L else (((diff + 24L) / 25L) * 25L) and 0xFFFFFFFFL
            val timeBase = ((w9 + 49L) / 50L) and 0xFFFFFFFFL
            var w23 = fcvtzu((timeBase.toFloat()) / bigRate)
            if (w23 >= 2L) {
                val ratio = if (w23 != 0L) (w9 * 14400L) / (w23 * 25L) else 0L
                if (ratio < 11201L) w23 -= 1L
            }
            val field1 = if (w23 != 0L) w23 else if (numBolus == 0.0) 0L else 1L
            val w8 = (a - w9) and 0xFFFFFFFFL
            val field0 = (((w9 shl 2) and 0xFFFFFFFFL) * 0x51eb851fL) ushr 35
            val field2 = (((w8 shl 2) and 0xFFFFFFFFL) * 0x51eb851fL) ushr 35
            val field3 = intervalSeconds.toLong() and 0xFFFFFFFFL
            return intArrayOf(field0.toInt(), field1.toInt(), field2.toInt(), field3.toInt())
        }
    }
}
