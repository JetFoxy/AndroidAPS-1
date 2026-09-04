package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * Operational unpair command — tells the pump to forget this pairing at the protocol level.
 * Sent through the active session envelope.
 *
 * PLAN R.1 (2026-09-04): the wire shape was previously an unverified guess (a dedicated `0xF0`
 * subtype on the base class's port fallback, matching nothing the pump would recognize) built
 * on a wrong native equivalent — `BleController::unpair()` looked like the obvious candidate but
 * disassembles to a dead stub (`return 0xffff` unconditionally; `nm -D`/`objdump` on
 * `libblecomm-lib.so`, no capture). The real command was found by tracing what the official
 * app's "Отменить контроль помпы" button actually does end to end:
 *
 * 1. `PumpManager.pumpUnPair()` (Kotlin) itself sends nothing — confirmed by decompile *and*
 *    disassembly of `BleController::unregister()`, which is pure local bookkeeping (erase from
 *    an in-memory controller map, `delete this`), no wire traffic either.
 * 2. `pumpUnPair()` only *runs* as a reaction to `PumpModel.onMessagePump()`'s `operation == 5`
 *    case, which logs "泵体解绑成功" (pump-body-unbind-succeeded) — i.e. the unbind is something
 *    the *pump* confirms, not something the app decides locally.
 * 3. Live capture (2026-09-04) of the same button showed exactly one operational-session round
 *    trip (same LibFrame chunking `CmdLumipodSession` already speaks) immediately before that
 *    `operation == 5` callback fired.
 * 4. `PumpController::clearAddress()` and `PumpController::setAddress()` disassemble to the
 *    *same* call — `BleController::send(port=0x01, op=CMD_SET, param=0x03, data, len=6)` — the
 *    only difference is the 6-byte payload: the pod's serial for `setAddress()` (pairing),
 *    all-zero for `clearAddress()` (unpair). See [LumipodOperationalCodec.SUBTYPE_ADDRESS] for
 *    the full port/subtype derivation.
 *
 * If the pump doesn't accept this from an AAPS-established session for any reason, the caller's
 * fallback — BLE disconnect + local credential clear — still guarantees local cleanup regardless.
 */
class CmdLumipodUnPair(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_KEEPALIVE

    override fun buildPayload(): ByteArray {
        aapsLogger.debug(LTag.PUMPCOMM, "CmdLumipodUnPair: sending clear-address (SET_ADDRESS with zeroed serial)")
        return byteArrayOf(LumipodOperationalCodec.CMD_SET, LumipodOperationalCodec.SUBTYPE_ADDRESS) + ByteArray(ADDRESS_LENGTH)
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null

    companion object {
        /** Same 6-byte field `PumpController::setAddress()` fills with the pod's serial. */
        private const val ADDRESS_LENGTH: Int = 6
    }
}
