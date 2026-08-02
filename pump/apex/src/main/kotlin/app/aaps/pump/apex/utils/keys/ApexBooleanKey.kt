package app.aaps.pump.apex.utils.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.pump.apex.R

enum class ApexBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val titleResId: Int = 0,
    override val summaryResId: Int? = null,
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
) : BooleanPreferenceKey {
    LogInsulinChange("apex_log_insulin_change", true, titleResId = R.string.apex_log_insulin_change, defaultedBySM = true),
    LogCannulaChange("apex_log_cannula_change", true, titleResId = R.string.apex_log_cannula_change, defaultedBySM = true),
    LogBatteryChange("apex_log_battery_change", true, titleResId = R.string.apex_log_battery_change, defaultedBySM = true),
    CalculateBatteryPercentage("apex_calc_battery_percentage", true, titleResId = R.string.apex_calc_battery_percentage, defaultedBySM = true),
    HideSerial("apex_hide_serial", true, titleResId = R.string.apex_hide_serial, defaultedBySM = true),
    FetchFillHistory(
        "apex_fetch_fill_history", true,
        titleResId = R.string.apex_fetch_fill_history,
        summaryResId = R.string.apex_fetch_fill_history_summary,
        defaultedBySM = true
    ),
}
