package app.aaps.plugins.smoothing

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.smoothing.Smoothing
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Noise-adaptive causal Kalman `[g, rate]`.
 *
 * The measurement noise is not a constant. R is estimated from the trace itself with the **third
 * difference** over the window — third differences cancel a locally quadratic signal, so what is
 * left is mostly noise — and made robust with the MAD. Q stays the time-scaled process model and is
 * inflated only when the innovation persists in one direction, which is the signature of a real
 * trend rather than of noise.
 *
 * Keeping R per sample (rather than a fixed floor tuned for 5-minute readings) is what lets a denser
 * source help instead of hurt: five readings per minute carry five times the information of one at
 * the same time window and the same lag. A sensor-specific preset is then unnecessary; the same code
 * smooths a quiet sensor lightly and a noisy one heavily, because the estimate says which it is.
 *
 * Candidate implementation, not wired into the plugin list yet. `noiseHintMgdl` is where a
 * vendor-provided noise level goes once the smoothing input carries one.
 *
 * @param leadMinutes 0 keeps the estimate at the newest reading; a positive value reports the
 *   projection that many minutes ahead, which is the knob for compensating the interstitial delay.
 *   It costs prediction variance, so it is off by default.
 * @param noiseHintMgdl a known measurement sigma (mg/dL); when unset the value is estimated.
 */
