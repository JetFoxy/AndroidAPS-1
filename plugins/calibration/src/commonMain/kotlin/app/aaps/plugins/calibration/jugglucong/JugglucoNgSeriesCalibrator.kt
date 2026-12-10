/*
 * Ported from JugglucoNG (https://github.com/ctqvva/JugglucoNG), GPL-3.0.
 * Source: Common/src/main/java/tk/glucodata/data/calibration/SeriesCalibrator.kt
 * at commit cffd265c8dc642c4a9e23a93b6cbe07341fd8c35.
 *
 * Changes: the result cache and its test hooks are left out. AAPS builds a new
 * calibrator for every pass over the data, so a cache would never be hit.
 */
package app.aaps.plugins.calibration.jugglucong

/**
 * Calibrates a whole series against one set of calibration points and one tuning.
 *
 * The points that apply to a reading depend only on how many points come before it,
 * so they are worked out once for each stretch between two points.
 */
internal class JugglucoNgSeriesCalibrator(
    private val allPoints: List<CalPoint>,
    private val tuning: CalibrationTuning,
) {

    private val earliestPoint: CalPoint? = allPoints.filter { it.isEnabled }.minByOrNull { it.timestamp }
    private val sortedTimestamps: LongArray =
        LongArray(allPoints.size) { allPoints[it].timestamp }.also { it.sort() }
    private val resolvedByRank = HashMap<Int, List<CalPoint>>()

    /** The calibrated value, or [value] itself when no calibration applies to it. */
    fun calibrate(value: Float, timestamp: Long): Float {
        if (!value.isFinite() || value <= 0f) return value
        val points = resolvedByRank.getOrPut(rankOf(timestamp)) {
            CalibrationMath.resolvePointsForTimestamp(allPoints, timestamp, earliestPoint, tuning)
        }
        if (points.isEmpty()) return value
        val computation = CalibrationMath.computeAlgorithm(
            algorithm = tuning.algorithm,
            targetValue = value.toDouble(),
            targetTimestamp = timestamp,
            points = points,
            tuning = tuning
        )
        val calibrated = CalibrationMath.sanitizeCalibratedValue(computation.prediction, value)
        return if (tuning.applyToPast) {
            calibrated
        } else {
            CalibrationMath.applyPastPolicy(
                originalValue = value,
                calibratedValue = calibrated,
                targetTimestamp = timestamp,
                points = points
            )
        }
    }

    /** How many calibration points are at or before [timestamp]. */
    private fun rankOf(timestamp: Long): Int {
        var low = 0
        var high = sortedTimestamps.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sortedTimestamps[mid] <= timestamp) low = mid + 1 else high = mid
        }
        return low
    }
}
