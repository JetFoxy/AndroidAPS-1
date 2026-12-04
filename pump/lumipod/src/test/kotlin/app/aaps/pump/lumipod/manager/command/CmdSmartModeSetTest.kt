package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

/**
 * P.SM of doc/LUMIPOD_SMARTMODE_OFF_PLAN_2026-11-25.md: SET_SMART (`0x2300`) writes a 4-byte LE
 * int on PORT_SMART. The subtype is the same byte as PRIMING on other ports, so the wire port is
 * the only thing that keeps a smart-mode disable from being read as a fill command.
 */
class CmdSmartModeSetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    private fun cmd(enable: Boolean, logger: AAPSLogger = aapsLogger) =
        CmdSmartModeSet(enable, logger, preferences, equilManager, operationalState)

    private fun ack(subtype: Byte = LumipodOperationalCodec.SUBTYPE_SMART_SET): ByteArray =
        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_ACK, subtype, 0x01)

    @Test
    fun `wirePort is PORT_SMART, never PORT_CONFIG where subtype 00 would mean another setting`() {
        assertEquals(LumipodOperationalCodec.PORT_SMART, cmd(false).wirePort)
        assert(cmd(false).wirePort != LumipodOperationalCodec.PORT_CONFIG)
    }

    @Test
    fun `buildPayload encodes disable as CMD_SET, smart subtype and a zero LE int`() {
        assertArrayEquals(byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00, 0x00), cmd(false).buildPayload())
    }

    @Test
    fun `buildPayload encodes enable as CMD_SET, smart subtype and a one LE int`() {
        assertArrayEquals(byteArrayOf(0x01, 0x00, 0x01, 0x00, 0x00, 0x00), cmd(true).buildPayload())
    }

    @Test
    fun `a valid ack completes the command without a re-query`() {
        val cmd = cmd(false)

        val result = cmd.handleParsedResponse(ack())

        org.junit.jupiter.api.Assertions.assertNull(result)
        assertTrue(cmd.cmdSuccess)
    }

    @Test
    fun `a refused ack is not reported as an accepted disable`() {
        // SET_MODE's ack has been seen answering 0x95 instead of 0x01 (CmdModelSet). Logging
        // success from customCommand alone would claim the smart-mode disable landed when it did not.
        val cmd = cmd(false)

        cmd.handleParsedResponse(ack().also { it[6] = 0x95.toByte() })

        assertFalse(cmd.ackOk)
    }

    @Test
    fun `an accepted ack marks the disable as acknowledged`() {
        val cmd = cmd(false)

        cmd.handleParsedResponse(ack())

        assertTrue(cmd.ackOk)
    }

    @Test
    fun `a reply with the wrong subtype is reported instead of being treated as an ack`() {
        // Mirrors CmdInsulinChange: [4]=CMD_ACK and [5]=this command's subtype both have to match.
        val logger = mock<AAPSLogger>()
        val cmd = cmd(false, logger)

        cmd.handleParsedResponse(ack(subtype = LumipodOperationalCodec.SUBTYPE_PRIMING))

        val message = argumentCaptor<String>()
        verify(logger).debug(eq(LTag.PUMPCOMM), message.capture())
        assertTrue(message.firstValue.contains("CmdSmartModeSet"), message.firstValue)
    }

    @Test
    fun `a valid ack is not reported as invalid`() {
        val logger = mock<AAPSLogger>()
        val cmd = cmd(false, logger)

        cmd.handleParsedResponse(ack())

        val message = argumentCaptor<String>()
        verify(logger).debug(eq(LTag.PUMPCOMM), message.capture())
        assertTrue(message.firstValue.contains("ack"), message.firstValue)
        assertTrue(!message.firstValue.contains("invalid"), message.firstValue)
    }
}
