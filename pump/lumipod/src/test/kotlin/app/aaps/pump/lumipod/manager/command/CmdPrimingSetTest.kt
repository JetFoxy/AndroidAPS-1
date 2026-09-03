package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdPrimingSetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    @Test
    fun `buildPayload sends SET REWINDING with the 48000 motor target`() {
        val cmd = CmdPrimingSet(aapsLogger, preferences, equilManager, operationalState)
        val payload = cmd.buildPayload()

        // Real bytes captured live on real hardware, both 2026-08-06 and 2026-08-10
        // (see lumipod_official_app_priming_capture_aug10 memory): `01 06 80 bb 00 00`.
        assertArrayEquals(byteArrayOf(0x01, 0x06, 0x80.toByte(), 0xbb.toByte(), 0x00, 0x00), payload)
    }
}