internal class NoiseAdaptiveKalmanSmoothingPlugin(
    private val leadMinutes: Double = 0.0,
    private val noiseHintMgdl: Double = Double.NaN
) : Smoothing {

    override fun smooth(data: MutableList<InMemoryGlucoseValue>): MutableList<InMemoryGlucoseValue> {
        for (i in data.indices) {
            val end = data[i].timestamp
            var start = i
            while (start + 1 <= data.lastIndex && data[start + 1].timestamp > end - WINDOW_MS) start++
            val sigma = if (noiseHintMgdl.isFinite() && noiseHintMgdl > 0.0) {
                noiseHintMgdl
            } else {
                estimateSigma(data, start, i)
            }
            val r = (sigma * sigma).coerceIn(MIN_R, MAX_R)

            var g = 0.0
            var rate = 0.0
            var p00 = 0.0
            var p01 = 0.0
            var p11 = 0.0
            var lastTime = Long.MIN_VALUE
            val recentSigns = ArrayDeque<Int>(3)

            for (k in start downTo i) {
                val z = data[k].calibratedOrValue
                if (!z.isFinite() || z <= 0.0) continue
                val t = data[k].timestamp
                if (lastTime == Long.MIN_VALUE || t - lastTime > GAP_MS) {
                    g = z
                    rate = 0.0
                    p00 = INITIAL_GLUCOSE_VARIANCE
                    p01 = 0.0
                    p11 = INITIAL_RATE_VARIANCE
                    lastTime = t
                    recentSigns.clear()
                    continue
                }
                if (t <= lastTime) continue
                val dt = (t - lastTime) / 60_000.0
                lastTime = t
                val decay = exp(-dt / RATE_DECAY_MINUTES)
                val gPred = g + rate * dt
                val ratePred = rate * decay

                val innovation = z - gPred
                val stdRaw = sqrt(p00 + r).coerceAtLeast(1e-6)
                val norm = innovation / stdRaw
                val sign = when {
                    norm > 0.0 -> 1
                    norm < 0.0 -> -1
                    else -> 0
                }
                if (recentSigns.size == 3) recentSigns.removeLast()
                recentSigns.addFirst(if (abs(norm) > 2.0) sign else 0)
                val persistent = sign != 0 && recentSigns.count { it == sign } >= 2
                val qScale = (dt / 5.0) * if (persistent) Q_INFLATION else 1.0

                // A one-reading artefact must not reach the state at full weight, but the gate cannot
                // be purely statistical: on a quiet trace R collapses to the floor and any real move
                // then looks like an outlier. Hence the absolute floor. A change that persists for
                // two of three readings is real and passes unclamped, so a genuine step loses one
                // reading of response rather than being flattened.
                val gate = max(INNOVATION_GATE_SIGMA * stdRaw, INNOVATION_GATE_FLOOR_MGDL)
                val bounded = if (persistent) innovation else innovation.coerceIn(-gate, gate)

                val a00 = p00 + 2.0 * dt * p01 + dt * dt * p11 + Q_GLUCOSE * qScale
                val a01 = decay * (p01 + dt * p11)
                val a11 = decay * decay * p11 + Q_RATE * qScale
                val s = (a00 + r).coerceAtLeast(1e-6)
                val k0 = a00 / s
                val k1 = a01 / s
                g = gPred + k0 * bounded
                rate = (ratePred + k1 * bounded).coerceIn(-MAX_RATE, MAX_RATE)
                p00 = max(a00 - k0 * k0 * s, 0.1)
                p01 = a01 - k0 * k1 * s
                p11 = max(a11 - k1 * k1 * s, 0.001)
            }
            val out = if (leadMinutes > 0.0) g + rate * leadMinutes else g
            data[i].smoothed = if (out.isFinite() && out > 0.0) out else data[i].calibratedOrValue
            data[i].trendArrow = TrendArrow.NONE
        }
        return data
    }

    override fun smoothWithoutLearning(data: MutableList<InMemoryGlucoseValue>): MutableList<InMemoryGlucoseValue> = smooth(data)

    /**
     * Robust sigma of the third difference over the window. For white noise Var(d3) = 20σ², and a
     * locally quadratic signal (a smooth rise or fall) cancels, so the estimate follows the sensor's
     * noise rather than the glucose excursion.
     *
     * The estimator only isolates noise when four consecutive points span a short time. Up to a 3-minute source they do; on a
     * 5-minute grid four points are 20 minutes and the curvature itself dominates, so coarse input
     * falls back to a fixed sensor sigma instead of being read as "very noisy".
     */
    private fun estimateSigma(data: List<InMemoryGlucoseValue>, start: Int, newest: Int): Double {
        if (start - newest < 5) return DEFAULT_SIGMA
        var dtSum = 0.0
        var dtN = 0
        for (k in newest until start) {
            val dt = (data[k].timestamp - data[k + 1].timestamp) / 60_000.0
            if (dt > 0.0) {
                dtSum += dt
                dtN++
            }
        }
        val medianDt = if (dtN > 0) dtSum / dtN else 5.0
        if (medianDt > DENSE_MAX_MINUTES) return COARSE_SIGMA
        val d3 = ArrayList<Double>(start - newest)
        for (k in (newest + 2)..(start - 1)) {
            val a = data[k + 1].calibratedOrValue // older
            val b = data[k].calibratedOrValue
            val c = data[k - 1].calibratedOrValue
            val d = data[k - 2].calibratedOrValue // newer
            if (!(a.isFinite() && b.isFinite() && c.isFinite() && d.isFinite())) continue
            d3.add(a - 3.0 * b + 3.0 * c - d)
        }
        if (d3.size < 5) return DEFAULT_SIGMA
        val med = medianOf(d3)
        val mad = medianOf(d3.map { abs(it - med) })
        return (1.4826 * mad / sqrt(20.0)).coerceIn(MIN_SIGMA, MAX_SIGMA)
    }

    private fun medianOf(values: List<Double>): Double {
        if (values.isEmpty()) return Double.NaN
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
    }

    private companion object {
        const val WINDOW_MS = 60L * 60_000L
        const val GAP_MS = 17L * 60_000L
        const val Q_GLUCOSE = 1.0
        const val Q_RATE = 0.35
        const val Q_INFLATION = 3.0
        const val RATE_DECAY_MINUTES = 30.0
        const val MAX_RATE = 4.0
        const val INITIAL_GLUCOSE_VARIANCE = 25.0
        const val INITIAL_RATE_VARIANCE = 4.0
        const val DEFAULT_SIGMA = 1.5
        const val COARSE_SIGMA = 4.0
        const val DENSE_MAX_MINUTES = 3.5
        const val MIN_SIGMA = 0.3
        const val MAX_SIGMA = 12.0
        const val MIN_R = 0.09
        const val MAX_R = 144.0
        /** Innovation is clamped at this many standard deviations ... */
        const val INNOVATION_GATE_SIGMA = 4.0
        /** ... but never below this, so a quiet trace with a collapsed R still passes real moves. */
        const val INNOVATION_GATE_FLOOR_MGDL = 10.0
    }
}
