package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.profile.Profile
import app.aaps.pump.equil.database.BolusType
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.driver.definition.BasalSchedule
import app.aaps.pump.equil.driver.definition.BasalScheduleEntry
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.shared.tests.TestBaseWithProfile
import org.joda.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.whenever

/**
 * The journal's "Действия" tab shows a TBR's rate and duration, a bolus amount and the basal profile
 * from [EquilHistoryRecord]. EquilManager.addHistory fills those only for Equil's own command classes,
 * so the Lumipod commands fill their own through [BaseCmd.fillHistoryRecord]; without it the journal
 * showed "Rate: 0,00 U/h, duration: 0 minutes" for every TBR.
 */
class LumipodHistoryRecordTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    private fun emptyRecord() = EquilHistoryRecord(System.currentTimeMillis(), "Equil - test")

    @Test
    fun `a temp basal record carries the rate and the duration in minutes`() {
        val command = CmdTempBasalSet(1.5, 60, aapsLogger, preferences, equilManager, operationalState)
        val record = emptyRecord()

        command.fillHistoryRecord(record)

        assertNotNull(record.tempBasalRecord)
        assertEquals(1.5, record.tempBasalRecord!!.rate, 1e-9)
        assertEquals(60 * 60 * 1000, record.tempBasalRecord!!.duration)
        assertEquals(EquilHistoryRecord.EventType.SET_TEMPORARY_BASAL, command.getEventType())
    }

    @Test
    fun `a cancelled temp basal record has no rate to show`() {
        val command = CmdTempBasalSet(0.0, 0, aapsLogger, preferences, equilManager, operationalState)
        command.cancel = true
        val record = emptyRecord()

        command.fillHistoryRecord(record)

        assertNull(record.tempBasalRecord)
        assertEquals(EquilHistoryRecord.EventType.CANCEL_TEMPORARY_BASAL, command.getEventType())
    }

    @Test
    fun `a bolus record carries the amount`() {
        val command = CmdLargeBasalSet(1.2, aapsLogger, preferences, equilManager, operationalState)
        val record = emptyRecord()

        command.fillHistoryRecord(record)

        assertEquals(1.2, record.bolusRecord!!.amount, 1e-9)
        assertEquals(BolusType.SMB, record.bolusRecord!!.bolusType)
        assertEquals(EquilHistoryRecord.EventType.SET_BOLUS, command.getEventType())
    }

    @Test
    fun `a cancelled bolus record has no amount to show`() {
        val command = CmdLargeBasalSet(0.0, aapsLogger, preferences, equilManager, operationalState)
        val record = emptyRecord()

        command.fillHistoryRecord(record)

        assertNull(record.bolusRecord)
        assertEquals(EquilHistoryRecord.EventType.CANCEL_BOLUS, command.getEventType())
    }

    @Test
    fun `a basal profile record carries the profile segments`() {
        val profile: Profile = org.mockito.kotlin.mock()
        whenever(profile.getBasalValues()).thenReturn(
            arrayOf(Profile.ProfileValue(0, 0.5), Profile.ProfileValue(8 * 3600, 0.6))
        )
        val schedule = BasalSchedule((0..23).map { hour ->
            BasalScheduleEntry(0.5, Duration.standardHours(hour.toLong()))
        })
        val command = CmdBasalSet(schedule, profile, aapsLogger, preferences, equilManager, operationalState)
        val record = emptyRecord()

        command.fillHistoryRecord(record)

        val segments = record.basalValuesRecord!!.segments
        assertEquals(2, segments.size)
        assertEquals(0.5, segments[0].value, 1e-9)
        assertEquals(0.6, segments[1].value, 1e-9)
        assertEquals(EquilHistoryRecord.EventType.SET_BASAL_PROFILE, command.getEventType())
    }
}
