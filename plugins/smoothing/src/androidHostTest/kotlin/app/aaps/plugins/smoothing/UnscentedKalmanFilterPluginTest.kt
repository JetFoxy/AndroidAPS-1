package app.aaps.plugins.smoothing

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import kotlin.math.abs
import kotlin.math.sin
import kotlin.time.measureTime

/**
 * Behavioural tests for the Unscented Kalman Filter smoother. `smooth()` is pure JVM math (no Android runtime),
 * so a plain JUnit5 test with mocked collaborators exercises the whole forward-UKF + backward-RTS pipeline,
 * segmentation, outlier rejection and the raw-copy fallbacks.
 *
 * Each plugin is freshly constructed so its learned state starts from defaults: `preferences.get(LastSaved…)`
 * returns the Mockito default 0, which makes `loadPersistedParameters()` take the "nothing persisted" path.
 */
internal class UnscentedKalmanFilterPluginTest {

    private val aapsLogger = mock<AAPSLogger>()
    private val rh = mock<ResourceHelper>()
    private val preferences = mock<Preferences>()
    private val persistenceLayer = mock<PersistenceLayer>()

    private fun plugin() = UnscentedKalmanFilterPlugin(aapsLogger, rh, preferences, persistenceLayer, mock())

    /** Newest-first series (data[0] = most recent) at [stepMin]-minute spacing, timestamps descending. */
    private fun series(vararg values: Double, stepMin: Long = 5): MutableList<InMemoryGlucoseValue> {
        val base = 1_700_000_000_000L
        return values.mapIndexed { i, v ->
            InMemoryGlucoseValue(timestamp = base - i * stepMin * 60_000L, value = v)
        }.toMutableList()
    }

    @Test fun `empty input returns the same empty list`() {
        val data = mutableListOf<InMemoryGlucoseValue>()
        val out = plugin().smooth(data)
        assertThat(out).isSameInstanceAs(data)
        assertThat(out).isEmpty()
    }

    @Test fun `a single value is copied to smoothed, floored at 39`() {
        assertThat(plugin().smooth(series(100.0))[0].smoothed).isEqualTo(100.0)
        assertThat(plugin().smooth(series(20.0))[0].smoothed).isEqualTo(39.0)
    }

    @Test fun `error-code (38) values collapse to the 39 floor with no valid segment`() {
        val out = plugin().smooth(series(38.0, 38.0, 38.0))
        assertThat(out.map { it.smoothed }).containsExactly(39.0, 39.0, 39.0)
    }

    @Test fun `a clean series smooths every point to a sane value`() {
        val out = plugin().smooth(series(101.0, 99.0, 100.0, 102.0, 98.0, 100.0, 101.0, 99.0, 100.0, 100.0))
        assertThat(out).hasSize(10)
        out.forEach {
            assertThat(it.smoothed).isNotNull()
            assertThat(it.smoothed!!).isAtLeast(39.0)
            assertThat(it.smoothed!!).isWithin(30.0).of(100.0)
        }
    }

    @Test fun `a rising series produces a rising smoothed trend`() {
        // newest-first: data[0] is the most recent (highest) value, data.last() the oldest (lowest)
        val out = plugin().smooth(series(150.0, 140.0, 130.0, 120.0, 110.0, 100.0, 90.0, 80.0))
        assertThat(out.first().smoothed!!).isGreaterThan(out.last().smoothed!!)
    }

    @Test fun `an isolated spike is dampened toward the surrounding level`() {
        // stable 100s with one 300 spike — outlier handling must pull the smoothed spike far below the raw 300
        val out = plugin().smooth(series(100.0, 100.0, 100.0, 300.0, 100.0, 100.0, 100.0, 100.0))
        val spike = out[3]
        assertThat(spike.value).isEqualTo(300.0)
        assertThat(spike.smoothed!!).isLessThan(200.0)
    }

    @Test fun `data spanning a major gap is split into segments and both clusters are smoothed`() {
        val base = 1_700_000_000_000L
        val clusterA = listOf(100.0, 101.0, 99.0).mapIndexed { i, v -> InMemoryGlucoseValue(timestamp = base - i * 5 * 60_000L, value = v) }
        val gapBase = base - (3 * 5 + 120) * 60_000L // 120-minute (major) gap after cluster A
        val clusterB = listOf(120.0, 119.0, 121.0).mapIndexed { i, v -> InMemoryGlucoseValue(timestamp = gapBase - i * 5 * 60_000L, value = v) }
        val out = plugin().smooth((clusterA + clusterB).toMutableList())
        assertThat(out.count { it.smoothed != null }).isAtLeast(4)
    }

    @Test fun `smoothing is deterministic across fresh instances`() {
        val a = plugin().smooth(series(120.0, 118.0, 122.0, 119.0, 121.0, 120.0, 118.0))
        val b = plugin().smooth(series(120.0, 118.0, 122.0, 119.0, 121.0, 120.0, 118.0))
        a.indices.forEach { assertThat(b[it].smoothed!!).isWithin(1e-9).of(a[it].smoothed!!) }
    }

