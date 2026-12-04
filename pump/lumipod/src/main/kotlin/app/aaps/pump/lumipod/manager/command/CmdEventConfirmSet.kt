package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * SET_EVENT_CONFIRMED (PLAN P.7) — acknowledges the pump's **own** alarm latch (the orange LED),
 * which is separate from AAPS's phone-side `EquilBooleanKey.AlarmInsulin10/5`. Confirmed on
 * hardware 2026-08-30: raising the low-insulin threshold to 40 U at 34 U remaining lit the LED,
 * and lowering it back to 31 U did **not** clear it. Today only the official app can clear it;
 * this is that command.
 *
 * From `libblecomm-lib.so` `PumpController::setEventConfirmed(uint16 eventIndex, uint32 event,
 * uint8 eventValue)` — see `doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md` § "P.7 SOLVED" for
 * the `objdump` this is transcribed from: `BleController::send(port=5, cmd=1, subtype=2, data,
 * len=6)`.
 *
 * **SAFETY.** Port 5 is [LumipodOperationalCodec.PORT_CONFIG] ("0505"), *not*
 * [LumipodOperationalCodec.PORT_CONTROL] ("0404"). Subtype `0x02` on `PORT_CONTROL` is
 * [LumipodOperationalCodec.SUBTYPE_BASAL_PROFILE] — a basal profile *write*. The wire port is
 * the only thing that separates "acknowledge an alarm" from "change insulin delivery" for this
 * subtype byte; see the dedicated `wirePort` test in `CmdEventConfirmSetTest` for exactly why it
 * exists.
 *
 * [eventIndex] and [eventValue] are **not confirmed** — see the kdoc on the "Clear pump alarm"
 * action in `LumipodPumpPlugin` for what is and is not known about them.
 */
class CmdEventConfirmSet(
    private val eventIndex: Int,
    private val event: Int,
    private val eventValue: Int,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    // Widened from the base class's `protected` on purpose: PLAN P.7's most important test
    // asserts this stays PORT_CONFIG, never PORT_CONTROL (see class kdoc "SAFETY"), and that
    // assertion needs to read the property from the test class.
    public override val wirePort: String = LumipodOperationalCodec.PORT_CONFIG

    /**
     * Raw status byte from the pump's ack, or null when the reply was not an EVENT_CONFIRM ack.
     * Added 2026-11-25 after a hardware occlusion: the transport reported SUCCESS for both acks
     * while the pod kept its alarm, and this command had never looked at the reply at all.
     */
    var ackStatus: Int? = null
        private set

    override fun parseOperationalResponse(plaintext: ByteArray) {
        ackStatus = null
        aapsLogger.debug(
            LTag.PUMPCOMM,
            "EventConfirm response len=${plaintext.size} hex=${Utils.bytesToHex(plaintext)}"
        )
        if (plaintext.size < 7 || plaintext[4] != LumipodOperationalCodec.CMD_ACK || plaintext[5] != LumipodOperationalCodec.SUBTYPE_EVENT_CONFIRM) {
            aapsLogger.debug(LTag.PUMPCOMM, "EventConfirm not an EVENT_CONFIRM ack")
            return
        }
        ackStatus = plaintext[6].toInt() and 0xff
        aapsLogger.debug(LTag.PUMPCOMM, "EventConfirm ack status=$ackStatus")
    }

    override fun buildPayload(): ByteArray {
        val category = (event shr 16) and 0xFF
        val level = (event shr 8) and 0xFF
        val parm = event and 0xFF
        val payload = byteArrayOf(
            LumipodOperationalCodec.CMD_SET,
            LumipodOperationalCodec.SUBTYPE_EVENT_CONFIRM,
            eventIndex.toByte(),
            (eventIndex shr 8).toByte(),
            category.toByte(),
            level.toByte(),
            parm.toByte(),
            eventValue.toByte()
        )
        // The first hardware trial of this command is also the experiment that settles whether
        // eventIndex/eventValue are right (see class kdoc) -- the bytes actually sent must be in
        // the log, not just the generic "OpCmd send" line the base class already emits.
        aapsLogger.debug(
            LTag.PUMPCOMM,
            "EventConfirm send port=$wirePort payload=${payload.joinToString(" ") { "%02x".format(it) }} " +
                "(eventIndex=$eventIndex event=$event cat=$category level=$level parm=$parm eventValue=$eventValue)"
        )
        return payload
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
