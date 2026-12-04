package app.aaps.pump.equil.events

import app.aaps.core.interfaces.rx.events.Event

/**
 * A pump alarm read from the pump history.
 *
 * @param sound false for an old alarm that is only read now (AAPS was off or out of range), so it
 * does not sound as if it had just happened
 * @param port/type/level/parm the raw `(port, type, level, parm)` bytes of the history record the
 * alarm was raised from — the PumpEventType triple is `(port, type, level)` packed 24-bit
 * big-endian. Null when the alarm does not come from a history record (bolus-outcome texts).
 * Populated since P.E2 of doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md; before that the event
 * carried only the resolved string, which left Lumipod unable to classify it.
 * @param eventIndex the pump's absolute history index of that record, for
 * `CmdEventConfirmSet` (acknowledging the alarm latch)
 */
data class EventEquilAlarm(
    var tips: String,
    val sound: Boolean = true,
    val port: Int? = null,
    val type: Int? = null,
    val level: Int? = null,
    val parm: Int? = null,
    val eventIndex: Int? = null
) : Event()
