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

class CmdTempBasalGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    var step: Int = 0
        private set
    var time: Int = 0
        private set

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_TEMP_BASAL)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 14 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_TEMP_BASAL) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdTempBasalGet invalid response length=${plaintext.size}")
            return
        }
        val buf = ByteBuffer.wrap(plaintext, 6, plaintext.size - 6).order(ByteOrder.LITTLE_ENDIAN)
        step = buf.int
        time = buf.int
        aapsLogger.debug(LTag.PUMPCOMM, "CmdTempBasalGet step=$step time=$time")
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
