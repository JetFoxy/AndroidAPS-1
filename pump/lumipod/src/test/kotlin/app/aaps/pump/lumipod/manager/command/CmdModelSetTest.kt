package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.data.RunMode
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

/**
 * PLAN M.4.1: `CmdRunningModeGet` (`02 00`) cannot be trusted -- the pump answers it with a static
 * 20-byte descriptor regardless of state, wire-verified byte-for-byte identical to the official
 * app's own request (M.4.0). `CmdModelSet` (`01 00`) gets a real ack (`06 00 01`), so the driver
 * derives `runMode` from that ack instead -- the same confidence level already applied to bolus
 * delivery, which is recorded on its ack without a read-back.
 */
class CmdModelSetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    /** `[seq][marker x3]` header (contents irrelevant) followed by `[CMD_DATA][SUBTYPE_TIME][status]`.
     * The mode itself comes from the constructor argument via [CmdModelSet.getMode], but the **status
     * byte does matter**: only `0x01` means the pump accepted the transition (PLAN M.4.1). */
    private fun ackPlaintext(status: Byte = 0x01): ByteArray =
        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, LumipodOperationalCodec.SUBTYPE_TIME) + byteArrayOf(status)

    @Test
    fun `run mode payload matches official fill completion command`() {
        val cmd = CmdModelSet(1, aapsLogger, preferences, equilManager, operationalState)

        assertArrayEquals(byteArrayOf(0x01, 0x00, 0x01, 0x00, 0x00, 0x00), cmd.buildPayload())
    }

    @Test
    fun `a rejected ack leaves the stored run mode untouched`() {
        // `06 00` has been observed answering with 0x95 instead of 0x01 (once across every capture we
        // hold, against 46 successes). A pump that accepts the frame but refuses the transition must
        // not leave AAPS believing delivery is running -- runMode gates all dosing.
        val cmd = CmdModelSet(1, aapsLogger, preferences, equilManager, operationalState)

        cmd.handleParsedResponse(ackPlaintext(status = 0x95.toByte()))

        verify(equilManager, never()).setRunMode(RunMode.RUN)
    }

    @Test
    fun `successful ack for mode 1 sets the stored run mode to RUN`() {
        val cmd = CmdModelSet(1, aapsLogger, preferences, equilManager, operationalState)

        val result = cmd.handleParsedResponse(ackPlaintext())

        assertNull(result, "a successful ack must not request a re-query")
        assertTrue(cmd.cmdSuccess)
        verify(equilManager).setRunMode(RunMode.RUN)
    }

    @Test
    fun `successful ack for mode 0 sets the stored run mode to SUSPEND`() {
        val cmd = CmdModelSet(0, aapsLogger, preferences, equilManager, operationalState)

        cmd.handleParsedResponse(ackPlaintext())

        verify(equilManager).setRunMode(RunMode.SUSPEND)
    }

    @Test
    fun `a failed send never touches the stored run mode`() {
        // No LumipodOperationalState.activate() -- LumipodOperationalState.encrypt() throws
        // "No active session", which getEquilResponse() catches and turns into fail() (cmdSuccess
        // = false) without ever reaching parseOperationalResponse. This is the same code path a
        // real ack failure takes: fail() is the only way out of a non-successful exchange, and it
        // never calls parseOperationalResponse -- the sole place setRunMode is invoked.
        operationalState.clear()
        val cmd = CmdModelSet(1, aapsLogger, preferences, equilManager, operationalState)

        cmd.getEquilResponse()

        assertFalse(cmd.cmdSuccess, "a command that could not even be sent must not report success")
        org.mockito.Mockito.verifyNoInteractions(equilManager)
    }
}
