package app.aaps.pump.lumipod.manager

import app.aaps.pump.lumipod.R

/**
 * Pump-side event codes from the official app's `PumpEventType`, needed by
 * [app.aaps.pump.lumipod.manager.command.CmdEventConfirmSet] (PLAN P.7 — acknowledging the
 * pump's own alarm latch, i.e. the orange LED) and by the error-code catch-up
 * (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md, P.E2).
 *
 * Each `event` int here is the pump's own 24-bit big-endian `(category, level, parm)` triple —
 * the exact same triple the pump advertises (PLAN P.0.2), the one `decodeHistory` re-derives
 * from every history record, and the one
 * `setEventConfirmed(uint16 eventIndex, uint32 event, uint8 eventValue)` re-packs onto the wire.
 *
 * The full table (38 wire codes + the ALERT/RECOVER sets) is transcribed verbatim from the
 * official Lumipod **2.4.2** app, `com.microtechmd.pda.entity.contants.PumpEventType`
 * (jadx, 2026-11-22). The six phone-side constants of that class (ALARM_PUMP_TEST=2,
 * EVENT_RECORD_BOLUS=2100, EVENT_POWER_ON_RESET_CHARGEE=2101, EVENT_RECORD_BOLUS_EXTENDS=2102,
 * PUMP_SIGNL_MISS=12, PDA_LOW_CAP=11) never travel the wire and are intentionally absent;
 * the literals 12/11 do appear inside [ALERT_EVENTS] for fidelity with the official set.
 *
 * Category 3 = auto/smart (CGM-linked, unreachable without the app's CGM mode), 4 = pump,
 * 5 = battery/charge. See `LumipodAlarmEventTest` for the invariants.
 */
object LumipodAlarmEvent {

    /** category=4 (pump), level=1, parm=1 — reservoir low warning. `0x040101`. */
    const val WARNING_PUMP_RESERVOIR_LOW: Int = 262401

    /** category=4 (pump), level=1, parm=2 — reservoir empty alarm. `0x040102`. */
    const val ALARM_PUMP_RESERVOIR_EMPTY: Int = 262402

    // --- notifications (category 4, pump) ---

    /** `0x040000` — delivery rate changed. */
    const val NOTIFICATION_PUMP_DELIVER_RATE_CHANGED: Int = 262144

    /** `0x040500` — delivery suspended. */
    const val NOTIFICATION_PUMP_DELIVER_SUSPEND: Int = 263424

    /** `0x040c00` — delivery suspended 15 min. */
    const val NOTIFICATION_PUMP_DELIVER_SUSPEND_15: Int = 265216

    /** `0x040300` — piston back to position after delivery ("motor reversal" in equil's table). */
    const val NOTIFICATION_PUMP_BACK: Int = 262912

    /** `0x040900` — pump reported an event the official table does not name. */
    const val NOTIFICATION_MORE_UNKOWN: Int = 264448

    /** `0x040600` — about to auto-off (no alarm yet). */
    const val NOTIFICATION_PUMP_ABOUT_TO_AUTO_OFF: Int = 263680

    /** `0x040700` — priming. */
    const val NOTIFICATION_PUMP_PRIMING: Int = 263936

    /** `0x040800` — rewinding (an ordinary Lumipod fill, P.3). */
    const val NOTIFICATION_PUMP_REWINDING: Int = 264192

    /** `0x040a00` — temp basal started. */
    const val NOTIFICATION_PUMP_TEMPBASEL_BEGIN: Int = 264704

    /** `0x040b00` — temp basal finished. */
    const val NOTIFICATION_PUMP_TEMPBASEL_END: Int = 264960

    // --- warnings (category 4/5, pump/battery) ---

    /** `0x040601` — about to auto-off warning. */
    const val WARNING_PUMP_ABOUT_TO_AUTO_OFF: Int = 263681

    /** `0x050001` — pump battery low. */
    const val WARNING_PUMP_CAPACITY_LOW: Int = 327681

    /** `0x030101` — smart max-inject continue. */
    const val WARNING_SMART_MAX_INJECT_CONTINUE: Int = 196865

    /** `0x030201` — smart inject stop. */
    const val WARNING_SMART_INJECT_STOP: Int = 197121

