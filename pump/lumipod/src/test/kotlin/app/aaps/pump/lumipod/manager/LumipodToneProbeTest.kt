package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * P.T2 of doc/LUMIPOD_TONE_GET_PROBE_PLAN_2026-11-25.md: the read-only sweep grid and the
 * conditions that stop it before it can waste BLE time or run into a dosing command.
 */
class LumipodToneProbeTest {

    private fun reply(subtype: Byte, payload: ByteArray): ByteArray =
        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, subtype) + payload

    private fun result(port: String, subtype: Byte, payload: ByteArray? = null, error: String? = null) =
        LumipodToneProbe.Result(LumipodToneProbe.Probe(port, subtype), payload, error)

    @Test
    fun `grid is 192 unique read-only probes`() {
        val grid = LumipodToneProbe.grid()

        assertEquals(192, grid.size)
        assertEquals(192, grid.toSet().size)
        assertEquals(LumipodToneProbe.Probe("0000", 0x00), grid.first())
        assertEquals(LumipodToneProbe.Probe("1515", 0x1f), grid.last())
    }

    @Test
    fun `controls are the two known GET calls`() {
        assertEquals(
            listOf(LumipodToneProbe.Probe("0303", 0x07), LumipodToneProbe.Probe("0404", 0x05)),
            LumipodToneProbe.controls()
        )
    }

    @Test
    fun `a single failed decode does not stop the sweep`() {
        assertFalse(LumipodToneProbe.shouldStop(listOf(result("0000", 0x01, error = "BAD_DECRYPT"))))
    }

    @Test
    fun `two consecutive decode errors stop the sweep`() {
        val results = listOf(
            result("0000", 0x01, error = "BAD_DECRYPT"),
            result("0000", 0x02, error = "STALE_FRAME")
        )

        assertTrue(LumipodToneProbe.shouldStop(results))
    }

    @Test
    fun `32 consecutive unanswered probes stop the sweep`() {
        val results = (0 until 32).map { result("0000", it.toByte(), error = "no reply") }

        assertTrue(LumipodToneProbe.shouldStop(results))
    }

    @Test
    fun `31 unanswered probes do not stop the sweep`() {
        val results = (0 until 31).map { result("0000", it.toByte(), error = "no reply") }

        assertFalse(LumipodToneProbe.shouldStop(results))
    }

    @Test
    fun `a one-byte 0-to-3 reply on an unknown subtype is a candidate`() {
        val results = listOf(result("1515", 0x04, reply(0x04, byteArrayOf(2))))

        assertEquals(
            listOf(LumipodToneProbe.Probe("1515", 0x04)),
            LumipodToneProbe.soundLikeCandidates(results)
        )
    }

    @Test
    fun `a known control reply is not reported as a candidate`() {
        val results = listOf(result("0303", 0x07, reply(0x07, byteArrayOf(3))))

        assertTrue(LumipodToneProbe.soundLikeCandidates(results).isEmpty())
    }

    @Test
    fun `known mode and plunger GET replies are not candidates`() {
        val results = listOf(
            result("0404", 0x00, reply(0x00, byteArrayOf(1, 0, 0, 0))),
            result("0404", 0x07, reply(0x07, byteArrayOf(0, 0, 0, 0)))
        )

        assertTrue(LumipodToneProbe.soundLikeCandidates(results).isEmpty())
    }

    @Test
    fun `a four-byte value outside 0-to-3 is not a candidate`() {
        val results = listOf(result("1515", 0x04, reply(0x04, byteArrayOf(42, 0, 0, 0))))

        assertTrue(LumipodToneProbe.soundLikeCandidates(results).isEmpty())
    }

    @Test
    fun `a candidate alone does not stop the sweep`() {
        val results = listOf(result("1515", 0x04, reply(0x04, byteArrayOf(2))))

        assertFalse(LumipodToneProbe.shouldStop(results))
    }

    @Test
    fun `log line carries port subtype length and hex`() {
        val line = LumipodToneProbe.formatLogLine(result("0303", 0x0e, reply(0x0e, byteArrayOf(1))))

        assertEquals("P.T GET port=0303 sub=0e len=7 hex=00000000050E01", line)
    }
}
