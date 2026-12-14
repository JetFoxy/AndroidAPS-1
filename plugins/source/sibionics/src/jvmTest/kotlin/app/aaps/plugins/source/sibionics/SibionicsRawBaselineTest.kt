package app.aaps.plugins.source.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsRawBaselineTest {
    @Test fun rawPassthroughIsValidated() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.27f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.STOCK)
        assertEquals(7.4f, ctx.processStock(7.4f, 33f, 10, SibionicsAlgorithmMode.LIVE), 0.01f)
        assertTrue(ctx.processStock(Float.NaN, 33f, 10, SibionicsAlgorithmMode.LIVE).isNaN())
        assertTrue(ctx.processStock(0f, 33f, 10, SibionicsAlgorithmMode.LIVE).isNaN())
        assertTrue(ctx.processStock(40f, 33f, 10, SibionicsAlgorithmMode.LIVE).isNaN())
    }

    @Test fun oldSnapshotFailsRestoreAndColdStarts() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.27f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.STOCK)
        val v5Blob = byteArrayOf(0, 0, 0, 5) + ByteArray(32)
        assertFalse(ctx.restore(v5Blob))
        assertTrue(ctx.restore(ctx.snapshot()))
    }

    @Test fun observationIsSynthesizedFromRaw() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.40f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.STOCK)
        ctx.processStock(6.2f, 33f, 42, SibionicsAlgorithmMode.LIVE)
        val obs = ctx.latestSensorObservation()!!
        assertEquals(6.2f, obs.calibratedMmol, 0.01f)
        assertEquals(1.40f, obs.activeSensitivity, 0.001f)
        assertEquals(42, obs.sensorAgeMinutes)
    }
}