    /** `0x030401` — smart glucose missed. */
    const val WARNING_SMART_GLUCOSE_MISS: Int = 197633

    // --- alarms (category 4/5) ---

    /** `0x040202` — **occlusion; the pump stops delivery itself**. `eventOf(4, 2, 2)`. */
    const val ALARM_PUMP_OCCLUSION: Int = 262658

    /** `0x040302` — motor error, delivery stopped. */
    const val ALARM_PUMP_MOTOR_ERROR: Int = 262914

    /** `0x040602` — auto-off executed. */
    const val ALARM_PUMP_AUTO_OFF: Int = 263682

    /** `0x050002` — pump battery empty, delivery stopped. */
    const val ALARM_PUMP_CAPACITY_EMPTY: Int = 327682

    /** `0x050102` — abnormal delivery stop. */
    const val ALARM_PUMP_ABNORMAL_DELIVER_STOP: Int = 327938

    /** `0x050202` — button malfunction. */
    const val ALARM_PUMP_BUTTON_ERROR: Int = 328194

    // --- notifications (category 3, auto/smart CGM mode; unreachable for Lumipod) ---

    /** `0x030000` — misc status. */
    const val NOTIFICATION_MORE_STATUS: Int = 196608

    /** `0x030100` — auto basal at max. */
    const val NOTIFICATION_AUTO_BASEL_MAX: Int = 196864

    /** `0x030200` — auto basal zero. */
    const val NOTIFICATION_AUTO_BASEL_ZERO: Int = 197120

    /** `0x030300` — auto basal paused 4 h. */
    const val NOTIFICATION_AUTO_PAUSE_BASEL_4HOUR: Int = 197376

    /** `0x030500` — glucose changed. */
    const val NOTIFICATION_AUTO_GLUCOSE_CHANGE: Int = 197888

    /** `0x030700` — auto mode changed. */
    const val NOTIFICATION_AUTO_MODE_CHANGE: Int = 198400

    /** `0x030800` — CGM error. */
    const val NOTIFICATION_AUTO_CGM_ERROR: Int = 198656

    /** `0x030900` — CGM expired. */
    const val NOTIFICATION_AUTO_CGM_EXPRIED: Int = 198912

    /** `0x030a00` — new sensor. */
    const val NOTIFICATION_AUTO_SENSOR_NEW: Int = 199168

    /** `0x030b00` — CGM missing. */
    const val NOTIFICATION_AUTO_CGMS_MISS: Int = 199424

    /** `0x030c00` — auto pause changed. */
    const val NOTIFICATION_AUTO_PAUSE_CHANGE: Int = 199680

    /** `0x030d00` — low-glucose pause. */
    const val NOTIFICATION_AUTO_LOW_GLUCOSE: Int = 199936

    // --- notifications (category 5, charge/magnet) ---

    /** `0x050100` — power-on reset. */
    const val NOTIFICATION_PUMP_POWER_ON_RESET: Int = 327936

    /** `0x050400` — big magnetic field detected. */
    const val NOTIFICATION_PUMP_BIG_MAGNETIC: Int = 328448

    /** `0x050600` — charging state. */
    const val NOTIFICATION_PUMP_CHARGE: Int = 328704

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

    /**
     * Compose the packed 24-bit `event` code from a history record's `(port, type, level)` bytes
     * — the inverse of [decompose]. `decodeHistory` stores those bytes as
     * `EquilHistoryPump.port/type/level`; this rebuilds the PumpEventType code from them
     * (the P.7 record-layout resolution, doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md).
     */
    fun eventOf(category: Int, level: Int, parm: Int): Int =
        ((category and 0xFF) shl 16) or ((level and 0xFF) shl 8) or (parm and 0xFF)

