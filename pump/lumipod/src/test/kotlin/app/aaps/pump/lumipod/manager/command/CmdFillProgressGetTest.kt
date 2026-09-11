package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdFillProgressGetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    @Test
    fun `buildPayload sends GET PRIMING with zero param`() {
        val cmd = CmdFillProgressGet(aapsLogger, preferences, equilManager, operationalState)
        val payload = cmd.buildPayload()

        assertArrayEquals(byteArrayOf(0x02, 0x07, 0x00, 0x00, 0x00, 0x00), payload)
    }

    @Test
    fun `parseOperationalResponse reads the u32 progress value after envelope`() {
        val cmd = CmdFillProgressGet(aapsLogger, preferences, equilManager, operationalState)
        // Response envelope: [seq][3B marker][05 07][f5 01 00 00].
        cmd.parseOperationalResponse(byteArrayOf(0x01, 0xd7.toByte(), 0x13, 0x00, 0x05, 0x07, 0xf5.toByte(), 0x01, 0x00, 0x00))

        assertEquals(501, cmd.progress)
    }

    @Test
    fun `parseOperationalResponse reads zero progress`() {
        val cmd = CmdFillProgressGet(aapsLogger, preferences, equilManager, operationalState)
        cmd.parseOperationalResponse(byteArrayOf(0x01, 0xd7.toByte(), 0x13, 0x00, 0x05, 0x07, 0x00, 0x00, 0x00, 0x00))

        assertEquals(0, cmd.progress)
    }
}
