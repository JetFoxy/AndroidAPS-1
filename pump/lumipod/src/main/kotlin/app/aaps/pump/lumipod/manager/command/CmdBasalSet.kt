package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilBasalValuesRecord
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.driver.definition.BasalSchedule
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdBasalSet(
    var basalSchedule: BasalSchedule,
    var profile: Profile,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(2 + 48 * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_BASAL_PROFILE)
        val hourlyEntries = basalSchedule.getEntries()
        for (entry in hourlyEntries) {
            val value = (entry.rate * LumipodOperationalCodec.RATE_SCALE / 2).toInt()
            val slot: Int = (value and 0xFFFF)
            buf.putShort(slot.toShort())
            buf.putShort(slot.toShort())
        }
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        aapsLogger.debug(LTag.PUMPCOMM, "CmdBasalSet payload (${result.size}B): ${result.joinToString { "%02x".format(it) }}")
        return result
    }

    override fun getEventType(): EquilHistoryRecord.EventType = EquilHistoryRecord.EventType.SET_BASAL_PROFILE

    override fun fillHistoryRecord(record: EquilHistoryRecord) {
        record.basalValuesRecord = EquilBasalValuesRecord(listOf(*profile.getBasalValues()))
    }
}
