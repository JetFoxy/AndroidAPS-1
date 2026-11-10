package app.aaps.plugins.source

import kotlin.math.max

/** AutoISF fork: the fixed CGM correction is only value x slope + offset, nothing else. */
object BgSlopeOffset {
    const val SLOPE_MIN = 0.5
    const val SLOPE_MAX = 1.5
    const val OFFSET_MIN_MGDL = -50.0
    const val OFFSET_MAX_MGDL = 50.0

    /** A correction must never fake a value below what a real sensor can report. */
    const val LOWEST_RESULT_MGDL = 40.0

    fun isActive(slope: Double, offset: Double): Boolean = slope != 1.0 || offset != 0.0

    fun apply(valueMgdl: Double, slope: Double, offset: Double): Double {
        if (valueMgdl <= 0.0 || !isActive(slope, offset)) return valueMgdl
        val safeSlope = slope.coerceIn(SLOPE_MIN, SLOPE_MAX)
        val safeOffset = offset.coerceIn(OFFSET_MIN_MGDL, OFFSET_MAX_MGDL)
        return max(LOWEST_RESULT_MGDL, valueMgdl * safeSlope + safeOffset)
    }
}
