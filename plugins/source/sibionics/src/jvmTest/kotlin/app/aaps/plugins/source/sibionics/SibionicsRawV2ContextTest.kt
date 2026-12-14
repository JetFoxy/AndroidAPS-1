package app.aaps.plugins.source.sibionics

import kotlin.math.abs
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Production-path check for Adaptive V2.
 *
 * The trace tests drive the estimator directly. This one goes through
 * [SibionicsAlgorithmContext.process] with raw values, which is what the driver
 * actually runs: validated raw observation, synthesized metadata, Adaptive V2
 * selected.
 */
class SibionicsRawV2ContextTest {

    private fun context() = SibionicsAlgorithmContext("raw-v2").apply {
        configure(
            "code", 1.27f, SibionicsConstants.Variant.CHINESE,
            SibionicsAlgorithmSelection.ADAPTIVE_V2,
        )
    }

    @Test
    fun adaptiveV2OnRawSurvivesACompressionLikeSpikeWithoutTeleporting() {
        val ctx = context()
        val steady = 6.0f
        val outputs = ArrayList<Float>()
        var index = 1

        fun feed(raw: Float) {
            val out = ctx.process(
                rawMmol = raw,
                temperatureC = 34f,
                index = index,
                mode = SibionicsAlgorithmMode.LIVE,
                impedance = 2_500f,
                eventTimeMs = index * 60_000L,
            )
            index++
            outputs += out
        }

        repeat(60) { feed(steady) }
        val preSpike = outputs.last()

        val spikeOutputs = ArrayList<Float>()
        repeat(3) {
            feed(2.5f)
            spikeOutputs += outputs.last()
        }
        repeat(20) { feed(steady) }

        outputs.forEachIndexed { i, value ->
            assertTrue("sample $i is not finite: $value", value.isFinite())
            assertTrue("sample $i is out of range: $value", value in 0.6f..35f)
        }

        val estimate = ctx.latestProbabilisticEstimate()
        assertNotNull("no estimate at the end", estimate)
        val usable = estimate!!
        assertTrue("interval is not usable: $usable", usable.isUsable)
        assertTrue(
            "interval collapsed: ${usable.lower90Mmol}..${usable.upper90Mmol}",
            usable.upper90Mmol > usable.lower90Mmol,
        )

        spikeOutputs.forEach { value ->
            assertTrue(
                "V2 teleported during the spike: v2=$value raw=2.5 preSpike=$preSpike",
                abs(value - preSpike) < abs(2.5f - preSpike),
            )
        }
    }
}
