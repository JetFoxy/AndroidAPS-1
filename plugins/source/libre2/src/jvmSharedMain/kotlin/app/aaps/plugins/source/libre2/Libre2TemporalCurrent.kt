// Derived from JugglucoNG libre2_imp/processing/temporal_current.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2TemporalComponents.MISSING_STATUS
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.ProjectionResult
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.TemporalSample
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.filterCalibratedHistory
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.projectThreeSamples
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.projectTrend
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.temporalFilterWeights

internal object Libre2TemporalCurrent {
    private val CURRENT_PROJECTION_FAR = floatArrayOf(
        -3.24f, -3.37f, -4.01f, -5.83f, -6.44f, -6.08f, -7.38f, -7.47f, -7.64f, -6.9f, -6.52f, -5.67f, -3.82f, -4.63f, -5.73f,
    )
    private val CURRENT_PROJECTION_NEAR = floatArrayOf(
        16.77f, 17.46f, 18.67f, 20.93f, 22.33f, 22.74f, 24.39f, 25.08f, 25.57f, 25.34f, 25.99f, 25.34f, 24.11f, 25.51f, 27.06f,
    )
    private val HISTORY_RATE_FAR = floatArrayOf(
        -0.324f, -0.337f, -0.401f, -0.583f, -0.644f, -0.608f, -0.738f, -0.747f, -0.764f, -0.69f, -0.652f, -0.567f, -0.382f, -0.463f, -0.573f,
    )
    private val HISTORY_RATE_NEAR = floatArrayOf(
        1.477f, 1.546f, 1.667f, 1.893f, 2.033f, 2.074f, 2.239f, 2.308f, 2.357f, 2.334f, 2.399f, 2.334f, 2.211f, 2.351f, 2.506f,
    )
    private val HISTORY_GLUCOSE_WEIGHT = intArrayOf(92, 91, 91, 90, 89, 88, 88, 87, 86, 85, 85, 84, 83, 82, 82)
    private val HISTORY_RATE_WEIGHT = intArrayOf(92, 91, 91, 90, 89, 88, 88, 87, 86, 86, 85, 83, 83, 82, 82)
    private val LAG1 = intArrayOf(15, 7, 12)
    private val LAG2 = intArrayOf(6, 2, 4)
    private val C1 = floatArrayOf(0.217f, 1.054f, 0.634f)
    private val C2 = floatArrayOf(1.02f, 0.169f, 0.585f)
    private val RATE_WEIGHT = floatArrayOf(91f, 90f, 91f)

    fun compressRate(rate: Float): Float {
        val magnitude = Float.fromBits(rate.toRawBits() and 0x7fffffff)
        if (magnitude <= 1.25f) return 0.8f * rate
        if (magnitude >= 2f) return rate
        val result = ((magnitude.toDouble() - 1.25) * 1.3333333730697632 + 1.0).toFloat()
        return if (rate < 0f) -result else result
    }

    fun trendArrow(rate: Float): Int =
        if (rate < -2f) 1 else if (rate < -1f) 2 else if (rate <= 1f) 3 else if (rate <= 2f) 4 else 5

    fun glucoseRangeCategory(glucose: Int, quality: Int, low: Int, high: Int, initial: Int = 3): Int {
        if (quality != 0) return 0
        if (glucose < low) return 1
        if (glucose > high) return 5
        return initial
    }

    fun projectedRangeCategory(glucose: Float, rate: Float, displayed: Int, quality: Int, low: Int, high: Int): Int {
        val future = Libre2TemporalComponents.lround((rate * 15f + glucose).toDouble()).toInt() and 0xffff
        val short = future.toShort().toInt()
        val initial = if (short < low) 2 else if (short > high) 4 else 3
        return glucoseRangeCategory(displayed, 0, low, high, if (quality != 0) 0 else initial)
    }

    class CurrentQuality {
        val rate = FloatArray(4)
        val rateStatus = IntArray(4)
        var rateDisagreement = 0
        var contextStatus = 0
    }

