package app.aaps.pump.lumipod.manager

/**
 * Pump-side event codes from the official app's `PumpEventType`, needed by
 * [app.aaps.pump.lumipod.manager.command.CmdEventConfirmSet] (PLAN P.7 — acknowledging the
 * pump's own alarm latch, i.e. the orange LED).
 *
 * Each `event` int here is the pump's own 24-bit big-endian `(category, level, parm)` triple —
 * the exact same triple the pump advertises (PLAN P.0.2) and the one
 * `setEventConfirmed(uint16 eventIndex, uint32 event, uint8 eventValue)` re-packs onto the wire.
 * See `doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md` § "P.7 SOLVED" for the disassembly this
 * is transcribed from. [WARNING_PUMP_RESERVOIR_LOW] = `0x040101` -> `(4,1,1)` is exactly the
 * advertisement triple P.0.2 already confirmed on hardware.
 */
object LumipodAlarmEvent {

    /** category=4 (pump), level=1, parm=1 — reservoir low warning. `0x040101`. */
    const val WARNING_PUMP_RESERVOIR_LOW: Int = 262401

    /** category=4 (pump), level=1, parm=2 — reservoir empty alarm. `0x040102`. */
    const val ALARM_PUMP_RESERVOIR_EMPTY: Int = 262402

    /** Decomposed `(category, level, parm)` triple of a packed [WARNING_PUMP_RESERVOIR_LOW]-style event. */
    data class EventTriple(val category: Int, val level: Int, val parm: Int)

    /**
     * Split a packed 24-bit big-endian `event` code into `(category, level, parm)` — the same
     * decomposition [app.aaps.pump.lumipod.manager.command.CmdEventConfirmSet] performs when it
     * builds its wire payload (`event >> 16`, `event >> 8`, `event >> 0`, each masked to one byte).
     */
    fun decompose(event: Int): EventTriple = EventTriple(
        category = (event shr 16) and 0xFF,
        level = (event shr 8) and 0xFF,
        parm = event and 0xFF
    )
}
