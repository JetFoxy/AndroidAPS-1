package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdFillBusyGetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    @Test
    fun `buildPayload requests the busy state`() {
        val cmd = CmdFillBusyGet(aapsLogger, preferences, equilManager, operationalState)

        assertArrayEquals(byteArrayOf(0x02, 0x01), cmd.buildPayload())
    }

    @Test
    fun `parseOperationalResponse reads busy flag after envelope`() {
        val busy = CmdFillBusyGet(aapsLogger, preferences, equilManager, operationalState)
        busy.parseOperationalResponse(byteArrayOf(1, 2, 3, 4, 5, 1, 1))
        assertTrue(busy.busy)

        val idle = CmdFillBusyGet(aapsLogger, preferences, equilManager, operationalState)
        idle.parseOperationalResponse(byteArrayOf(1, 2, 3, 4, 5, 1, 0))
        assertFalse(idle.busy)
    }
}
