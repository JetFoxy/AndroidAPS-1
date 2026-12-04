package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.LumipodSession
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.verify

/**
 * P.R3 of doc/LUMIPOD_REALTIME_WIRING_PLAN_2026-11-24.md: the official GET_MODE handler reads only
 * `data[0]` (doc/LUMIPOD_REALTIME_RUNMODE_FINDINGS_2026-11-24.md). Some firmware answers with that
 * single byte, while this parser required the 4-byte LE32 payload and re-queried forever. The
 * existing [CmdRunningModeGetRequeryTest] still covers the 20-byte descriptor / 4-byte path.
 */
class CmdRunningModeGetTest : TestBaseWithProfile() {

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

    private fun response(payload: ByteArray): ByteArray =
        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, LumipodOperationalCodec.SUBTYPE_TIME) + payload

    @Test
    fun `a one-byte mode reply sets run mode without re-querying`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        val result = cmd.handleParsedResponse(response(byteArrayOf(1)))

        org.junit.jupiter.api.Assertions.assertNull(result)
        assertEquals(0, cmd.requeryCount)
        verify(equilManager).setRunMode(1)
    }

    @Test
    fun `a 20-byte descriptor still triggers exactly one re-query`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        val result = cmd.handleParsedResponse(response(ByteArray(20)))

        org.junit.jupiter.api.Assertions.assertNotNull(result)
        assertEquals(1, cmd.requeryCount)
    }

    @Test
    fun `a four-byte mode reply is still parsed as LE32`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        val result = cmd.handleParsedResponse(response(byteArrayOf(2, 0, 0, 0)))

        org.junit.jupiter.api.Assertions.assertNull(result)
        assertEquals(0, cmd.requeryCount)
        verify(equilManager).setRunMode(2)
    }
}
