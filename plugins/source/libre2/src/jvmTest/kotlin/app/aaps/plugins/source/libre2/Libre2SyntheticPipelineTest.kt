package app.aaps.plugins.source.libre2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end run of the ported numeric pipeline on synthetic NFC frames.
 *
 * Every frame holds invented values only (see `tools/make-synthetic-fram.py`); none is a capture.
 * The canonical lines are what the C++ reference has to reproduce, field for field.
 */
class Libre2SyntheticPipelineTest {

    private val vectors = listOf(
        "fram-synthetic-1.hex",
        "fram-synthetic-2.hex",
        "fram-synthetic-3.hex",
    )

    private fun fram(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream(name)!!
            .bufferedReader().readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun now(): Long = 1_800_000_000L

    private fun runPipeline(name: String): String {
        val fram = fram(name)
        assertEquals("$name: frame size", 344, fram.size)

        val payload = Libre2NfcPayloadCodec.decode(fram)
        assertTrue("$name: checksums", payload.checksumsValid)
        assertTrue("$name: pointers", payload.pointersValid)
        assertTrue("$name: readable", payload.readable)

        val initial = Libre2Activation.makeInitialStateEu(fram)
        assertTrue("$name: initial state", initial.accepted)
        assertTrue("$name: valid initial state", Libre2PersistentState.validState(initial.state))

        val start = Libre2Activation.estimateActivationStartEu(fram, now())
        val activated = Libre2Activation.activationCompleteEu(
            initial.state, Libre2Activation.activationDayFromStart(start), start,
        )
        assertTrue("$name: activation complete", activated.accepted)
        assertTrue("$name: valid activated state", Libre2PersistentState.validState(activated.state))

        val timestamp = (start + payload.readingAge * 60L).toInt()
        val processed = Libre2NfcProcessing.processActiveNfc(fram, activated.state, timestamp)
        assertTrue("$name: scan accepted", processed.accepted)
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

    private fun report(): String = vectors.joinToString("\n") { "$it ${runPipeline(it)}" }

    @Test
    fun `synthetic frames run through activation and one scan`() {
        val first = report()
        println("CANONICAL\n$first")
        // The differential script reads this file; Gradle does not have to forward test stdout.
        val file = java.io.File("build/libre2-canonical.txt")
        file.parentFile?.mkdirs()
        file.writeText(first + "\n")
        assertEquals("the pipeline must be deterministic", first, report())
        // The values the C++ reference produced for these frames (tools/diff-reference.py).
        // A change here is a numeric change and has to be explained, not pasted over.
        assertEquals(EXPECTED.trim(), first.trim())
    }

    private companion object {
        const val EXPECTED = """
fram-synthetic-1.hex glucose=446 secondary=446 quality=0 rate_hundredths=51 arrow=3 range=5 temperature=999 history_count=14 filtered=1138523945 reported=1138681887 computed=240 points=15:310:0,30:320:0,45:329:0,60:342:0,75:352:0,90:361:0,105:370:0,120:379:0,135:387:0,150:396:0,165:404:0,180:412:0,195:421:0,210:429:0,225:0:65535,240:0:65535,255:0:65535,270:0:65535,285:0:65535,300:0:65535,315:0:65535,330:0:65535,345:0:65535,360:0:65535,375:0:65535,390:0:65535,405:0:65535,420:0:65535,435:0:65535,450:0:65535,465:0:65535
fram-synthetic-2.hex glucose=501 secondary=1018 quality=0 rate_hundredths=0 arrow=0 range=5 temperature=999 history_count=31 filtered=1148876799 reported=1149139557 computed=900 points=420:0:65535,435:501:0,450:501:0,465:0:32768,480:0:32768,495:0:32768,510:0:32768,525:501:0,540:501:0,555:501:0,570:501:0,585:501:0,600:501:0,615:501:0,630:501:0,645:501:0,660:501:0,675:501:0,690:501:0,705:501:0,720:501:0,735:501:0,750:501:0,765:501:0,780:501:0,795:501:0,810:501:0,825:501:0,840:501:0,855:501:0,870:501:0
fram-synthetic-3.hex glucose=80 secondary=80 quality=0 rate_hundredths=58 arrow=3 range=3 temperature=999 history_count=31 filtered=1118011485 reported=1117798427 computed=5000 points=4530:110:0,4545:116:0,4560:122:0,4575:127:0,4590:132:0,4605:138:0,4620:143:0,4635:148:0,4650:153:0,4665:159:0,4680:164:0,4695:169:0,4710:174:0,4725:180:0,4740:185:0,4755:190:0,4770:197:0,4785:207:0,4800:174:0,4815:50:0,4830:53:0,4845:60:0,4860:61:0,4875:66:0,4890:70:0,4905:75:0,4920:80:0,4935:85:0,4950:90:0,4965:96:0,4980:100:0
        """
    }
}
