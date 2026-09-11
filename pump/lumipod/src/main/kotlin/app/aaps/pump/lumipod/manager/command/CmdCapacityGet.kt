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

class CmdCapacityGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    var reservoirUnits: Int = 0
        private set

    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_CAPACITY)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 10 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_CAPACITY) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdCapacityGet invalid response length=${plaintext.size}")
            return
        }
        val buf = ByteBuffer.wrap(plaintext, 6, plaintext.size - 6).order(ByteOrder.LITTLE_ENDIAN)
        reservoirUnits = buf.int
        aapsLogger.debug(LTag.PUMPCOMM, "CmdCapacityGet reservoir=$reservoirUnits")
        // PLAN O.3.1: this command is currently UNREFERENCED -- nothing in the driver queues it.
        // Before re-enabling it, note that `02 09` is a command the official app never sends, its
        // value never moved across a full fill (it read a constant 1731 either side), and the live
        // reservoir now comes from the BLE advertisement via EquilManager.decodeData. Re-adding this
        // writer would put a second, wrong source back on top of the working one -- the exact defect
        // O.3.1 removed. See also PLAN I.2.
        equilManager.setCurrentInsulin(reservoirUnits)
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
