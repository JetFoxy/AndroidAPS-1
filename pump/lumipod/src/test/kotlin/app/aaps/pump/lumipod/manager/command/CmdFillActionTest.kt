package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdFillActionTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    @Test
    fun `buildPayload uses the observed hold parameter`() {
        val cmd = CmdFillAction(aapsLogger, preferences, equilManager, operationalState)

        assertArrayEquals(byteArrayOf(0x02, 0x07, 0x78, 0x00, 0x00, 0x00), cmd.buildPayload())
    }

    @Test
    fun `parseOperationalResponse exposes nonzero contact progress`() {
        val cmd = CmdFillAction(aapsLogger, preferences, equilManager, operationalState)

        cmd.parseOperationalResponse(byteArrayOf(1, 2, 3, 4, 5, 7, 0xf5.toByte(), 1, 0, 0))

        assertEquals(501, cmd.progress)
    }
}
