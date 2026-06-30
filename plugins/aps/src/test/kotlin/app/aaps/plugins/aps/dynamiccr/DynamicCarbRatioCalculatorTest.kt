package app.aaps.plugins.aps.dynamiccr

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class DynamicCarbRatioCalculatorTest {

    private lateinit var calculator: DynamicCarbRatioCalculator

    @BeforeEach
    fun setUp() {
        calculator = DynamicCarbRatioCalculator()
    }

    @Test
    fun `calculateDynamicCR with logarithmic formula - glucose at target returns base CR`() {
        val baseCR = 10.0
        val currentGlucose = 100.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5
        val tdd = 50.0
        val sensitivity = 50.0

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        assertThat(result).isWithin(0.01).of(baseCR)
    }

    @Test
    fun `calculateDynamicCR with logarithmic formula - high glucose decreases CR`() {
        val baseCR = 10.0
        val currentGlucose = 200.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5
        val tdd = 50.0
        val sensitivity = 50.0

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        assertThat(result).isLessThan(baseCR)
        assertThat(result).isAtLeast(baseCR * 0.5)
    }

    @Test
    fun `calculateDynamicCR with logarithmic formula - low glucose increases CR`() {
        val baseCR = 10.0
        val currentGlucose = 70.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5
        val tdd = 50.0
        val sensitivity = 50.0

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        assertThat(result).isGreaterThan(baseCR)
        assertThat(result).isAtMost(baseCR * 2.0)
    }

    @Test
    fun `calculateDynamicCR with sigmoid formula - glucose at target returns ~base CR`() {
        val baseCR = 10.0
        val currentGlucose = 100.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.SIGMOID,
            tdd = 50.0,
            insulinFactor = 55,
            tddFactor = 1.0,
            autosensMin = 0.7,
            autosensMax = 1.2
        )

        assertThat(result).isWithin(0.01).of(baseCR)
    }

    @Test
    fun `calculateDynamicCR with sigmoid formula - high glucose decreases CR`() {
        val baseCR = 10.0
        val currentGlucose = 200.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.SIGMOID,
            tdd = 50.0,
            insulinFactor = 55,
            tddFactor = 1.0,
            autosensMin = 0.7,
            autosensMax = 1.2
        )

        assertThat(result).isLessThan(baseCR)
        assertThat(result).isAtLeast(baseCR * 0.5)
    }

    @Test
    fun `calculateDynamicCR with sigmoid formula - low glucose increases CR`() {
        val baseCR = 10.0
        val currentGlucose = 70.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.SIGMOID,
            tdd = 50.0,
            insulinFactor = 55,
            tddFactor = 1.0,
            autosensMin = 0.7,
            autosensMax = 1.2
        )

        assertThat(result).isGreaterThan(baseCR)
        assertThat(result).isAtMost(baseCR * 2.0)
    }

    @Test
    fun `calculateDynamicCR respects safety limits very high glucose capped at half base`() {
        val baseCR = 10.0
        val currentGlucose = 400.0
        val targetGlucose = 100.0
        val adjustmentFactor = 1.0
        val tdd = 50.0
        val sensitivity = 50.0

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        assertThat(result).isAtLeast(baseCR * 0.5)
    }

    @Test
    fun `calculateDynamicCR respects safety limits very low glucose capped at 2x`() {
        val baseCR = 10.0
        val currentGlucose = 40.0
        val targetGlucose = 100.0
        val adjustmentFactor = 1.0
        val tdd = 50.0
        val sensitivity = 50.0

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        assertThat(result).isAtMost(baseCR * 2.0)
    }

    @Test
    fun `calculateDynamicCR with higher adjustment factor produces more aggressive changes`() {
        val baseCR = 10.0
        val currentGlucose = 180.0
        val targetGlucose = 100.0
        val tdd = 50.0
        val sensitivity = 50.0
        val lowFactor = 0.3
        val highFactor = 0.8

        val resultLow = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = lowFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        val resultHigh = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = highFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        assertThat(resultHigh).isLessThan(resultLow)
    }

    @Test
    fun `calculateDynamicCR with different insulin factors affects result`() {
        val baseCR = 10.0
        val currentGlucose = 180.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5
        val tdd = 50.0
        val sensitivity = 50.0

        val resultDefault = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            autosensMax = 2.0,
            sensitivity = sensitivity
        )

        val resultCustom = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 45,
            autosensMax = 2.0,
            sensitivity = sensitivity
        )

        assertThat(resultCustom).isNotEqualTo(resultDefault)
    }

    @Test
    fun `calculateDynamicCR with higher TDD produces more aggressive logarithmic changes`() {
        val baseCR = 10.0
        val currentGlucose = 180.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5
        val sensitivity = 50.0

        val resultLowTdd = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = 30.0,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        val resultHighTdd = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = 70.0,
            insulinFactor = 55,
            sensitivity = sensitivity
        )

        assertThat(resultHighTdd).isLessThan(resultLowTdd)
    }

    @Test
    fun `calculateDynamicCR with higher sensitivity produces more aggressive logarithmic changes`() {
        val baseCR = 10.0
        val currentGlucose = 180.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5
        val tdd = 50.0

        val resultLowSensitivity = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            autosensMax = 2.0,
            sensitivity = 35.0
        )

        val resultHighSensitivity = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = currentGlucose,
            targetGlucose = targetGlucose,
            adjustmentFactor = adjustmentFactor,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = tdd,
            insulinFactor = 55,
            autosensMax = 2.0,
            sensitivity = 70.0
        )

        assertThat(resultHighSensitivity).isLessThan(resultLowSensitivity)
    }

    @Test
    fun `calculateDynamicCR with invalid logarithmic inputs returns base CR`() {
        val baseCR = 10.0

        val result = calculator.calculateDynamicCR(
            baseCR = baseCR,
            currentGlucose = 0.0,
            targetGlucose = 100.0,
            adjustmentFactor = 0.5,
            formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
            tdd = 0.0,
            insulinFactor = 55,
            sensitivity = 50.0
        )

        assertThat(result).isWithin(0.01).of(baseCR)
    }

    @Test
    fun `calculateAutoCR with ratio greater than 1 decreases CR`() {
        val baseCR = 10.0
        val autoISFRatio = 1.2

        val result = calculator.calculateAutoCR(baseCR, autoISFRatio)

        assertThat(result).isLessThan(baseCR)
        assertThat(result).isWithin(0.01).of(baseCR / autoISFRatio)
    }

    @Test
    fun `calculateAutoCR with ratio less than 1 increases CR`() {
        val baseCR = 10.0
        val autoISFRatio = 0.8

        val result = calculator.calculateAutoCR(baseCR, autoISFRatio)

        assertThat(result).isGreaterThan(baseCR)
        assertThat(result).isWithin(0.01).of(baseCR / autoISFRatio)
    }

    @Test
    fun `calculateAutoCR with ratio equal to 1 returns base CR`() {
        val baseCR = 10.0
        val autoISFRatio = 1.0

        val result = calculator.calculateAutoCR(baseCR, autoISFRatio)

        assertThat(result).isWithin(0.01).of(baseCR)
    }

    @Test
    fun `calculateAutoCR with zero ratio returns base CR`() {
        val baseCR = 10.0
        val autoISFRatio = 0.0

        val result = calculator.calculateAutoCR(baseCR, autoISFRatio)

        assertThat(result).isWithin(0.01).of(baseCR)
    }

    @Test
    fun `calculateAutoCR respects safety limits - very low ratio capped at 2x`() {
        val baseCR = 10.0
        val autoISFRatio = 0.3

        val result = calculator.calculateAutoCR(baseCR, autoISFRatio)

        assertThat(result).isAtMost(baseCR * 2.0)
    }

    @Test
    fun `calculateAutoCR respects safety limits very high ratio capped at half base`() {
        val baseCR = 10.0
        val autoISFRatio = 3.0

        val result = calculator.calculateAutoCR(baseCR, autoISFRatio)

        assertThat(result).isAtLeast(baseCR * 0.5)
    }

    @Test
    fun `calculateDynamicCR with different glucose ratios produces expected results`() {
        val baseCR = 10.0
        val targetGlucose = 100.0
        val adjustmentFactor = 0.5
        val tdd = 50.0
        val sensitivity = 50.0

        val glucoseLevels = listOf(60.0, 80.0, 100.0, 120.0, 150.0, 200.0)
        val results = mutableListOf<Double>()

        for (glucose in glucoseLevels) {
            val result = calculator.calculateDynamicCR(
                baseCR = baseCR,
                currentGlucose = glucose,
                targetGlucose = targetGlucose,
                adjustmentFactor = adjustmentFactor,
                formula = DynamicCarbRatioCalculator.Formula.LOGARITHMIC,
                tdd = tdd,
                insulinFactor = 55,
                sensitivity = sensitivity
            )
            results.add(result)
        }

        for (i in 1 until results.size) {
            assertThat(results[i]).isLessThan(results[i - 1])
        }
    }
}
