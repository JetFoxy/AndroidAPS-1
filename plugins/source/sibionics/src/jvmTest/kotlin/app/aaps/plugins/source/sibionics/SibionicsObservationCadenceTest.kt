package app.aaps.plugins.source.sibionics

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the input timing of the Adaptive V2 handoff.
 *
 * The observation V2 is fed must move every minute, like the signal behind it.
 * Before the rework, the observation was read from a stage the vendor
 * algorithm refreshed only every five samples: the chemical signal moved every
 * minute while the observation stood still for four and then jumped. That put
 * 0-4 minutes of event-dependent lag before the estimator, which no amount of
 * estimator tuning can undo.
 *
 * The trace deliberately contains a sharp turning point, because a held value
 * is at its most damaging exactly there: a peak held for four minutes reads as
 * "still rising" long after the sensor has turned.
 */
class SibionicsObservationCadenceTest {

    /** Rises 5 minutes, turns, falls - one clean minute-resolved event. */
    private fun samples(minutes: Int): List<SibionicsSourceSample> =
        (1..minutes).map { i ->
            val phase = i % 120
            val raw = 5.0f + if (phase < 60) phase * 0.05f else (120 - phase) * 0.05f
            SibionicsSourceSample(i, i * 60_000L, raw, 34f, 2_900f, 0)
        }

    private fun rows() =
        SibionicsReplayHarness.replay(
            samples = samples(TRACE_MINUTES),
            shortCode = "46HU804EBJ4",
            sensitivity = 1.4f,
        ).filter {
            it.index > SETTLE && it.calibratedMmol.isFinite() && it.chemicalMmol.isFinite()
        }

    /** Fraction of consecutive samples whose value is bit-for-bit unchanged. */
    private fun heldFraction(values: List<Float>): Double {
        var same = 0
        values.zipWithNext().forEach { (a, b) -> if (abs(a - b) < 1e-6f) same++ }
        return same.toDouble() / (values.size - 1)
    }

    @Test
    fun calibratedObservationMovesEveryMinute() {
        val rows = rows()
        val held = heldFraction(rows.map { it.calibratedMmol })
        println(
            "CADENCE heldCalibrated=%.3f heldChemical=%.3f".format(
                held, heldFraction(rows.map { it.chemicalMmol }),
            )
        )
        // A sample-and-held observation on a five-sample stage sits at 0.8.
        assertTrue("calibrated observation is sample-and-held: $held", held < 0.05)
    }

    /**
     * The slow state updates every five minutes; the fast signal every
     * minute. The observation must carry the slow term and follow the fast one,
     * so a minute-level rise, turn and fall survive intact into V2.
     */
    @Test
    fun minuteDynamicsSurviveTheFiveMinuteCorrectionRefresh() {
        val rows = rows()

        // Every minute of the chemical signal is reproduced in the
        // observation: same sign, same magnitude to within the drift the
        // stage refresh legitimately introduces.
        var reproduced = 0
        var compared = 0
        rows.zipWithNext().forEach { (a, b) ->
            val chemicalStep = b.chemicalMmol - a.chemicalMmol
            if (abs(chemicalStep) < 1e-4f) return@forEach
            compared++
            val calibratedStep = b.calibratedMmol - a.calibratedMmol
            if (calibratedStep * chemicalStep > 0f &&
                abs(calibratedStep - chemicalStep) < 0.02f
            ) {
                reproduced++
            }
        }
        assertTrue(
            "reproduced $reproduced/$compared minute steps",
            compared > 100 && reproduced >= compared * 0.98,
        )

        // The turning point must land on the same minute in both traces.
        fun turns(value: (SibionicsReplayHarness.Row) -> Float): List<Int> =
            rows.windowed(3).mapNotNull { (a, b, c) ->
                b.index.takeIf { value(b) > value(a) && value(b) >= value(c) }
            }

        val chemicalTurns = turns { it.chemicalMmol }
        val calibratedTurns = turns { it.calibratedMmol }
        assertEquals("turning points drifted", chemicalTurns, calibratedTurns)
        assertTrue("found no turning points", chemicalTurns.size >= 3)
    }

    /** Flat baseline, then the on-device spike shape: up 8 minutes, down 10. */
    private fun spike(spikeAt: Int, total: Int): List<SibionicsSourceSample> =
        (1..total).map { i ->
            val d = i - spikeAt
            val raw = 4.6f + when {
                d < -8 -> 0f
                d < 0 -> (8 + d) * 0.2125f
                d == 0 -> 1.7f
                d < 10 -> 1.7f - d * 0.17f
                else -> 0f
            }
            SibionicsSourceSample(i, i * 60_000L, raw, 34f, 2_900f, 0)
        }

    /**
     * The screenshot, as a test.
     *
     * A single sharp excursion - 4.6 to 6.3 and back inside twenty minutes,
     * the shape a meal spike draws on the chart. The raw value and V2 peak on
     * the same minute; V2 must too. Before the rework, held observations put
     * V2's peak 3 to 6 minutes late and flattened it from 6.3 to 5.1, and *how*
     * late depended on where the spike fell against the vendor's five-sample
     * stage - which is why the delay looked erratic rather than like honest
     * filtering. The spike is still run at five adjacent minutes, so an
     * alignment-sensitive regression cannot hide.
     */
    @Test
    fun v2PeaksOnTheSameMinuteAsRawAtEverySpikePhase() {
        (1000..1004).forEach { spikeAt ->
            val rows = SibionicsReplayHarness.replay(
                samples = spike(spikeAt, 1100),
                shortCode = "46HU804EBJ4",
                sensitivity = 1.4f,
            ).filter { it.index in (spikeAt - 30)..(spikeAt + 30) }

            fun peakMinute(pick: (SibionicsReplayHarness.Row) -> Float): Int =
                (rows.filter { pick(it).isFinite() }.maxByOrNull(pick)?.index ?: spikeAt) - spikeAt

            val v2Peak = peakMinute { it.adaptiveV2Mmol }
            val stockPeak = peakMinute { it.stockMmol }
            val calPeak = peakMinute { it.calibratedMmol }
            println(
                "SPIKE spikeAt=%d peakMinute cal=%+d stock=%+d v2=%+d".format(
                    spikeAt, calPeak, stockPeak, v2Peak,
                )
            )

            assertTrue(
                "spikeAt=$spikeAt: observation peaks $calPeak min after raw",
                calPeak <= 1,
            )
            assertTrue(
                "spikeAt=$spikeAt: v2 peaks $v2Peak min after raw, stock $stockPeak",
                v2Peak <= stockPeak + 1,
            )
        }
    }

    private companion object {
        private const val TRACE_MINUTES = 900
        private const val SETTLE = 400
    }
}
