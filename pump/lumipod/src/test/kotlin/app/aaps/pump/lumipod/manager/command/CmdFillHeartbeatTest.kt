package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdFillHeartbeatTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    @Test
    fun `buildPayload sends read-only heartbeat`() {
        val cmd = CmdFillHeartbeat(aapsLogger, preferences, equilManager, operationalState)

        assertArrayEquals(byteArrayOf(0x06, 0x00), cmd.buildPayload())
    }
}
