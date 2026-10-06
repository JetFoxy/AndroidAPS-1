package app.aaps.pump.medtronic.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.medtronic.R

enum class MedtronicBooleanPreferenceKey(
    override val key: String,
    override val defaultValue: Boolean,
    private val titleResId: Int,
    private val summaryResId: Int? = null,
) : BooleanPreferenceKey {

    SetNeutralTemp(
        key = "set_neutral_temps",
        defaultValue = true,
        titleResId = R.string.set_neutral_temps_title,
        summaryResId = R.string.set_neutral_temps_summary
    ),
    LogInsulinChange(
        key = "mdt_log_insulin_change",
        defaultValue = true,
        titleResId = R.string.log_insulin_change_title,
        summaryResId = R.string.log_insulin_change_summary
    ),
    LogBatteryChange(
        key = "mdt_log_battery_change",
        defaultValue = true,
        titleResId = R.string.log_battery_change_title,
        summaryResId = R.string.log_battery_change_summary
    ),
    ;

    override val title: TextRef = TextRef.AndroidRes(titleResId)
    override val summary: TextRef? = summaryResId?.let { TextRef.AndroidRes(it) }
}
