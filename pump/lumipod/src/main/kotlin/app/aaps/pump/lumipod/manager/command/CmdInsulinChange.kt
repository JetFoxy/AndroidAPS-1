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

class CmdInsulinChange(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    // Port is unknown; keep the base fallback until an official capture confirms it.

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_REWINDING)
        buf.putInt(32000)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 7 || plaintext[4] != LumipodOperationalCodec.CMD_ACK || plaintext[5] != LumipodOperationalCodec.SUBTYPE_REWINDING) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdInsulinChange invalid response length=${plaintext.size}")
            return
        }
        val status = plaintext[6].toInt() and 0xff
        equilManager.setInsulinChange(status)
        aapsLogger.debug(LTag.PUMPCOMM, "CmdInsulinChange status=$status")
    }

    override fun getEventType(): EquilHistoryRecord.EventType = EquilHistoryRecord.EventType.CHANGE_INSULIN
}
