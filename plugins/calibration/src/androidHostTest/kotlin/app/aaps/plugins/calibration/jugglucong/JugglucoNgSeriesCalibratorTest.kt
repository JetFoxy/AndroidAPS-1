/*
 * Ported in part from JugglucoNG (https://github.com/ctqvva/JugglucoNG), GPL-3.0.
 * Source: Common/src/test/java/tk/glucodata/data/calibration/SeriesCalibratorTests.kt
 * at commit cffd265c8dc642c4a9e23a93b6cbe07341fd8c35.
 *
 * Changes: JUnit 5; applyToPast comes in the tuning; the tests of the result cache
 * are left out, because the port has no cache.
 */
package app.aaps.plugins.calibration.jugglucong

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JugglucoNgSeriesCalibratorTest {

    private val hour = 60L * 60L * 1000L
    private val start = 1_760_000_000_000L

    private fun points(): List<CalPoint> = listOf(
        CalPoint(x = 110.0, y = 118.0, timestamp = start + 6 * hour),
        CalPoint(x = 150.0, y = 141.0, timestamp = start + 30 * hour),
        CalPoint(x = 90.0, y = 97.0, timestamp = start + 54 * hour, isEnabled = false),
        CalPoint(x = 200.0, y = 188.0, timestamp = start + 80 * hour),
    )

    /** The computation for one value, without the series: the reference. */
    private fun reference(all: List<CalPoint>, value: Float, timestamp: Long, tuning: CalibrationTuning): Float {
        val earliest = all.filter { it.isEnabled }.minByOrNull { it.timestamp }
        val resolved = CalibrationMath.resolvePointsForTimestamp(all, timestamp, earliest, tuning)
        if (resolved.isEmpty()) return value
        val computation = CalibrationMath.computeAlgorithm(tuning.algorithm, value.toDouble(), timestamp, resolved, tuning)
        val calibrated = CalibrationMath.sanitizeCalibratedValue(computation.prediction, value)
        return if (tuning.applyToPast) calibrated else CalibrationMath.applyPastPolicy(value, calibrated, timestamp, resolved)
    }

    private val tunings = listOf(
        CalibrationTuning.DEFAULT,
        CalibrationTuning.DEFAULT.copy(algorithm = CalibrationMath.ALG_ADAPTIVE_ENSEMBLE),
        CalibrationTuning.DEFAULT.copy(algorithm = CalibrationMath.ALG_ADAPTIVE_ENSEMBLE, keepDisabledHistory = true),
        CalibrationTuning.DEFAULT.copy(algorithm = CalibrationMath.ALG_XDRIP_MEDIAN_SLOPE, lockPastHistory = false),
        CalibrationTuning.DEFAULT.copy(algorithm = CalibrationMath.ALG_ELASTIC_TIME_WEIGHTED_INTERPOLATION, applyToPast = true),
        CalibrationTuning.DEFAULT.copy(algorithm = CalibrationMath.ALG_TIME_WEIGHTED_ROBUST_REGRESSION, weightMode = CalibrationMath.WEIGHT_STABLE),
    )

    @Test
    fun matchesThePerValueComputationAcrossTheWholeTimeline() {
        for (base in tunings) for (applyToPast in listOf(false, true)) {
            val tuning = base.copy(applyToPast = applyToPast)
            val all = points()
            val series = JugglucoNgSeriesCalibrator(all, tuning)
            var index = 0
            var timestamp = start - 2 * hour
            while (timestamp < start + 100 * hour) {
                val value = 80f + (index * 13 % 140)
                val expected = reference(all, value, timestamp, tuning)
                val actual = series.calibrate(value, timestamp)
                assertEquals(expected, actual, 0f, "tuning=$tuning t=$timestamp")
                timestamp += 60_000L * 7
                index++
            }
        }
    }

    @Test
    fun leavesNonReadingsAlone() {
        val series = JugglucoNgSeriesCalibrator(points(), CalibrationTuning.DEFAULT)
        assertEquals(0f, series.calibrate(0f, start + 10 * hour), 0f)
        assertEquals(-3f, series.calibrate(-3f, start + 10 * hour), 0f)
        assertTrue(series.calibrate(Float.NaN, start + 10 * hour).isNaN())
    }

    @Test
    fun valuesBeforeTheFirstEntryAreNotChanged() {
        val series = JugglucoNgSeriesCalibrator(points(), CalibrationTuning.DEFAULT)
        assertEquals(120f, series.calibrate(120f, start + 5 * hour), 0f)
    }
}