    /** Every wire event of the 2.4.2 table, packed code -> official constant name. */
    val EVENT_NAMES: Map<Int, String> = mapOf(
        NOTIFICATION_MORE_STATUS to "NOTIFICATION_MORE_STATUS",
        NOTIFICATION_AUTO_BASEL_MAX to "NOTIFICATION_AUTO_BASEL_MAX",
        NOTIFICATION_AUTO_BASEL_ZERO to "NOTIFICATION_AUTO_BASEL_ZERO",
        NOTIFICATION_AUTO_PAUSE_BASEL_4HOUR to "NOTIFICATION_AUTO_PAUSE_BASEL_4HOUR",
        WARNING_SMART_MAX_INJECT_CONTINUE to "WARNING_SMART_MAX_INJECT_CONTINUE",
        WARNING_SMART_INJECT_STOP to "WARNING_SMART_INJECT_STOP",
        NOTIFICATION_AUTO_GLUCOSE_CHANGE to "NOTIFICATION_AUTO_GLUCOSE_CHANGE",
        WARNING_SMART_GLUCOSE_MISS to "WARNING_SMART_GLUCOSE_MISS",
        NOTIFICATION_AUTO_MODE_CHANGE to "NOTIFICATION_AUTO_MODE_CHANGE",
        NOTIFICATION_AUTO_CGM_ERROR to "NOTIFICATION_AUTO_CGM_ERROR",
        NOTIFICATION_AUTO_CGM_EXPRIED to "NOTIFICATION_AUTO_CGM_EXPRIED",
        NOTIFICATION_AUTO_SENSOR_NEW to "NOTIFICATION_AUTO_SENSOR_NEW",
        NOTIFICATION_AUTO_CGMS_MISS to "NOTIFICATION_AUTO_CGMS_MISS",
        NOTIFICATION_AUTO_PAUSE_CHANGE to "NOTIFICATION_AUTO_PAUSE_CHANGE",
        NOTIFICATION_AUTO_LOW_GLUCOSE to "NOTIFICATION_AUTO_LOW_GLUCOSE",
        NOTIFICATION_PUMP_DELIVER_RATE_CHANGED to "NOTIFICATION_PUMP_DELIVER_RATE_CHANGED",
        WARNING_PUMP_RESERVOIR_LOW to "WARNING_PUMP_RESERVOIR_LOW",
        ALARM_PUMP_RESERVOIR_EMPTY to "ALARM_PUMP_RESERVOIR_EMPTY",
        ALARM_PUMP_OCCLUSION to "ALARM_PUMP_OCCLUSION",
        NOTIFICATION_PUMP_BACK to "NOTIFICATION_PUMP_BACK",
        ALARM_PUMP_MOTOR_ERROR to "ALARM_PUMP_MOTOR_ERROR",
        NOTIFICATION_PUMP_DELIVER_SUSPEND to "NOTIFICATION_PUMP_DELIVER_SUSPEND",
        NOTIFICATION_PUMP_ABOUT_TO_AUTO_OFF to "NOTIFICATION_PUMP_ABOUT_TO_AUTO_OFF",
        WARNING_PUMP_ABOUT_TO_AUTO_OFF to "WARNING_PUMP_ABOUT_TO_AUTO_OFF",
        ALARM_PUMP_AUTO_OFF to "ALARM_PUMP_AUTO_OFF",
        NOTIFICATION_PUMP_PRIMING to "NOTIFICATION_PUMP_PRIMING",
        NOTIFICATION_PUMP_REWINDING to "NOTIFICATION_PUMP_REWINDING",
        NOTIFICATION_MORE_UNKOWN to "NOTIFICATION_MORE_UNKOWN",
        NOTIFICATION_PUMP_TEMPBASEL_BEGIN to "NOTIFICATION_PUMP_TEMPBASEL_BEGIN",
        NOTIFICATION_PUMP_TEMPBASEL_END to "NOTIFICATION_PUMP_TEMPBASEL_END",
        NOTIFICATION_PUMP_DELIVER_SUSPEND_15 to "NOTIFICATION_PUMP_DELIVER_SUSPEND_15",
        NOTIFICATION_PUMP_POWER_ON_RESET to "NOTIFICATION_PUMP_POWER_ON_RESET",
        ALARM_PUMP_ABNORMAL_DELIVER_STOP to "ALARM_PUMP_ABNORMAL_DELIVER_STOP",
        WARNING_PUMP_CAPACITY_LOW to "WARNING_PUMP_CAPACITY_LOW",
        ALARM_PUMP_CAPACITY_EMPTY to "ALARM_PUMP_CAPACITY_EMPTY",
        ALARM_PUMP_BUTTON_ERROR to "ALARM_PUMP_BUTTON_ERROR",
        NOTIFICATION_PUMP_BIG_MAGNETIC to "NOTIFICATION_PUMP_BIG_MAGNETIC",
        NOTIFICATION_PUMP_CHARGE to "NOTIFICATION_PUMP_CHARGE"
    )