    // ---------- Second pass for the status data ----------

    private val gridBase = 1_700_000_000_000L - (1_700_000_000_000L % (5 * 60_000L))

    /** Noisy BG for a 1 minute source; the same value for the same minute. */
    private fun bgAtMinute(minute: Long): Double = 140.0 + 40.0 * sin(minute / 30.0) + (minute * 7919 % 9) - 4.0

    /** 5 minute buckets that start at [headMinute] and go back 34 hours, on a 1 minute source (direct hits). */
    private fun grid(headMinute: Long): MutableList<InMemoryGlucoseValue> =
        (0 until 408).map { i ->
            val minute = headMinute - i * 5
            InMemoryGlucoseValue(timestamp = gridBase + minute * 60_000L, value = bgAtMinute(minute))
        }.toMutableList()

    private fun smoothed(list: List<InMemoryGlucoseValue>) = list.map { it.smoothed!! }

    @Test fun `a pass without learning does not change the next normal pass`() {
        val reference = plugin()
        reference.smooth(grid(0))
        val expected = smoothed(reference.smooth(grid(5)))

        val withStatus = plugin()
        withStatus.smooth(grid(0))
        withStatus.smoothWithoutLearning(grid(3))
        withStatus.smoothWithoutLearning(grid(4))
        val actual = smoothed(withStatus.smooth(grid(5)))

        actual.indices.forEach { assertThat(actual[it]).isWithin(1e-9).of(expected[it]) }
    }

    @Test fun `a pass without learning gives the same values as a fresh normal pass`() {
        val learned = plugin()
        learned.smooth(grid(0))
        val status = smoothed(learned.smoothWithoutLearning(grid(3)))

        // The same learned state, then the shifted grid through the normal path.
        val normal = plugin()
        normal.smooth(grid(0))
        val expected = smoothed(normal.smooth(grid(3)))

        status.indices.forEach { assertThat(status[it]).isWithin(1e-9).of(expected[it]) }
    }

    // Negative control: this is why the second pass must not learn. The normal pass on the shifted
    // grid moves lastProcessedTimestamp 3 minutes ahead of the fixed grid, so the next cycle looks like
    // time went backwards and the learning is thrown away.
    @Test fun `a learning pass on the shifted grid would disturb the next cycle`() {
        val reference = plugin()
        reference.smooth(grid(0))
        reference.smooth(grid(0))
        val expected = smoothed(reference.smooth(grid(5)))

        val learningTwice = plugin()
        learningTwice.smooth(grid(0))
        learningTwice.smooth(grid(3))
        learningTwice.smooth(grid(0))
        val actual = smoothed(learningTwice.smooth(grid(5)))

        assertThat(actual.indices.any { abs(actual[it] - expected[it]) > 1e-6 }).isTrue()
    }

    @Test fun `load - UKF cost of the status data pass`() {
        val ukf = plugin()
        repeat(20) { ukf.smooth(grid(it * 5L)) } // warm up the JIT
        val normal = mutableListOf<Long>()
        val status = mutableListOf<Long>()
        for (cycle in 20 until 220) {
            val head = cycle * 5L
            normal.add(measureTime { ukf.smooth(grid(head)) }.inWholeMicroseconds)
            status.add(measureTime { ukf.smoothWithoutLearning(grid(head + 3)) }.inWholeMicroseconds)
        }
        println("UKF on 408 buckets: normal pass ${"%.2f".format(normal.average() / 1000)} ms, status pass ${"%.2f".format(status.average() / 1000)} ms")

        assertThat(status.average()).isLessThan(normal.average() * 2.0)
    }

