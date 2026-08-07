package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CmdCapacityGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    var reservoirUnits: Int = 0
        private set

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_CAPACITY)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        val buf = ByteBuffer.wrap(plaintext, 2, plaintext.size - 2).order(ByteOrder.LITTLE_ENDIAN)
        reservoirUnits = buf.int
        aapsLogger.debug(LTag.PUMPCOMM, "CmdCapacityGet reservoir=$reservoirUnits")
        equilManager.setCurrentInsulin(reservoirUnits)
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