    /**
     * The official 2.4.2 `ALERT_TYPE` verbatim — the events the app shows as a popup alert.
     * The trailing literals 12/11 are that table's own phone-side entries (signal-missed,
     * PDA-battery-low), kept for fidelity; they can never arrive as a wire triple.
     */
    val ALERT_EVENTS: Set<Int> = setOf(
        NOTIFICATION_AUTO_LOW_GLUCOSE,
        NOTIFICATION_PUMP_ABOUT_TO_AUTO_OFF,
        WARNING_SMART_GLUCOSE_MISS,
        WARNING_SMART_INJECT_STOP,
        WARNING_SMART_MAX_INJECT_CONTINUE,
        WARNING_PUMP_CAPACITY_LOW,
        WARNING_PUMP_ABOUT_TO_AUTO_OFF,
        WARNING_PUMP_RESERVOIR_LOW,
        ALARM_PUMP_CAPACITY_EMPTY,
        ALARM_PUMP_RESERVOIR_EMPTY,
        ALARM_PUMP_OCCLUSION,
        ALARM_PUMP_MOTOR_ERROR,
        ALARM_PUMP_ABNORMAL_DELIVER_STOP,
        ALARM_PUMP_BUTTON_ERROR,
        ALARM_PUMP_AUTO_OFF,
        12,
        11
    )

    /**
     * The official 2.4.2 `RECOVER_EVENT_TYPE` verbatim — after these eight the pump needs a
     * recovery action (rewind/replace/reset). [NOTIFICATION_PUMP_PRIMING]/[NOTIFICATION_PUMP_REWINDING]
     * are in the official set too: they are recoveries of the fill kind, not faults.
     */
    val RECOVER_EVENTS: Set<Int> = setOf(
        ALARM_PUMP_CAPACITY_EMPTY,
        ALARM_PUMP_RESERVOIR_EMPTY,
        ALARM_PUMP_OCCLUSION,
        ALARM_PUMP_MOTOR_ERROR,
        ALARM_PUMP_ABNORMAL_DELIVER_STOP,
        ALARM_PUMP_AUTO_OFF,
        NOTIFICATION_PUMP_PRIMING,
        NOTIFICATION_PUMP_REWINDING
    )

    /** Official constant name of a packed event code, or null when the 2.4.2 table does not know it. */
    fun nameOf(event: Int): String? = EVENT_NAMES[event]

    /**
     * P.E3 completion (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): alert-grade events that
     * **equil's shared alarm table cannot resolve** get their user-facing text from here, so the
     * Lumipod driver can raise them itself (battery-empty `(5,0,2)`, button-error `(5,2,2)`, the
     * reservoir/battery-low warnings, about-to-auto-off). Codes the shared table does resolve keep
     * equil's own localized strings — [CmdHistoryGet] checks `getEquilError(...).isNotEmpty()`
     * first and never reaches this map for them. Texts follow the official 2.4.2 app.
     */
    private val EVENT_TEXTS: Map<Int, Int> = mapOf(
        WARNING_PUMP_RESERVOIR_LOW to R.string.lumipod_alert_reservoir_low,
        WARNING_PUMP_CAPACITY_LOW to R.string.lumipod_alert_battery_low,
        ALARM_PUMP_CAPACITY_EMPTY to R.string.lumipod_alert_battery_empty,
        ALARM_PUMP_BUTTON_ERROR to R.string.lumipod_alert_button_error,
        NOTIFICATION_PUMP_ABOUT_TO_AUTO_OFF to R.string.lumipod_alert_about_to_auto_off
    )

    /** String resource of the official alert text for a packed event code, or null when unlisted. */
    fun textResOf(event: Int): Int? = EVENT_TEXTS[event]
}