    // The plugin is one app-scoped instance (see PluginStore), so a status-data pass on one thread
    // and a normal pass on another really can overlap once two calculation generations race (issue
    // #5101). Without stateLock, smoothWithoutLearning()'s finally block writes learnedR/innovations/
    // etc. back to its OWN pre-call snapshot regardless of what a concurrent smooth() has done to
    // those same fields in the meantime - silently erasing real learning instead of merely racing
    // with it. It also mutates the same ArrayDeques (innovations.clear()/addAll()) that a concurrent
    // pass is reading and appending to, which is a ConcurrentModificationException waiting to happen.
    @Test fun `concurrent normal and status passes do not corrupt or roll back shared state`() {
        val ukf = plugin()
        ukf.smooth(grid(0)) // seed real learned state before the race starts

        // The lock makes the two threads fully serialize (that is the point), so this is ~2x
        // `iterations` sequential 408-bucket passes end to end. Kept modest so the join timeout below
        // has real margin instead of racing the machine's own speed.
        val iterations = 150
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val learner = Thread {
            try {
                repeat(iterations) { i -> ukf.smooth(grid(i.toLong())) }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }
        val statusReader = Thread {
            try {
                repeat(iterations) { i -> ukf.smoothWithoutLearning(grid(i.toLong() + 3)) }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }

        learner.start(); statusReader.start()
        learner.join(60_000); statusReader.join(60_000)

        assertThat(failure.get()).isNull()
        assertThat(learner.isAlive).isFalse()
        assertThat(statusReader.isAlive).isFalse()

        // The learner ran last isn't guaranteed by thread scheduling, but the lock guarantees the
        // final state is the up-to-date result of SOME real learning pass, not a torn/reverted one:
        // a plain smooth() right after must not throw and must produce a structurally sane result.
        val after = ukf.smooth(grid(iterations.toLong()))
        assertThat(after).hasSize(408)
        after.forEach { assertThat(it.smoothed).isNotNull() }
    }

    // A source whose observation arrives every minute used to be silently un-filtered: the segment
    // gate rejected spacing below 2 minutes, so every point fell through to the raw-copy fallback and
    // stacked a second, unfiltered stage on top of the source. The gate now follows the source's own
    // cadence, so any one-minute stream is filtered, with or without a family profile.
    @Test fun `one minute spacing is filtered whatever the source`() {
        fun oneMinute(source: SourceSensor) = (0 until 60).map { i ->
            val minute = 60L - i
            InMemoryGlucoseValue(timestamp = gridBase + minute * 60_000L, value = bgAtMinute(minute), sourceSensor = source)
        }.toMutableList()

        listOf(SourceSensor.UNKNOWN, SourceSensor.SIBIONIC_GS1).forEach { source ->
            val data = oneMinute(source)
            plugin().smooth(data)
            assertThat(data.any { abs(it.smoothed!! - it.value) > 1e-6 }).isTrue()
        }
    }

    @Test fun `cadence is the median of the newest intervals, ignoring gaps`() {
        assertThat(medianSpacingMinutes(series(*DoubleArray(10) { 100.0 }, stepMin = 1))).isWithin(1e-9).of(1.0)
        assertThat(medianSpacingMinutes(series(*DoubleArray(10) { 100.0 }, stepMin = 5))).isWithin(1e-9).of(5.0)
        // one 40-minute gap in a one-minute stream does not move the median
        val withGap = series(*DoubleArray(12) { 100.0 }, stepMin = 1).also { list ->
            for (i in 6 until list.size) list[i] = InMemoryGlucoseValue(timestamp = list[i].timestamp - 40 * 60_000L, value = 100.0)
        }
        assertThat(medianSpacingMinutes(withGap)).isWithin(1e-9).of(1.0)
        // too few intervals to judge
        assertThat(medianSpacingMinutes(series(100.0, 100.0, 100.0, 100.0, stepMin = 1))).isNull()
    }

    @Test fun `dense cadence lowers the R floor and the spacing gate, five minutes keeps the profile`() {
        val base = UkfProfile.DEFAULT
        assertThat(base.forCadence(5.0)).isEqualTo(base)
        assertThat(base.forCadence(null)).isEqualTo(base)
        val dense = base.forCadence(1.0)
        assertThat(dense.rMin).isEqualTo(DENSE_R_MIN)
        assertThat(dense.minSpacingMinutes).isLessThan(1.0)
        assertThat(dense.rateInitMinDt).isLessThan(1.0)
        assertThat(dense.qGlucose).isEqualTo(base.qGlucose)
        assertThat(dense.rMax).isEqualTo(base.rMax)
        assertThat(base.forCadence(3.0).rMin).isEqualTo(DENSE_R_MIN)
    }

    // The point of the lower floor: on a dense stream the filter follows a real step faster than with
    // the 5-minute floor, which over-averages when it gets five readings for every one it was tuned on.
    @Test fun `a step on a one minute stream is followed faster than with the five minute R floor`() {
        fun step() = (0 until 240).map { i ->
            val minute = 240L - i // newest first
            InMemoryGlucoseValue(timestamp = gridBase + minute * 60_000L, value = if (minute > 200) 140.0 else 100.0)
        }.toMutableList()
        val adaptive = step().also { plugin().smooth(it) }
        val floor16 = step().also {
            plugin().apply { profileOverride = UkfProfile(minSpacingMinutes = 0.5, rateInitMinDt = 0.5) }.smooth(it)
        }
        // three minutes after the step (index of minute 203 in the newest-first list)
        val i = 240 - 203
        assertThat(adaptive[i].smoothed!!).isGreaterThan(floor16[i].smoothed!!)
    }

    // On a dense stream the oldest interval is one minute, so the 3-7 minute seeding window never
    // matched and every segment started with a flat rate even when the trace was already moving.
    @Test fun `dense cadence seeds the initial rate from the oldest interval`() {
        fun ramp() = (0 until 20).map { i ->
            val minute = 20L - i
            InMemoryGlucoseValue(timestamp = gridBase + minute * 60_000L, value = 140.0 + minute)
        }.toMutableList() // newest-first, +1 mg/dL/min

        val seeded = plugin().smooth(ramp())
        val unseeded = plugin().apply {
            profileOverride = UkfProfile(minSpacingMinutes = 0.5, rateInitMinDt = 3.0)
        }.smooth(ramp())

        assertThat(abs(seeded[18].smoothed!! - unseeded[18].smoothed!!)).isGreaterThan(1e-9)    }
}
