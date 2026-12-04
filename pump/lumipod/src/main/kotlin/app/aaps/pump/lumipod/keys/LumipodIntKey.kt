package app.aaps.pump.lumipod.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.lumipod.R

enum class LumipodIntKey(
    override val key: String,
    override val defaultValue: Int,
    override val min: Int = Int.MIN_VALUE,
    override val max: Int = Int.MAX_VALUE,
    override val title: TextRef = TextRef.AndroidRes(0),
    override val preferenceType: PreferenceType = PreferenceType.TEXT_FIELD,
    override val entries: Map<Int, TextRef> = emptyMap(),
    override val calculatedDefaultValue: Boolean = false,
    override val engineeringModeOnly: Boolean = false,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val exportable: Boolean = true
) : IntPreferenceKey {

    /**
     * Bolus delivery rate, matching the pump's own `01 0a` setting and the official app's three
     * choices: **1.5, 3 or 15 U/min**. Stored as U/min x 10 (an [IntPreferenceKey] can't hold a
     * fraction) so the values are 15 / 30 / 150 -- see [app.aaps.pump.lumipod.manager.command.CmdBolusRatioSet]
     * and [app.aaps.pump.lumipod.manager.command.CmdLargeBasalSet].
     *
     * PLAN M.3 (2026-08-13) corrected an earlier guess of a 1..5 index: the field is a real U/min
     * rate, `f2 = insulin_U * 60 / rate` seconds. Measured on hardware: 2.0 U in 40 s at 3 U/min and
     * in 8 s at 15 U/min. **1.5 U/min is derived, not measured** -- it fits the captured `(field1,
     * field2) = (2,1)` payload and the formula, but no bolus was ever timed at that setting.
     *
     * Default **30** (3 U/min) is exactly the pre-M.3 shipped behaviour (`speed = 1` produced the
     * same 40 s/2.0 U figure), so nobody's delivery changes unless they touch the setting.
     *
     * PLAN M.5 (2026-08-13, BLOCKING, found on hardware): the key used to be named
     * `key_lumipod_bolus_speed` and held a 1..5 speed index (default 1). M.3 changed the *meaning*
     * of that same key to U/min x 10 without renaming it, so every upgraded install still held the
     * old value `1`, silently reinterpreted as `1 / 10 = 0.1 U/min` -- thirty times too slow, and
     * the second of two back-to-back boluses was rejected because the pump was still busy. The key
     * was renamed here so every existing install falls back to the default (nothing migrates the
     * old value: a stored `1` is ambiguous between the two meanings and guessing wrong changes an
     * insulin delivery rate). Always read this through [clampedBolusRateTenths], never via a raw
     * `preferences.get(BolusSpeed)`, so a stale or hand-edited value out of range is treated as
     * absent rather than divided by 10 blindly.
     */
    BolusSpeed(
        key = "key_lumipod_bolus_rate_tenths",
        defaultValue = 30,
        min = 15,
        max = 150,
        title = TextRef.AndroidRes(R.string.lumipod_settings_bolus_speed),
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            15 to TextRef.AndroidRes(R.string.lumipod_bolus_speed_1_5),
            30 to TextRef.AndroidRes(R.string.lumipod_bolus_speed_3),
            150 to TextRef.AndroidRes(R.string.lumipod_bolus_speed_15)
        )
    ),

    /**
     * Pump-side low-insulin alarm threshold, in whole units. Written into `01 05` at LE16[4] as
     * `units * RATE_SCALE` — verified 2026-08-11 by changing it 10 U -> 20 U and watching the field
     * go 1600 -> 3200 with nothing else in the blob moving. The official app refuses anything above
     * 50 U, hence the max. See doc J.4.2.
     */
    LowInsulinThreshold(
        key = "key_lumipod_low_insulin_threshold",
        defaultValue = 10,
        min = 0,
        max = 50,
        title = TextRef.AndroidRes(R.string.lumipod_settings_low_insulin_threshold)
    ),

    /**
     * Pump-side delivery auto-suspend safety timer, in hours -- only meaningful while
     * [app.aaps.pump.lumipod.keys.LumipodBooleanKey.AutoOffEnabled] is on (see its kdoc: on the
     * wire, `0` *is* "disabled", there is no separate flag). Written into `01 05` at LE32[4] as
     * `hours * 3600` -- see [app.aaps.pump.lumipod.manager.command.CmdSettingSet.withAutoOffTime]'s
     * kdoc for the full RE trail (official app: `pump_alarm_auto_off`, `setting_auto_close2`).
     *
     * Default **12** mirrors the official app's own fallback (`PumpSettingFragment` resets the
     * stored value to 12 h whenever the switch is turned on from a stored `0`) -- it is what this
     * preference's own *hours* picker offers first if the user enables the timer, not a value that
     * gets written on its own; [LumipodBooleanKey.AutoOffEnabled] defaulting to false is what keeps
     * every existing install's pump behaviour unchanged until the user opts in. Bounds are an
     * unconfirmed placeholder (see [app.aaps.pump.lumipod.manager.command.CmdSettingSet.MIN_AUTO_OFF_HOURS]).
     */
    AutoOffTimeHours(
        key = "key_lumipod_auto_off_time_hours",
        defaultValue = 12,
        min = 1,
        max = 72,
        title = TextRef.AndroidRes(R.string.lumipod_settings_auto_off_time),
        dependency = LumipodBooleanKey.AutoOffEnabled
    );

    companion object {

        /**
         * [BolusSpeed] guarded by its declared `min..max` (PLAN M.5). `preferences.get(IntPreferenceKey)`
         * does not clamp a persisted value on read -- it only applies `min`/`max` in the settings UI --
         * so a value written under a since-changed unit (or a hand-edited preferences file) would
         * otherwise flow straight into the dosing-rate formula. Any value outside `15..150` is treated
         * as absent and the default (30 = 3 U/min) is used instead.
         */
        fun clampedBolusRateTenths(preferences: Preferences): Int {
            val stored = preferences.get(BolusSpeed)
            return if (stored in BolusSpeed.min..BolusSpeed.max) stored else BolusSpeed.defaultValue
        }
    }
}
