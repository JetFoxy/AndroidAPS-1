package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/** Reads the rewind/prime busy flag while the preparation motor is running. */
class CmdFillBusyGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    // The fill-related 02 01 busy poll is sent on the control port.
    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    var busy: Boolean = true
        private set

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_DEVICE_INFO)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 7 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_DEVICE_INFO) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdFillBusyGet invalid response length=${plaintext.size}")
            return
        }
        busy = plaintext[6].toInt() != 0
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
