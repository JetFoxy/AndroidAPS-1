package app.aaps.plugins.source.libre2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end run of the ported numeric pipeline on a synthetic NFC frame.
 *
 * The frame holds invented values only (see `tools/make-synthetic-fram.py`); it is not a capture.
 * The canonical line is what the C++ reference has to reproduce.
 */
class Libre2SyntheticPipelineTest {

    private fun fram(): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("fram-synthetic-1.hex")!!
            .bufferedReader().readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun currentGap(): Long = 1_800_000_000L

    private fun runPipeline(): String {
        val fram = fram()
        assertEquals(344, fram.size)

        val payload = Libre2NfcPayloadCodec.decode(fram)
        assertTrue("checksums", payload.checksumsValid)
        assertTrue("pointers", payload.pointersValid)
        assertTrue("readable", payload.readable)
        assertEquals(240, payload.readingAge)

        val initial = Libre2Activation.makeInitialStateEu(fram)
        assertTrue("initial state", initial.accepted)
        assertTrue("valid initial state", Libre2PersistentState.validState(initial.state))

        val start = Libre2Activation.estimateActivationStartEu(fram, currentGap())
        val day = Libre2Activation.activationDayFromStart(start)
        val activated = Libre2Activation.activationCompleteEu(initial.state, day, start)
        assertTrue("activation complete", activated.accepted)
        assertTrue("valid activated state", Libre2PersistentState.validState(activated.state))

        val timestamp = (start + 240L * 60L).toInt()
        val processed = Libre2NfcProcessing.processActiveNfc(fram, activated.state, timestamp)
        assertTrue("scan accepted", processed.accepted)
        val numeric = processed.numeric!!

        return buildString {
            append("glucose=").append(numeric.glucose)
            append(" secondary=").append(numeric.secondaryGlucose)
            append(" quality=").append(numeric.quality)
            append(" rate_hundredths=").append(numeric.rateHundredths)
            append(" arrow=").append(numeric.arrow)
            append(" range=").append(numeric.rangeCategory)
            append(" temperature=").append(numeric.temperatureTenths)
            append(" history_count=").append(numeric.historyCount)
            append(" filtered=").append(numeric.current.filteredGlucose.toRawBits())
            append(" reported=").append(numeric.reportedGlucose.toRawBits())
            append(" computed=").append(payload.framAge)
            append(" points=").append(
                numeric.state.history.joinToString(",") { "${it.minute}:${it.glucose}:${it.quality}" },
            )
        }
    }

    @Test
    fun `synthetic frame runs through activation and one scan`() {
        val first = runPipeline()
        println("CANONICAL $first")
        // The differential script reads this file; Gradle does not have to forward test stdout.
        val report = java.io.File("build/libre2-canonical.txt")
        report.parentFile?.mkdirs()
        report.writeText(first + "\n")
        assertEquals("the pipeline must be deterministic", first, runPipeline())
    }
}
