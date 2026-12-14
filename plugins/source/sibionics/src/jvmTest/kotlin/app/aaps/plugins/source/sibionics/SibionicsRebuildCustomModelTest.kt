package app.aaps.plugins.source.sibionics

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards that a journal rebuild actually drives the selected custom model.
 *
 * The deleted `SibionicsAbsoluteScaleRegressionTest` guarded a real V2
 * rebuild. A rebuild that silently fell back to the raw baseline would still
 * look green in the startup-recovery tests, because RAW is a stateless
 * passthrough: it never disagrees with itself.
 */
class SibionicsRebuildCustomModelTest {

    /** 200 minutes: a slow ramp, a step at minute 120, then the ramp again. */
    private fun samples(): List<SibionicsSourceSample> = (1..200).map { index ->
        val level = 6f + 0.015f * index + if (index >= 120) 2.5f else 0f
        SibionicsSourceSample(
            index = index,
            timestampMs = index * 60_000L,
            rawMmol = level,
            temperatureC = 34f,
            impedance = 2_900f,
            variantId = 0,
        )
    }

    private fun rebuild(selection: SibionicsAlgorithmSelection): SibionicsReplayResult =
        SibionicsAlgorithmRebuilder.rebuild(
            sensorId = "rebuild-${selection.storageId}",
            sourceSamples = samples(),
            selection = selection,
            variant = SibionicsConstants.Variant.CHINESE,
            shortCode = "0316015A",
            sensitivity = 1.4f,
            unitIsMmol = true,
            calibrateDisplaySeries = { values, _ -> values },
        )

    @Test
    fun adaptiveV2RebuildProducesUsableIntervals() {
        val result = rebuild(SibionicsAlgorithmSelection.ADAPTIVE_V2)
        assertEquals(200, result.readings.size)

        val intervals = result.readings.mapNotNull { it.uncertainty }
        val divergent = result.readings.count { abs(it.glucoseMgdl - it.rawMgdl) > 1f }
        val worst = result.readings.maxOf { abs(it.glucoseMgdl - it.rawMgdl) }
        println("REBUILD v2 n=${result.readings.size} intervals=${intervals.size} divergent=$divergent worst=%.2f".format(worst))

        assertTrue("intervals=${intervals.size}", intervals.size >= 190)
        assertTrue("invalid interval", intervals.all { it.isUsable })
        // Not the raw passthrough: the rebuilt context must have run V2.
        assertTrue("divergent=$divergent/${result.readings.size}", divergent >= result.readings.size / 4)
        assertTrue("worst=$worst", worst > 2f)
        val latest = result.context.latestProbabilisticEstimate()
        assertNotNull(latest)
        assertTrue(latest!!.isUsable)
        assertNotNull(result.context.latestUncertaintyMmol())
    }

    @Test
    fun stateModelRebuildDrivesTheModelNotThePassthrough() {
        val result = rebuild(SibionicsAlgorithmSelection.STATE_MODEL)
        assertEquals(200, result.readings.size)

        val divergent = result.readings.count { abs(it.glucoseMgdl - it.rawMgdl) > 1f }
        val worst = result.readings.maxOf { abs(it.glucoseMgdl - it.rawMgdl) }
        println("REBUILD v1 n=${result.readings.size} divergent=$divergent worst=%.2f".format(worst))

        assertTrue("divergent=$divergent/${result.readings.size}", divergent >= result.readings.size / 4)
        assertTrue("worst=$worst", worst > 2f)
    }
}
