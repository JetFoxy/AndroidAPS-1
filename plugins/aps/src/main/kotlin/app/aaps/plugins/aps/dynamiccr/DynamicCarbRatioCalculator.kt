package app.aaps.plugins.aps.dynamiccr

import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp
import kotlin.math.ln

@Singleton
class DynamicCarbRatioCalculator @Inject constructor() {

    enum class Formula {
        LOGARITHMIC,
        SIGMOID
    }

    /**
     * Calculates dynamic CR using full iAPS logic including TDD and insulin peak time.
     *
     * @param baseCR Baseline carb ratio from profile
     * @param currentGlucose Current glucose in mg/dL
     * @param targetGlucose Target glucose in mg/dL
     * @param adjustmentFactor User-defined adjustment factor
     * @param formula Formula to use (Logarithmic or Sigmoid)
     * @param tdd Total Daily Dose (weighted average)
     * @param insulinPeakTime Insulin peak time in minutes
     * @param useCustomPeakTime Whether to use custom peak time or default
     * @param tddFactor TDD factor for sigmoid (weighted_avg / total_avg)
     * @param autosensMin Minimum autosens ratio limit
     * @param autosensMax Maximum autosens ratio limit
     * @param sensitivity Profile insulin sensitivity (mg/dL/U)
     * @return Calculated dynamic carb ratio
     */
    fun calculateDynamicCR(
        baseCR: Double,
        currentGlucose: Double,
        targetGlucose: Double,
        adjustmentFactor: Double,
        formula: Formula,
        tdd: Double,
        insulinPeakTime: Int,
        useCustomPeakTime: Boolean,
        tddFactor: Double = 1.0,
        autosensMin: Double = 0.7,
        autosensMax: Double = 1.2,
        sensitivity: Double = 50.0
    ): Double {
        val insulinPA = 65 // Default for Novorapid/Novolog
        val insulinFactor = if (useCustomPeakTime) 120 - insulinPeakTime else 120 - insulinPA

        val ratio = when (formula) {
            Formula.LOGARITHMIC -> calculateLogarithmicRatio(
                currentGlucose = currentGlucose,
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

        val dynamicCR = baseCR / ratio
        return dynamicCR.coerceIn(baseCR * 0.5, baseCR * 2.0)
    }

    private fun calculateLogarithmicRatio(
        currentGlucose: Double,
        insulinFactor: Int,
        adjustmentFactor: Double,
        tdd: Double,
        sensitivity: Double
    ): Double {
        val power = currentGlucose / insulinFactor + 1
        return sensitivity * adjustmentFactor * tdd * ln(power) / 1800.0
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
