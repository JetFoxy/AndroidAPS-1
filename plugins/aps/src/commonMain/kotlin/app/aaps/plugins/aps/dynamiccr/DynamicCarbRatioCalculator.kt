package app.aaps.plugins.aps.dynamiccr

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

@SingleIn(AppScope::class)
class DynamicCarbRatioCalculator @Inject constructor() {

    enum class Formula {
        LOGARITHMIC,
        SIGMOID
    }

    /**
     * Calculates dynamic CR using iAPS-derived logic.
     *
     * Produces a sensitivity ratio normalized to 1.0 when currentGlucose == targetGlucose.
     * CR = baseCR / ratio, ISF = profileISF / ratio.
     *
     * @param baseCR Baseline carb ratio from profile
     * @param currentGlucose Current glucose in mg/dL
     * @param targetGlucose Target glucose in mg/dL
     * @param adjustmentFactor User-defined adjustment factor (default 0.5)
     * @param formula Formula to use (Logarithmic or Sigmoid)
     * @param tdd Total Daily Dose (weighted average)
     * @param insulinFactor Time from peak to end of insulin action (120 - peakTime). Default 55 for rapid-acting.
     * @param tddFactor TDD factor for sigmoid (weighted_avg / total_avg)
     * @param autosensMin Minimum autosens ratio limit
     * @param autosensMax Maximum autosens ratio limit
     * @param sensitivity Profile insulin sensitivity (mg/dL/U)
     * @return Sensitivity ratio (1.0 at target glucose)
     */
    fun calculateDynamicCR(
        baseCR: Double,
        currentGlucose: Double,
        targetGlucose: Double,
        adjustmentFactor: Double,
        formula: Formula,
        tdd: Double,
        insulinFactor: Int = 55,
        tddFactor: Double = 1.0,
        autosensMin: Double = 0.7,
        autosensMax: Double = 1.2,
        sensitivity: Double = 50.0
    ): Double {
        val rawRatio = when (formula) {
            Formula.LOGARITHMIC -> calculateLogarithmicRatio(
                currentGlucose = currentGlucose,
                targetGlucose = targetGlucose,
                insulinFactor = insulinFactor,
                adjustmentFactor = adjustmentFactor,
                tdd = tdd,
                sensitivity = sensitivity
            )
            Formula.SIGMOID -> calculateSigmoidRatio(
                currentGlucose = currentGlucose,
                targetGlucose = targetGlucose,
                adjustmentFactor = adjustmentFactor,
                tddFactor = tddFactor,
                autosensMin = autosensMin,
                autosensMax = autosensMax
            )
        }

        val lowerRatio = min(autosensMin, autosensMax)
        val upperRatio = max(autosensMin, autosensMax)
        val ratio = rawRatio.coerceIn(lowerRatio, upperRatio)

        val dynamicCR = baseCR / ratio
        return dynamicCR.coerceIn(baseCR * 0.5, baseCR * 2.0)
    }

    private fun calculateLogarithmicRatio(
        currentGlucose: Double,
        targetGlucose: Double,
        insulinFactor: Int,
        adjustmentFactor: Double,
        tdd: Double,
        sensitivity: Double
    ): Double {
        if (currentGlucose <= 0.0 || targetGlucose <= 0.0 || insulinFactor <= 0 || tdd <= 0.0 || sensitivity <= 0.0) {
            return 1.0
        }

        val bgPower = currentGlucose / insulinFactor + 1
        val targetPower = targetGlucose / insulinFactor + 1
        val scale = sensitivity * adjustmentFactor * tdd / 1800.0
        return 1.0 + scale * (ln(bgPower) - ln(targetPower))
    }

    private fun calculateSigmoidRatio(
        currentGlucose: Double,
        targetGlucose: Double,
        adjustmentFactor: Double,
        tddFactor: Double,
        autosensMin: Double,
        autosensMax: Double
    ): Double {
        val autosensInterval = autosensMax - autosensMin
        val bgDev = (currentGlucose - targetGlucose) * 0.0555
        var maxMinusOne = autosensMax - 1.0
        if (autosensMax == 1.0) {
            maxMinusOne = autosensMax + 0.01 - 1.0
        }
        val fixOffset = ln(1.0 / maxMinusOne - autosensMin / maxMinusOne)
        val exponent = bgDev * adjustmentFactor * tddFactor + fixOffset
        return autosensInterval / (1.0 + exp(-exponent)) + autosensMin
    }

    fun calculateAutoCR(
        baseCR: Double,
        autoISFRatio: Double
    ): Double {
        if (autoISFRatio <= 0.0) return baseCR

        val autoCR = baseCR / autoISFRatio

        return autoCR.coerceIn(baseCR * 0.5, baseCR * 2.0)
    }
}
