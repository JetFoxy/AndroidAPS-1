package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CmdTempBasalGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    var step: Int = 0
        private set
    var time: Int = 0
        private set

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_TEMP_BASAL)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        val buf = ByteBuffer.wrap(plaintext, 2, plaintext.size - 2).order(ByteOrder.LITTLE_ENDIAN)
        step = buf.int
        time = buf.int
        aapsLogger.debug(LTag.PUMPCOMM, "CmdTempBasalGet step=$step time=$time")
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
