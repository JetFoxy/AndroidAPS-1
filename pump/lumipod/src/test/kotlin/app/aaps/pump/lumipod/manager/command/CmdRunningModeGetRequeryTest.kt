package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.LumipodSession
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.verify

/**
 * PLAN L.1: `CmdRunningModeGet` never updated the run mode because the pump answers the FIRST
 * `02 00` of a fresh connection with a static 20-byte descriptor and only returns the real 4-byte
 * mode on a second query -- and every AAPS read is a first query. The fix (in
 * [LumipodOperationalCmd.handleParsedResponse]) re-issues the same payload once when a 20-byte
 * reply arrives and completes on the next reply either way.
 *
 * These tests drive [LumipodOperationalCmd.handleParsedResponse] directly -- the seam split out
 * of `decodeEquilPacket()` specifically so the requery decision can be verified without
 * simulating BLE chunk reassembly -- against real AES-GCM encryption via an activated
 * [LumipodOperationalState], since the requery branch really does re-encrypt and re-send.
 */
class CmdRunningModeGetRequeryTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    @BeforeEach
    fun activateSession() {
        operationalState.clear()
        val session = LumipodSession()
        session.buildRound1Request(ByteArray(LumipodSession.IDENTITY_LENGTH) { 0x41 })
        session.consumeRound1Response(ByteArray(64) { it.toByte() })
        session.buildRound2Request()
        session.consumeRound2Response(ByteArray(0))
        session.buildRound3Request()
        session.consumeRound3Response(ByteArray(36) { (it + 1).toByte() })
        operationalState.activate(session)
    }

    @AfterEach
    fun tearDown() {
        operationalState.clear()
    }

    /** `[seq][marker x3]` header (contents irrelevant to parseOperationalResponse) + the static
     * 20-byte descriptor payload observed on hardware (PLAN L.1). */
    private fun descriptorPlaintext(): ByteArray =
        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, LumipodOperationalCodec.SUBTYPE_TIME) + ByteArray(20)

    /** Same header + the real 4-byte LE32 mode payload. */
    private fun modePlaintext(mode: Int): ByteArray =
        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, LumipodOperationalCodec.SUBTYPE_TIME) +
            byteArrayOf(mode.toByte(), 0, 0, 0)

    @Test
    fun `20-byte descriptor triggers exactly one re-query and leaves the command incomplete`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        val requery = cmd.handleParsedResponse(descriptorPlaintext())

        assertNotNull(requery, "a 20-byte descriptor must produce a re-query request")
        assertEquals(1, cmd.requeryCount)
        assertFalse(cmd.cmdSuccess, "the command must not complete on the descriptor alone")
    }

    @Test
    fun `a second 20-byte descriptor does not trigger a further re-query`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        cmd.handleParsedResponse(descriptorPlaintext())
        val second = cmd.handleParsedResponse(descriptorPlaintext())

        assertNull(second, "bound to one extra attempt -- a second descriptor must not requery again")
        assertEquals(1, cmd.requeryCount)
        assertTrue(cmd.cmdSuccess, "the command must give up and complete once the bound is hit")
    }

    @Test
    fun `4-byte mode reply does not trigger a re-query`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        val result = cmd.handleParsedResponse(modePlaintext(1))

        assertNull(result, "a 4-byte reply must not produce a re-query request")
        assertEquals(0, cmd.requeryCount)
        assertTrue(cmd.cmdSuccess)
        verify(equilManager).setRunMode(1)
    }

    @Test
    fun `20-byte descriptor followed by 4-byte mode completes with the mode from the second reply`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        cmd.handleParsedResponse(descriptorPlaintext())
        val result = cmd.handleParsedResponse(modePlaintext(1))

        assertNull(result)
        assertEquals(1, cmd.requeryCount)
        assertTrue(cmd.cmdSuccess)
        verify(equilManager).setRunMode(1)
    }
}
