// Derived from JugglucoNG libre2_imp/processing/temporal_components.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import kotlin.math.abs

internal object Libre2TemporalComponents {
    /** Sentinel the native code uses for "no value" in a float slot (2^32). */
    const val MISSING_FLOAT: Float = 4294967296f
    const val MISSING_STATUS = 0x8000

    class TemporalSample(var glucose: Float = 0f, var status: Int = 0)

    /** C++ std::lround: halfway cases go away from zero, unlike Math.round (half up). */
    fun lround(value: Double): Long =
        if (value >= 0.0) Math.floor(value + 0.5).toLong() else Math.ceil(value - 0.5).toLong()

    class TemporalFit {
        var slope = 0f
        var intercept = 0f
        var count = 0
        var status = 0
        var sumX = 0f
        var sumXx = 0f
        var inverseDeterminant = 0f
        var sumY = 0f
        var sumXy = 0f
        var weight = 0f
    }

    class FilterWeights(val current: Float, val previous: Float)

    class ProjectionResult(var status: Int = 0) {
        var glucose = 0f
    }

    fun fitHistoryWindow(v: FloatArray, q: IntArray, index: Int, mode: Int): TemporalFit {
        val r = TemporalFit()
        if (mode < 0 || mode > 2) return r
        val first = maxOf(0, index + mode - 2)
        var last = index + mode
        if (last > 36) --last
        var coordinate = if (mode == 0) -30 else if (mode == 1) -15 else 0
        var j = first
        while (j <= last) {
            if (q[j] != 0) {
                coordinate += 15
                j++
                continue
            }
            val x = coordinate.toFloat()
            r.sumX += x
            r.sumXx = (coordinate * coordinate).toFloat() + r.sumXx
            r.sumY = v[j] + r.sumY
            r.sumXy = x * v[j] + r.sumXy
            ++r.count
            r.status = r.status or q[j]
            coordinate += 15
            j++
        }
        r.inverseDeterminant = r.count.toFloat() * r.sumXx - r.sumX * r.sumX
        if (r.inverseDeterminant != 0f) r.inverseDeterminant = 1f / r.inverseDeterminant
        r.slope = (r.count.toFloat() * r.sumXy - r.sumX * r.sumY) * r.inverseDeterminant
        r.intercept = (r.sumY * r.sumXx - r.sumXy * r.sumX) * r.inverseDeterminant
        if (r.count < 2) {
            r.status = r.status or MISSING_STATUS
        } else {
            r.weight = if (mode == 1) (if (r.count == 2) 3f else 4f) else (if (r.count == 2) 0.5f else 1f)
        }
        if (r.slope > 5.5f || r.slope < -5f) r.weight = 0f
        return r
    }

    fun referenceGlucose(saved: FloatArray): Float {
        val weights = intArrayOf(11, 6, 1)
        var sum = 0f
        var denominator = 0
        for (i in 0 until 3) {
            if (saved[i] != MISSING_FLOAT) {
                sum += weights[i].toFloat() * saved[i]
                denominator += weights[i]
            }
        }
        if (denominator == 0) return 0f
        var value = sum / denominator.toFloat()
        if (value < 97f) value = 97f
        if (value > 125f) value = 125f
        return value
    }

    fun temporalFilterWeights(gap: Int): FilterWeights {
        val p = intArrayOf(120, 105, 91, 78, 66, 55, 45, 36, 28, 21, 15, 10, 6, 3, 1, 0)
        if (gap == 0) return FilterWeights(0f, 1f)
        if (gap >= 16) return FilterWeights(1f, 0f)
        val n = p[gap].toFloat()
        val d = n + 120f
        return FilterWeights(120f / d, n / d)
    }

    fun projectThreeSamples(r: ProjectionResult, q: IntArray, v: FloatArray, i: Int, lag1: Int, lag2: Int, spacing: Int, c1: Float, c2: Float) {
        val a = i - lag1 / spacing
        val b = i - lag2 / spacing
        r.status = q[i] or q[a] or q[b]
        if (r.status != 0) {
            r.glucose = 0f
            return
        }
        val current = v[i]
        var correction = 0f
        if (current >= 18f && current < 500f) {
            val delta = (current - v[b]) * (c2 / lag2.toFloat()) + (current - v[a]) * (c1 / lag1.toFloat())
            val limit = if (current < 55f) ((current - 18f) * 40f) / 37f else if (current < 160f) 40f else ((500f - current) * 40f) / 340f
            val magnitude = abs(delta)
            correction = if (magnitude < limit) magnitude else limit
            if (delta < 0f) correction = -correction
        }
        r.glucose = correction + current
    }

