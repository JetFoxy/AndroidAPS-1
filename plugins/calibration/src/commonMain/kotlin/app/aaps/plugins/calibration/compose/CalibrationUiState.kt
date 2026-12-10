package app.aaps.plugins.calibration.compose

import androidx.compose.runtime.Immutable
import app.aaps.core.data.model.CAL
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.calibration.CalibrationFit

@Immutable
data class CalibrationUiState(
    val sessionStart: Long? = null,
    val warmUpEndsAt: Long? = null,
    val isInWarmUp: Boolean = false,
    val entries: List<CAL> = emptyList(),
    val fit: CalibrationFit? = null,
    val now: Long = 0L,
    val selectedEntryId: Long? = null,
    val glucoseUnit: GlucoseUnit = GlucoseUnit.MGDL,
    /** Set when the JugglucoNG calibration is active: the name of its algorithm. Then [fit] is not used. */
    val jugglucoNgAlgorithm: TextRef? = null,
    /** JugglucoNG only: sensor mg/dL to calibrated mg/dL, the curve the chart draws. */
    val curve: List<Pair<Double, Double>> = emptyList()
)
