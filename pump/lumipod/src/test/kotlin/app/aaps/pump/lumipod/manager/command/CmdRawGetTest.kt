package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.Mockito.verifyNoInteractions

/**
 * P.T2 of doc/LUMIPOD_TONE_GET_PROBE_PLAN_2026-11-25.md: a read-only raw GET used to probe for an
 * undocumented pump-side tone/vibration field. It must never be able to send a SET, never write
 * state back to the pump, and must time out fast enough for a 192-probe sweep.
 */
class CmdRawGetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    private fun cmd(port: String = "0303", subtype: Byte = 0x0e) =
        CmdRawGet(port, subtype, aapsLogger, preferences, equilManager, operationalState)

    @Test
    fun `buildPayload is GET command with the requested subtype`() {
        assertArrayEquals(byteArrayOf(0x02, 0x0e), cmd(subtype = 0x0e).buildPayload())
    }

    @Test
    fun `wirePort is the port supplied by the caller`() {
        assertEquals("1515", cmd(port = "1515").wirePort)
    }

    @Test
    fun `timeout is short enough for a sweep`() {
        assertTrue(cmd().timeOut <= 3000)
    }

    @Test
    fun `a reply is stored verbatim without re-querying`() {
        val cmd = cmd(subtype = 0x0e)
        val plaintext = ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, 0x0e) + byteArrayOf(3, 1, 0, 0)

        cmd.handleParsedResponse(plaintext)

        assertArrayEquals(plaintext, cmd.lastPlaintext)
        assertEquals(0, cmd.requeryCount)
    }

    @Test
    fun `parsing a reply never writes pump state`() {
        val cmd = cmd(subtype = 0x0e)

        cmd.parseOperationalResponse(ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, 0x0e, 3))

        verifyNoInteractions(equilManager)
    }
}
