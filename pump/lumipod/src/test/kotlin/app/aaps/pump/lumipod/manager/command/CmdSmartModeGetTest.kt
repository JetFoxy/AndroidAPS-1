package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.Mock

/**
 * P.SM of doc/LUMIPOD_SMARTMODE_OFF_PLAN_2026-11-25.md: GET_SMART_MODE (`0x1307`) answers with a
 * single state byte, as the official GET_SMART_MODE handler does (`PumpModel.java:434-437`,
 * `byte b2 = message.getData()[0]`). Only the response body length differs from a malformed frame;
 * a wrong-length or wrong-subtype reply yields no value and the caller decides what to do.
 */
class CmdSmartModeGetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    private fun cmd(logger: AAPSLogger = aapsLogger) = CmdSmartModeGet(logger, preferences, equilManager, operationalState)

    private fun response(subtype: Byte, payload: ByteArray): ByteArray =
        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, subtype) + payload

    @Test
    fun `wirePort is PORT_SMART, never PORT_CONFIG where subtype 07 means priming`() {
        val cmd = cmd()

        assertEquals(LumipodOperationalCodec.PORT_SMART, cmd.wirePort)
        assert(cmd.wirePort != LumipodOperationalCodec.PORT_CONFIG) {
            "subtype 0x07 is PRIMING on PORT_CONFIG; smart state must stay on PORT_SMART"
        }
    }

    @Test
    fun `buildPayload is CMD_GET followed by smart state subtype`() {
        assertArrayEquals(byteArrayOf(0x02, 0x07), cmd().buildPayload())
    }

    @Test
    fun `a one-byte ON reply is read as smart mode 1`() {
        val cmd = cmd()

        cmd.handleParsedResponse(response(LumipodOperationalCodec.SUBTYPE_SMART_STATE, byteArrayOf(1)))

        assertEquals(1, cmd.value)
    }

    @Test
    fun `a one-byte OFF reply is read as smart mode 0`() {
        val cmd = cmd()

        cmd.handleParsedResponse(response(LumipodOperationalCodec.SUBTYPE_SMART_STATE, byteArrayOf(0)))

        assertEquals(0, cmd.value)
    }

    @Test
    fun `a four-byte reply is read as a little-endian smart state`() {
        val cmd = cmd()

        cmd.handleParsedResponse(response(LumipodOperationalCodec.SUBTYPE_SMART_STATE, byteArrayOf(1, 0, 0, 0)))

        assertEquals(1, cmd.value)
    }

    @Test
    fun `a multi-byte reply that is not one or four bytes is ignored`() {
        val cmd = cmd()

        cmd.handleParsedResponse(response(LumipodOperationalCodec.SUBTYPE_SMART_STATE, byteArrayOf(1, 0, 0, 0, 0)))

        assertNull(cmd.value)
    }

    @Test
    fun `a short reply is ignored`() {
        val cmd = cmd()

        cmd.handleParsedResponse(byteArrayOf(0x05, 0x07, 0x01))

        assertNull(cmd.value)
    }

    @Test
    fun `a reply with a foreign subtype is ignored`() {
        val cmd = cmd()

        cmd.handleParsedResponse(response(LumipodOperationalCodec.SUBTYPE_DEVICE_INFO, byteArrayOf(1)))

        assertNull(cmd.value)
    }
}
