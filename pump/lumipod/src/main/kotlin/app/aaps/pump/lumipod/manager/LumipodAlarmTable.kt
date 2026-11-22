package app.aaps.pump.lumipod.manager

/**
 * Which of `EquilManager.getEquilError`'s seven `(port, type, level)` triples Equil's own alarm
 * table gets wrong for Lumipod hardware. Full audit of all 7 entries against the official
 * Lumipod app's decompiled `PumpEventType`/`ALERT_TYPE`/`HISTORY_NEED_SHOW_EVENTS` tables:
 * `doc/LUMIPOD_ALARM_TABLE_AUDIT_PLAN_2026-09-03.md`.
 *
 * ### What was broken
 *
 * `EquilManager.decodeData` resolves every advertisement's `(port, type, level)` triple against a
 * 7-entry table built from Equil's own alarm vocabulary and, whenever that resolves to a non-empty
 * string, fires it as a real `EventEquilAlarm` -- regardless of whether the triple means the same
 * thing on Lumipod. Two of the seven do not:
 *
 * - `(4, 8, 0)` resolves to "Equil auto off" but fires during an ordinary Lumipod fill (confirmed on
 *   hardware).
 * - `(4, 3, 0)` resolves to "Detected motor reversal", which the wire event genuinely means --
 *   it decodes to `NOTIFICATION_PUMP_BACK` in the official app's decompiled `PumpEventType` -- but
 *   the official app deliberately excludes it from both `ALERT_TYPE` (no popup) and
 *   `HISTORY_NEED_SHOW_EVENTS` (not even shown in pump history), grouping it with power-on-reset and
 *   glucose-change as an internal state transition, never a user-facing alarm.
 *
 * The other five audited triples were confirmed correct against those same decompiled tables and are
 * left untouched: `(4,2,2)` occlusion, `(4,3,2)` motor error, `(4,6,1)` about-to-auto-off warning,
 * `(4,6,2)` auto-off alarm, `(5,1,2)` abnormal delivery stop.
 *
 * ### Why AAPS derives this itself instead of editing `pump/equil`'s table
 *
 * `EquilManager`'s table is shared with the real Equil driver and reflects Equil's own alarm
 * vocabulary; teaching it Lumipod-specific exceptions would change equil's behaviour for a condition
 * never observed on real Equil hardware. This mirrors [LumipodReservoirAlarm]'s existing boundary --
 * Lumipod decides what it trusts from the shared table, without editing the table itself.
 *
 * Note this only gates what Lumipod's own `EventEquilAlarm` subscriber does with a known-wrong
 * triple (stop an in-progress bolus, raise its own alert). `EquilManager.decodeData` still shows its
 * own `Notification.FAILED_UPDATE_PROFILE` popup and writes an `EquilHistoryRecord` for either
 * triple before this table ever runs -- that path has no Lumipod override point and is a documented,
 * accepted gap, not something this table can close.
 */
object LumipodAlarmTable {

    private val KNOWN_WRONG_TRIPLES: Set<Triple<Int, Int, Int>> = setOf(
        Triple(4, 8, 0), // "Equil auto off" -- actually an ordinary Lumipod fill, not a shutdown
        Triple(4, 3, 0), // "Detected motor reversal" -- real, but never user-facing on Lumipod (NOTIFICATION_PUMP_BACK)
    )

    /**
     * @return true if `(port, type, level)` is a triple this table has confirmed means something
     *   different -- or nothing user-facing -- on Lumipod, despite `EquilManager.getEquilError`
     *   resolving it to a non-empty alarm string. A null component (any `EventEquilAlarm` not raised
     *   from the one construction site that populates them) is treated as unclassifiable, not wrong
     *   -- existing behaviour is kept rather than guessed at.
     */
    fun isKnownFalsePositive(port: Int?, type: Int?, level: Int?): Boolean {
        if (port == null || type == null || level == null) return false
        return Triple(port, type, level) in KNOWN_WRONG_TRIPLES
    }

    /**
     * P.E3 gate (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): true when `(port, type, level)`
     * is one of the official 2.4.2 `ALERT_TYPE` events — the set the official app shows as a
     * popup alert, **regardless of what the pump or the app is doing at that moment**. This is
     * what lets an occlusion on basal reach the user, which the bolus-performing-only gate of the
     * old `EventEquilAlarm` subscriber never did. The two [isKnownFalsePositive] triples
     * (`(4,8,0)` fill, `(4,3,0)` pump-back) are excluded even though `(4,3,0)` still resolves in
     * equil's shared alarm table; ordinary notifications (rate change, priming, suspend, ...) are
     * not user-facing on the official app either. Null components stay unclassifiable — same
     * conservative rule as [isKnownFalsePositive].
     */
    fun isUserFacingAlarm(port: Int?, type: Int?, level: Int?): Boolean {
        if (port == null || type == null || level == null) return false
        if (isKnownFalsePositive(port, type, level)) return false
        return LumipodAlarmEvent.eventOf(port, type, level) in LumipodAlarmEvent.ALERT_EVENTS
    }
}
