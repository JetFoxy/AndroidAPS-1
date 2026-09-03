package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.profile.Profile
import app.aaps.pump.equil.driver.definition.BasalSchedule
import app.aaps.pump.equil.driver.definition.BasalScheduleEntry
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.shared.tests.TestBaseWithProfile
import org.joda.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdBasalSetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    @Mock
    private lateinit var profile: Profile

    private val operationalState = LumipodOperationalState()

    @Test
    fun `flat half unit profile encodes 40 units in all 48 slots`() {
        val schedule = BasalSchedule((0..23).map { hour ->
            BasalScheduleEntry(0.5, Duration.standardHours(hour.toLong()))
        })
        val payload = CmdBasalSet(schedule, profile, aapsLogger, preferences, equilManager, operationalState).buildPayload()

        assertEquals(98, payload.size)
        assertEquals(0x01.toByte(), payload[0])
        assertEquals(0x02.toByte(), payload[1])
        for (index in 2 until payload.size step 2) {
            assertEquals(0x28.toByte(), payload[index])
            assertEquals(0x00.toByte(), payload[index + 1])
        }
    }
}
