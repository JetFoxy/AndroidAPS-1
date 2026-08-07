package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CmdSettingSet(
    maxBolus: Double,
    maxBasal: Double,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    private val bolusThresholdStep = (maxBolus * LumipodOperationalCodec.RATE_SCALE).toInt()
    private val basalThresholdStep = (maxBasal * LumipodOperationalCodec.RATE_SCALE).toInt()

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_SETTING)
        buf.putInt(0)                               // useTime
        buf.putInt(0)                               // autoCloseTime
        buf.putShort(1600.toShort())                // lowAlarm (reservoir empty threshold, 10U default)
        buf.putShort(0.toShort())                   // fastBolus (0=disabled)
        buf.putShort(2800.toShort())                // occlusion threshold
        buf.putShort(8.toShort())                   // insulinUnit
        buf.putShort(basalThresholdStep.toShort())
        buf.putShort(bolusThresholdStep.toShort())
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        aapsLogger.debug(LTag.PUMPCOMM, "CmdSettingSet bolusStep=$bolusThresholdStep basalStep=$basalThresholdStep")
        return result
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
