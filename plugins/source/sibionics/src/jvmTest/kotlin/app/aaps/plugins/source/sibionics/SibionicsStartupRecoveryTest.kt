package app.aaps.plugins.source.sibionics

import org.junit.Assert.*
import org.junit.Test

class SibionicsStartupRecoveryTest {
    private val variant = SibionicsConstants.Variant.EU

    private fun samples(): List<SibionicsSourceSample> {
        val rows = 100
        return (1..rows).map { index ->
            val raw = 3f + ((index * 7) % 130) * 0.09f
            SibionicsSourceSample(
                index,
                1_700_000_000_000L + index * 60_000L,
                raw.coerceIn(3f, 15f),
                33f,
                1000f,
                variant.ordinal,
            )
        }
    }

    @Test
    fun missingBeginningGapTruncatedTailAndWrongVariantCannotReplaceCheckpoint() {
        val sources = samples().take(70)
        assertNull(SibionicsStartupRecovery.sourcesForCheckpoint(emptyList(), 71, variant))
        assertNull(SibionicsStartupRecovery.sourcesForCheckpoint(sources.drop(1), 71, variant))
        assertNull(SibionicsStartupRecovery.sourcesForCheckpoint(sources.filter { it.index != 35 }, 71, variant))
        assertNull(SibionicsStartupRecovery.sourcesForCheckpoint(sources.dropLast(1), 71, variant))
        assertNull(SibionicsStartupRecovery.sourcesForCheckpoint(sources, 71, SibionicsConstants.Variant.CHINESE))
        assertNull(SibionicsStartupRecovery.sourcesForCheckpoint(sources, 1, variant))
    }

    @Test
    fun journalAheadOfCheckpointDoesNotSkipUncommittedInputs() {
        val prefix = SibionicsStartupRecovery.sourcesForCheckpoint(samples(), 71, variant)!!
        assertEquals((1..70).toList(), prefix.map { it.index })
    }

    @Test
    fun localRecoveryAndNewCheckpointPreserveContinuation() {
        val sources = samples()
        for (family in listOf(variant, SibionicsConstants.Variant.CHINESE)) {
            val matching = sources.map { it.copy(variantId = family.ordinal) }
            val prefix = SibionicsStartupRecovery.sourcesForCheckpoint(matching, 71, family)!!
            val uninterrupted = SibionicsAlgorithmContext("same-sensor").also {
                it.configure("0316015A", 1.44f, family, SibionicsAlgorithmSelection.RAW)
            }
            prefix.forEach { uninterrupted.process(it.rawMmol, it.temperatureC, it.index, SibionicsAlgorithmMode.REPLAY) }
            val recovered = SibionicsAlgorithmRebuilder.rebuild(
                "same-sensor", prefix, SibionicsAlgorithmSelection.RAW, family,
                "0316015A", 1.44f, true,
            ) { values, _ -> values }.context
            val restarted = SibionicsAlgorithmContext("same-sensor").also {
                it.configure("0316015A", 1.44f, family, SibionicsAlgorithmSelection.RAW)
            }
            assertTrue(restarted.restore(recovered.snapshot()))
            matching.drop(70).forEach {
                val expected = uninterrupted.process(it.rawMmol, it.temperatureC, it.index, SibionicsAlgorithmMode.REPLAY)
                assertEquals("$family local recovery at ${it.index}", expected,
                    recovered.process(it.rawMmol, it.temperatureC, it.index, SibionicsAlgorithmMode.REPLAY), 0f)
                assertEquals("$family next restart at ${it.index}", expected,
                    restarted.process(it.rawMmol, it.temperatureC, it.index, SibionicsAlgorithmMode.REPLAY), 0f)
            }
        }
    }

    /**
     * The RAW snapshot above is a one-byte dummy, so it proves nothing about
     * custom-model state. A stateful model must continue exactly across a
     * rebuild and a restart, or a checkpoint silently resets the estimator.
     */
    @Test
    fun customModelRebuildAndRestartContinueUninterrupted() {
        val sources = samples()
        val prefix = SibionicsStartupRecovery.sourcesForCheckpoint(sources, 71, variant)!!
        listOf(SibionicsAlgorithmSelection.STATE_MODEL, SibionicsAlgorithmSelection.ADAPTIVE_V2).forEach { selection ->
            fun context() = SibionicsAlgorithmContext("same-sensor").also {
                it.configure("0316015A", 1.44f, variant, selection)
            }
            fun SibionicsAlgorithmContext.step(sample: SibionicsSourceSample) = process(
                sample.rawMmol, sample.temperatureC, sample.index,
                SibionicsAlgorithmMode.REPLAY, sample.impedance, sample.timestampMs,
            )

            val uninterrupted = context()
            prefix.forEach { uninterrupted.step(it) }
            val recovered = SibionicsAlgorithmRebuilder.rebuild(
                "same-sensor", prefix, selection, variant, "0316015A", 1.44f, true,
            ) { values, _ -> values }.context
            val restarted = context()
            assertTrue(restarted.restore(recovered.snapshot()))

            sources.drop(70).take(10).forEach {
                val expected = uninterrupted.step(it)
                assertEquals("$selection rebuilt at ${it.index}", expected, recovered.step(it), 0f)
                assertEquals("$selection restarted at ${it.index}", expected, restarted.step(it), 0f)
            }
        }
    }
}
