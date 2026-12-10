package app.aaps.plugins.calibration.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.calibration.CalibrationStrings
import app.aaps.plugins.calibration.jugglucong.CalibrationMath
import app.aaps.plugins.calibration.jugglucong.CalibrationTuning

/** Settings of the JugglucoNG calibration. The defaults are the JugglucoNG defaults. */
enum class JugglucoNgCalibrationStringKey(
    override val key: String,
    override val defaultValue: String,
    override val title: TextRef,
    override val entries: Map<String, TextRef>
) : StringPreferenceKey {

    Algorithm(
        key = "jugglucong_calibration_algorithm",
        defaultValue = CalibrationTuning.DEFAULT.algorithm,
        title = CalibrationStrings.jugglucong_algorithm_title,
        entries = mapOf(
            CalibrationMath.ALG_SANE_WEIGHTED_OLS to CalibrationStrings.jugglucong_algorithm_sane_weighted_ols,
            CalibrationMath.ALG_XDRIP_MEDIAN_SLOPE to CalibrationStrings.jugglucong_algorithm_xdrip_median_slope,
            CalibrationMath.ALG_TIME_WEIGHTED_ROBUST_REGRESSION to CalibrationStrings.jugglucong_algorithm_robust_regression,
            CalibrationMath.ALG_ELASTIC_TIME_WEIGHTED_INTERPOLATION to CalibrationStrings.jugglucong_algorithm_elastic_interpolation,
            CalibrationMath.ALG_ADAPTIVE_ENSEMBLE to CalibrationStrings.jugglucong_algorithm_adaptive_ensemble
        )
    ),
    WeightMode(
        key = "jugglucong_calibration_weight_mode",
        defaultValue = CalibrationTuning.DEFAULT.weightMode,
        title = CalibrationStrings.jugglucong_weight_mode_title,
        entries = mapOf(
            CalibrationMath.WEIGHT_FRESH to CalibrationStrings.jugglucong_weight_mode_fresh,
            CalibrationMath.WEIGHT_BALANCED to CalibrationStrings.jugglucong_weight_mode_balanced,
            CalibrationMath.WEIGHT_STABLE to CalibrationStrings.jugglucong_weight_mode_stable
        )
    );

    override val preferenceType: PreferenceType = PreferenceType.LIST
    override val isPassword: Boolean = false
    override val isPin: Boolean = false
}
