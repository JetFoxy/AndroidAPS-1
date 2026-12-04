package app.aaps.pump.lumipod.manager

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LumipodToneProbeRunnerTest {

    private fun reply(subtype: Byte, payload: ByteArray): ByteArray =
        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, subtype) + payload

    @Test
    fun `controls run before the grid`() = runTest {
        val sent = mutableListOf<LumipodToneProbe.Probe>()
        val send: suspend (LumipodToneProbe.Probe) -> LumipodToneProbe.Result = {
            sent.add(it)
            LumipodToneProbe.Result(it, reply(it.subtype, byteArrayOf(42)), null)
        }

        LumipodToneProbeRunner.run(send, {}, {}, limit = 5)

        assertEquals(LumipodToneProbe.controls(), sent.take(2))
        assertEquals(5, sent.size)
    }

    @Test
    fun `pause happens between sends but not before the first`() = runTest {
        var pauses = 0

        LumipodToneProbeRunner.run(
            { LumipodToneProbe.Result(it, reply(it.subtype, byteArrayOf(0)), null) },
            {},
            { pauses++ },
            limit = 4
        )

        assertEquals(3, pauses)
    }

    @Test
    fun `a candidate is collected but the sweep continues`() = runTest {
        var calls = 0
        val send: suspend (LumipodToneProbe.Probe) -> LumipodToneProbe.Result = {
            calls++
            if (calls == 3) {
                LumipodToneProbe.Result(
                    LumipodToneProbe.Probe("1515", 0x04),
                    reply(0x04, byteArrayOf(2)),
                    null
                )
            } else {
                LumipodToneProbe.Result(it, reply(it.subtype, byteArrayOf(42)), null)
            }
        }

        val results = LumipodToneProbeRunner.run(send, {}, {}, limit = 10)

        assertEquals(10, calls)
        assertEquals(1, LumipodToneProbe.soundLikeCandidates(results).size)
    }

    @Test
    fun `two consecutive decode errors stop the sweep`() = runTest {
        var calls = 0
        val send: suspend (LumipodToneProbe.Probe) -> LumipodToneProbe.Result = {
            calls++
            LumipodToneProbe.Result(it, null, "BAD_DECRYPT")
        }

        LumipodToneProbeRunner.run(send, {}, {}, limit = 10)

        assertEquals(2, calls)
    }

    @Test
    fun `every result is logged`() = runTest {
        val lines = mutableListOf<String>()

        val results = LumipodToneProbeRunner.run(
            { LumipodToneProbe.Result(it, reply(it.subtype, byteArrayOf(1)), null) },
            { lines.add(it) },
            {},
            limit = 3
        )

        assertTrue(lines.isNotEmpty())
        assertEquals(results.size, lines.size)
    }
}
