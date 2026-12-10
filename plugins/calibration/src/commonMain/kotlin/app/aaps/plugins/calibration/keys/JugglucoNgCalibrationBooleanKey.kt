package app.aaps.plugins.calibration.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.calibration.CalibrationStrings

/** On/off settings of the JugglucoNG calibration. */
enum class JugglucoNgCalibrationBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val title: TextRef,
    override val summary: TextRef?
) : BooleanPreferenceKey {

    /** Keep the correction within 3 mmol/L (54 mg/dL) either way. On by default. */
    LimitCorrection(
        key = "jugglucong_calibration_limit_correction",
        defaultValue = true,
        title = CalibrationStrings.jugglucong_limit_correction_title,
        summary = CalibrationStrings.jugglucong_limit_correction_summary
    );

    override val preferenceType: PreferenceType = PreferenceType.SWITCH
}