    fun projectTrend(v: FloatArray, q: IntArray, i: Int, mode: Int): ProjectionResult {
        val r = ProjectionResult()
        when (mode) {
            0 -> projectThreeSamples(r, q, v, i, 15, 6, 1, 14f, 6f)
            1 -> projectThreeSamples(r, q, v, i, 7, 2, 1, 12f, 4f)
            2 -> projectThreeSamples(r, q, v, i, 12, 4, 1, 13f, 7f)
        }
        return r
    }

    fun projectHistory(v: FloatArray, q: IntArray, i: Int, mode: Int): ProjectionResult {
        val r = ProjectionResult()
        when (mode) {
            0 -> projectThreeSamples(r, q, v, i, -15, 15, 15, 0.53f, 14.33f)
            1 -> projectThreeSamples(r, q, v, i, -15, -30, 15, 15.89f, -1.21f)
            2 -> projectThreeSamples(r, q, v, i, 15, 30, 15, 14.77f, -3.24f)
        }
        return r
    }

    fun filterCalibratedHistory(v: FloatArray, q: IntArray): Array<TemporalSample> {
        val padded = FloatArray(40)
        val quality = IntArray(40) { MISSING_STATUS }
        for (i in 0 until 32) {
            padded[i + 2] = v[i]
            quality[i + 2] = q[i] or (if (v[i] > 0f) 0 else MISSING_STATUS)
        }
        val result = Array(32) { TemporalSample() }
        for (i in 0 until 32) {
            val a = fitHistoryWindow(padded, quality, i + 2, 0)
            val b = fitHistoryWindow(padded, quality, i + 2, 1)
            val c = fitHistoryWindow(padded, quality, i + 2, 2)
            val bridgeWeight = if (a.status == 0 && c.status == 0 && (a.weight > 0f || c.weight > 0f)) 4f else 0f
            val bridge = (a.intercept + c.intercept) * 0.5f
            val denominator = (a.weight + b.weight) + c.weight + bridgeWeight
            val numerator = (a.intercept * a.weight + b.intercept * b.weight) + c.intercept * c.weight + bridge * bridgeWeight
            val slopes = floatArrayOf(a.slope, b.slope, c.slope, (a.slope + c.slope) * 0.5f)
            val weights = floatArrayOf(a.weight, b.weight, c.weight, bridgeWeight)
            var any = false
            var lo = 0f
            var hi = 0f
            for (j in 0 until 4) {
                if (weights[j] > 0f) {
                    if (!any) {
                        lo = slopes[j]
                        hi = slopes[j]
                        any = true
                    } else {
                        if (slopes[j] < lo) lo = slopes[j]
                        if (slopes[j] > hi) hi = slopes[j]
                    }
                }
            }
            val glucose = if (denominator > 0f) numerator / denominator else 0f
            val valid = glucose > 0f && !(any && hi - lo > 5f)
            result[i].status = if (valid) 0 else (q[i] or MISSING_STATUS)
            result[i].glucose = if (valid) glucose else 0f
        }
        return result
    }

    /** Early signal-change check in 0x23428c. */
    fun rejectHistoryChanges(v: FloatArray, q: IntArray, last: Int): Boolean {
        val ring = floatArrayOf(MISSING_FLOAT, MISSING_FLOAT, MISSING_FLOAT, MISSING_FLOAT)
        var first = -1
        var previous = -1
        var n = 0
        var i = 0
        while (i < 32 && i <= last) {
            if (q[i] == 0) {
                if (first < 0) first = i
                if (previous >= 0 && i - previous <= 4) {
                    val delta = v[i] - v[previous]
                    ring[n % 4] = abs(delta) / (15 * (i - previous)).toFloat()
                    ++n
                }
                previous = i
                if (i >= first + 7) {
                    var sum = 0f
                    var count = 0
                    for (r in ring) {
                        if (r != MISSING_FLOAT) {
                            sum += r
                            ++count
                        }
                    }
                    if (count != 0 && sum / count.toFloat() > 10f) return true
                }
            }
            i++
        }
        return false
    }

    fun roundUnclippedGlucose(v: Float): Int {
        val rounded = lround(v.toDouble())
        return if (rounded < 0) 0 else ((rounded.toFloat()).toLong().toInt() and 0xffff)
    }

    fun roundReportedGlucose(v: Float, maximum: Int, minimum: Int): Int {
        val n = roundUnclippedGlucose(v)
        if (n < minimum) return minimum - 1
        return if (n > maximum) maximum + 1 else n
    }
}
