package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdOperationalResponseParserTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    @Test
    fun `running mode reads payload after envelope`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        cmd.parseOperationalResponse(byteArrayOf(1, 2, 3, 4, 0x05, 0x00, 1, 0, 0, 0))

        org.mockito.kotlin.verify(equilManager).setRunMode(1)
    }

    @Test
    fun `running mode ignores full status blob`() {
        val cmd = CmdRunningModeGet(aapsLogger, preferences, equilManager, operationalState)

        cmd.parseOperationalResponse(byteArrayOf(1, 2, 3, 4, 0x05, 0x00, 13, 0, 0, 6, 7, 13, 0, 2, 0, 0, 0, 0, 1, 1, 1, 0, 0x70, 0x17, 0, 0))

        org.mockito.Mockito.verifyNoInteractions(equilManager)
    }

    @Test
    fun `capacity reads u32 payload after envelope`() {
        val cmd = CmdCapacityGet(aapsLogger, preferences, equilManager, operationalState)

        cmd.parseOperationalResponse(byteArrayOf(1, 2, 3, 4, 0x05, 0x09, 0x2a, 0, 0, 0))

        assertEquals(42, cmd.reservoirUnits)
        org.mockito.kotlin.verify(equilManager).setCurrentInsulin(42)
    }
}