    fun currentQuality(
        trend: FloatArray,
        tflags: IntArray,
        history: Array<TemporalSample>,
        age: Int,
        ti: Int,
        hi: Int,
        requireHistoryQuality: Boolean = true,
    ): CurrentQuality {
        val q = CurrentQuality()
        for (m in 0 until 3) {
            if (ti < LAG1[m] || ti < LAG2[m]) {
                q.rateStatus[m] = MISSING_STATUS
            } else {
                q.rateStatus[m] = tflags[ti] or tflags[ti - LAG1[m]] or tflags[ti - LAG2[m]]
                if (q.rateStatus[m] == 0) {
                    q.rate[m] = (trend[ti] - trend[ti - LAG2[m]]) * (C2[m] / LAG2[m].toFloat()) +
                        (trend[ti] - trend[ti - LAG1[m]]) * (C1[m] / LAG1[m].toFloat())
                }
            }
            if (q.rateStatus[m] == 0 && (q.rate[m] < -5f || q.rate[m] > 5.5f)) q.rateStatus[m] = MISSING_STATUS
        }
        if (hi < 2) {
            q.rateStatus[3] = MISSING_STATUS
        } else {
            q.rateStatus[3] = history[hi].status or history[hi - 1].status or history[hi - 2].status
            if (q.rateStatus[3] != 0) q.rateStatus[3] = MISSING_STATUS
            if (q.rateStatus[3] == 0) {
                q.rate[3] = (history[hi].glucose - history[hi - 1].glucose) * (HISTORY_RATE_NEAR[age % 15] / 15f) +
                    (history[hi].glucose - history[hi - 2].glucose) * (HISTORY_RATE_FAR[age % 15] / 30f)
            }
            if (q.rateStatus[3] == 0 && (q.rate[3] < -5f || q.rate[3] > 5.5f)) q.rateStatus[3] = MISSING_STATUS
        }
        var any = false
        var lo = 0f
        var hiRate = 0f
        for (i in 0 until 4) {
            if (q.rateStatus[i] == 0) {
                if (!any) {
                    lo = q.rate[i]
                    hiRate = q.rate[i]
                    any = true
                } else {
                    if (q.rate[i] < lo) lo = q.rate[i]
                    if (q.rate[i] > hiRate) hiRate = q.rate[i]
                }
            }
        }
        val spread = hiRate - lo
        q.rateDisagreement = if (any && spread > 3f) MISSING_STATUS else 0
        q.contextStatus = (if (!any) MISSING_STATUS else 0) or (if (requireHistoryQuality) q.rateStatus[3] else 0)
        return q
    }

    class CurrentEstimates {
        var projectedGlucose = 0f
        var projectedRate = 0f
        var filteredGlucose = 0f
        var filteredRate = 0f
        var reportedRate = 0f
    }

    fun combineCurrentProjections(
        trend: FloatArray,
        tflags: IntArray,
        history: Array<TemporalSample>,
        age: Int,
        trendIndex: Int,
        historyIndex: Int,
        previousGlucose: Float,
        previousRate: Float,
        gap: Int,
        correction: Float,
        previousRateQuality: Int = 0,
    ): CurrentEstimates {
        val tv = FloatArray(48)
        val hv = FloatArray(48)
        val tq = IntArray(48) { MISSING_STATUS }
        val hq = IntArray(48) { MISSING_STATUS }
        for (i in 0 until 16) {
            tv[i + 15] = trend[i]
            tq[i + 15] = tflags[i]
        }
        for (i in 0 until 32) {
            hv[i + 2] = history[i].glucose
            hq[i + 2] = history[i].status
        }
        val ti = trendIndex + 15
        val hi = historyIndex + 2
        val phase = age % 15
        val quality = currentQuality(trend, tflags, history, age, trendIndex, historyIndex)
        val hp = ProjectionResult()
        projectThreeSamples(hp, hq, hv, hi, 30, 15, 15, CURRENT_PROJECTION_FAR[phase], CURRENT_PROJECTION_NEAR[phase])
        var sum = 0f
        var weight = 0f
        var rsum = 0f
        var rweight = 0f
        val hw = HISTORY_GLUCOSE_WEIGHT[phase].toFloat()
        if (hp.status == 0) {
            sum = hp.glucose * hw
            weight = hw
        }
        if (hq[hi] or hq[hi - 1] or hq[hi - 2] == 0) {
            val r = (hv[hi] - hv[hi - 1]) * (HISTORY_RATE_NEAR[phase] / 15f) + (hv[hi] - hv[hi - 2]) * (HISTORY_RATE_FAR[phase] / 30f)
            if (r >= -5f && r <= 5.5f) {
                val w = HISTORY_RATE_WEIGHT[phase].toFloat()
                rsum = r * w
                rweight = w
            }
        }
        for (m in 0 until 3) {
            val projected = projectTrend(tv, tq, ti, m)
            if (projected.status == 0 && quality.rateStatus[m] == 0) {
                sum += projected.glucose * 91f
                weight += 91f
            }
            if (tq[ti] or tq[ti - LAG1[m]] or tq[ti - LAG2[m]] == 0) {
                val r = (tv[ti] - tv[ti - LAG2[m]]) * (C2[m] / LAG2[m].toFloat()) + (tv[ti] - tv[ti - LAG1[m]]) * (C1[m] / LAG1[m].toFloat())
                if (r >= -5f && r <= 5.5f) {
                    rsum += r * RATE_WEIGHT[m]
                    rweight += RATE_WEIGHT[m]
                }
            }
        }
        if (tq[ti] == 0) {
            sum += tv[ti] * 10f
            weight += 10f
        }
        val r = CurrentEstimates()
        if (weight > 0f) r.projectedGlucose = sum / weight + correction
        if (rweight > 0f) r.projectedRate = rsum / rweight
        val w = temporalFilterWeights(gap)
        r.filteredGlucose = if (previousGlucose > 0f) w.previous * previousGlucose + w.current * r.projectedGlucose else r.projectedGlucose
        r.filteredRate = if (previousGlucose > 0f && previousRateQuality == 0) {
            w.previous * previousRate + w.current * r.projectedRate
        } else {
            r.projectedRate
        }
        r.reportedRate = compressRate(r.filteredRate)
        return r
    }

    /** Exposed for the callers that need the calibrated history once. */
    fun calibratedHistory(v: FloatArray, q: IntArray): Array<TemporalSample> = filterCalibratedHistory(v, q)
}
