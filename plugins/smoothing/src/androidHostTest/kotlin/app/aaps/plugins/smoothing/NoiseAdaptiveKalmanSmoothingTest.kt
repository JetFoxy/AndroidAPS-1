package app.aaps.plugins.smoothing

import app.aaps.core.data.iob.InMemoryGlucoseValue
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Behavioural tests for the noise-adaptive Kalman candidate. `smooth()` is pure JVM math, so a plain
 * JUnit5 test exercises it without an Android runtime.
 */
internal class NoiseAdaptiveKalmanSmoothingTest {

    private val base = 1_700_000_000_000L

    /** Newest-first series (data[0] = most recent) built from values in chronological order. */
    private fun series(values: List<Double>, stepMin: Long = 1): MutableList<InMemoryGlucoseValue> =
        values.reversed().mapIndexed { i, v ->
            InMemoryGlucoseValue(timestamp = base - i * stepMin * 60_000L, value = v)
        }.toMutableList()

    private fun rmsSecondDiff(values: List<Double>): Double {
        if (values.size < 3) return Double.NaN
        val d2 = (2 until values.size).map { values[it] - 2.0 * values[it - 1] + values[it - 2] }
        return sqrt(d2.sumOf { it * it } / d2.size)
    }

    @Test fun `an empty list stays empty`() {
        val data = mutableListOf<InMemoryGlucoseValue>()
        assertThat(NoiseAdaptiveKalmanSmoothingPlugin().smooth(data)).isEmpty()
    }

    @Test fun `a dense alternating trace is smoothed around its level`() {
        val raw = (0 until 120).map { i -> 120.0 + if (i % 2 == 0) 3.0 else -3.0 }
        val data = series(raw)
        val out = NoiseAdaptiveKalmanSmoothingPlugin().smooth(data).map { it.smoothed!! }

        assertThat(out.all { it.isFinite() && it > 0.0 }).isTrue()
        assertThat(rmsSecondDiff(out)).isLessThan(rmsSecondDiff(raw))
        // No systematic offset: the noise is symmetric.
        assertThat(out.average()).isWithin(0.5).of(120.0)
    }

    @Test fun `a dense ramp is followed without a lag`() {
        // +1 mg/dL/min for two hours; the newest reading is 219.
        val raw = (0 until 120).map { i -> 100.0 + i }
        val data = series(raw)
        val out = NoiseAdaptiveKalmanSmoothingPlugin().smooth(data)

        assertThat(out[0].smoothed!!).isWithin(1.0).of(219.0)
        // And the whole trace is still followed, not flattened.
        assertThat(out[119].smoothed!!).isWithin(2.0).of(100.0)
    }

    @Test fun `a coarse trace falls back to the fixed sigma and is still smoothed`() {
        val raw = (0 until 48).map { i -> 140.0 + if (i % 2 == 0) 4.0 else -4.0 }
        val data = series(raw, stepMin = 5)
        val out = NoiseAdaptiveKalmanSmoothingPlugin().smooth(data).map { it.smoothed!! }

        assertThat(out.all { it.isFinite() && it > 0.0 }).isTrue()
        assertThat(rmsSecondDiff(out)).isLessThan(rmsSecondDiff(raw))
    }

    @Test fun `a gap restarts the state instead of propagating it`() {
        val values = (0 until 30).map { 100.0 + it } + (0 until 30).map { 200.0 + it }
        val data = series(values)
        // Open a 40-minute gap between the clusters.
        for (i in 30 until data.size) data[i] = data[i].copy(timestamp = data[i].timestamp - 40 * 60_000L)
        val out = NoiseAdaptiveKalmanSmoothingPlugin().smooth(data)

        assertThat(out.all { it.smoothed!!.isFinite() }).isTrue()
        // The old cluster must not pull the new one down.
        assertThat(out[0].smoothed!!).isGreaterThan(220.0)
    }

    @Test fun `the second pass returns the same values and keeps no state`() {
        val raw = (0 until 60).map { i -> 130.0 + 10.0 * kotlin.math.sin(i / 5.0) }
        val plugin = NoiseAdaptiveKalmanSmoothingPlugin()
        val first = plugin.smooth(series(raw)).map { it.smoothed!! }
        val second = plugin.smooth(series(raw)).map { it.smoothed!! }

        first.indices.forEach { assertThat(second[it]).isWithin(1e-9).of(first[it]) }
    }

    @Test fun `a lead projects forward instead of adding a lag`() {
        val raw = (0 until 60).map { i -> 100.0 + 2.0 * i }
        val atNewest = NoiseAdaptiveKalmanSmoothingPlugin(leadMinutes = 0.0).smooth(series(raw))[0].smoothed!!
        val led = NoiseAdaptiveKalmanSmoothingPlugin(leadMinutes = 3.0).smooth(series(raw))[0].smoothed!!

        assertThat(led - atNewest).isWithin(0.5).of(6.0)
    }

    @Test fun `a known noise hint is used as the measurement sigma`() {
        val raw = (0 until 60).map { 120.0 + if (it % 2 == 0) 1.0 else -1.0 }
        val hinted = NoiseAdaptiveKalmanSmoothingPlugin(noiseHintMgdl = 6.0).smooth(series(raw)).map { it.smoothed!! }
        val estimated = NoiseAdaptiveKalmanSmoothingPlugin().smooth(series(raw)).map { it.smoothed!! }

        // A larger sigma means less trust in the readings, so the hinted run is the smoother one.
        assertThat(rmsSecondDiff(hinted)).isLessThan(rmsSecondDiff(estimated) + 1e-9)
        assertThat(abs(hinted.average() - 120.0)).isLessThan(1.0)
    }

    @Test fun `a one-reading spike is bounded instead of passing through`() {
        // Quiet plateau, then one +40 reading. R collapses to its floor here, which is exactly the
        // case where an ungated Kalman follows the artefact almost completely.
        val raw = (0 until 60).map { 120.0 } + listOf(160.0)
        val out = NoiseAdaptiveKalmanSmoothingPlugin().smooth(series(raw))

        assertThat(out[0].smoothed!!).isLessThan(130.0)
        assertThat(out[1].smoothed!!).isWithin(0.5).of(120.0)
    }

    @Test fun `a sustained step is confirmed within two readings`() {
        val raw = (0 until 60).map { 120.0 } + (0 until 4).map { 160.0 }
        val out = NoiseAdaptiveKalmanSmoothingPlugin().smooth(series(raw)).map { it.smoothed!! }

        assertThat(out[0]).isGreaterThan(150.0)
        assertThat(out[1]).isGreaterThan(145.0)
    }
}
