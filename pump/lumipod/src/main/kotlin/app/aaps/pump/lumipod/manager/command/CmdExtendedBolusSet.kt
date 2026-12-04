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

class CmdExtendedBolusSet(
    var insulin: Double,
    var durationInMinutes: Int,
    var cancel: Boolean,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    override fun buildPayload(): ByteArray {
        val rateValue = (insulin * LumipodOperationalCodec.RATE_SCALE).toInt()
        val intervalSec = durationInMinutes * 60
        aapsLogger.debug(LTag.PUMPCOMM, "CmdExtendedBolusSet insulin=$insulin rateValue=$rateValue intervalSec=$intervalSec cancel=$cancel")
        val buf = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_BOLUS)
        buf.putInt(rateValue)
        buf.putInt(intervalSec)
        buf.putLong(0)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun getEventType(): EquilHistoryRecord.EventType =
        if (cancel) EquilHistoryRecord.EventType.CANCEL_EXTENDED_BOLUS
        else EquilHistoryRecord.EventType.SET_EXTENDED_BOLUS
}
