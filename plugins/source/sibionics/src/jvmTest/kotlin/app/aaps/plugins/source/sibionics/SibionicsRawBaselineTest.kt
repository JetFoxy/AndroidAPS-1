package app.aaps.plugins.source.sibionics

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsRawBaselineTest {
    @Test fun rawPassthroughIsValidated() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.27f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        assertEquals(7.4f, ctx.processStock(7.4f, 33f, 10, SibionicsAlgorithmMode.LIVE), 0.01f)
        assertTrue(ctx.processStock(Float.NaN, 33f, 10, SibionicsAlgorithmMode.LIVE).isNaN())
        assertTrue(ctx.processStock(0f, 33f, 10, SibionicsAlgorithmMode.LIVE).isNaN())
        // The shared algorithm ceiling is 50 mmol/L, the same one the BLE
        // manager and the rebuilder validate against.
        assertEquals(40f, ctx.processStock(40f, 33f, 10, SibionicsAlgorithmMode.LIVE), 0.01f)
        assertEquals(50f, ctx.processStock(50f, 33f, 10, SibionicsAlgorithmMode.LIVE), 0.01f)
        assertTrue(ctx.processStock(50.1f, 33f, 10, SibionicsAlgorithmMode.LIVE).isNaN())
    }

    private fun blob(version: Int, modelId: Int, customState: ByteArray): ByteArray =
        ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeInt(SNAPSHOT_MAGIC)
                output.writeInt(version)
                output.writeInt(modelId)
                output.writeInt(customState.size)
                output.write(customState)
            }
            bytes.toByteArray()
        }

    @Test fun oldSnapshotFailsRestoreAndColdStarts() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.27f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        // A genuine v5-shaped blob: correct magic, old version, then payload.
        val v5Blob = blob(version = 5, modelId = 0, customState = ByteArray(32))
        assertFalse(ctx.restore(v5Blob))
        assertTrue(ctx.restore(ctx.snapshot()))
    }

    @Test fun truncatedSnapshotFailsRestore() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.27f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        val headerOnly = ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeInt(SNAPSHOT_MAGIC)
                output.writeInt(SNAPSHOT_VERSION)
            }
            bytes.toByteArray()
        }
        assertFalse(ctx.restore(headerOnly))
    }

    @Test fun trailingGarbageFailsRestore() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.27f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        ctx.processStock(6.2f, 33f, 42, SibionicsAlgorithmMode.LIVE)
        assertFalse(ctx.restore(ctx.snapshot() + byteArrayOf(1)))
    }

    @Test fun unknownModelIdFailsRestore() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.27f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        // An id outside the enum must be rejected, not coerced to RAW.
        assertFalse(ctx.restore(blob(version = SNAPSHOT_VERSION, modelId = 99, customState = byteArrayOf(0))))
    }

    @Test fun knownForeignModelIdStillTransfersTheRawBaseline() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.27f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        // A valid model id that differs from the selected one is the rebuild
        // path: the custom state is dropped, the baseline transfer succeeds.
        assertTrue(ctx.restore(blob(version = SNAPSHOT_VERSION, modelId = 2, customState = byteArrayOf(0))))
    }

    @Test fun observationIsSynthesizedFromRaw() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.40f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        ctx.processStock(6.2f, 33f, 42, SibionicsAlgorithmMode.LIVE)
        val obs = ctx.latestSensorObservation()!!
        assertEquals(6.2f, obs.calibratedMmol, 0.01f)
        assertEquals(1.40f, obs.activeSensitivity, 0.001f)
        assertEquals(42, obs.sensorAgeMinutes)
    }

    /**
     * Pins the post-restore observation contract: the snapshot does not carry
     * the last raw sample, so the observation is absent until the next
     * [SibionicsAlgorithmContext.processStock].
     */
    @Test fun restoreDropsTheSynthesizedObservationUntilTheNextRawSample() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.40f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        ctx.processStock(6.2f, 33f, 42, SibionicsAlgorithmMode.LIVE)
        assertNotNull(ctx.latestSensorObservation())

        val restored = SibionicsAlgorithmContext("id")
        restored.configure("code", 1.40f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.RAW)
        assertTrue(restored.restore(ctx.snapshot()))
        assertNull(restored.latestSensorObservation())

        restored.processStock(5.8f, 33f, 43, SibionicsAlgorithmMode.LIVE)
        val obs = restored.latestSensorObservation()!!
        assertEquals(5.8f, obs.calibratedMmol, 0.01f)
        assertEquals(43, obs.sensorAgeMinutes)
    }

    /**
     * Without a prior raw sample Adaptive V2 has no observation to consume,
     * so the prepared measurement is emitted as the catastrophic fallback and
     * the estimator is not advanced.
     */
    @Test fun preparedMeasurementWithoutARawSampleFallsBackToTheMeasurement() {
        val ctx = SibionicsAlgorithmContext("id")
        ctx.configure("code", 1.40f, SibionicsConstants.Variant.CHINESE, SibionicsAlgorithmSelection.ADAPTIVE_V2)
        val emitted = ctx.processPreparedMeasurement(
            stockMmol = 7.3f,
            measurementMmol = 7.3f,
            rawMmol = 7.3f,
            temperatureC = 33f,
            index = 10,
        )
        assertEquals(7.3f, emitted, 0.01f)
        assertNull(ctx.latestProbabilisticEstimate())
    }

    private companion object {
        const val SNAPSHOT_MAGIC = 0x5349_4234
        const val SNAPSHOT_VERSION = 6
    }
}
