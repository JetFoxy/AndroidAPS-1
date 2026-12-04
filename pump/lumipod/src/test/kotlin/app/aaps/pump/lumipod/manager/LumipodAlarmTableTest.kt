package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * doc/LUMIPOD_ALARM_TABLE_AUDIT_PLAN_2026-09-03.md. One test per audited triple, encoding that
 * plan's findings table verdicts -- plus the two triples that motivated the audit in the first
 * place, `(4,8,0)` (already known wrong) and `(4,1,1)` (Lumipod's real low-reservoir alarm, handled
 * separately by [LumipodReservoirAlarm] and not part of this table at all).
 */
class LumipodAlarmTableTest {

    @Test
    fun `(4,8,0) equil auto off during an ordinary fill is a known false positive`() {
        assertTrue(LumipodAlarmTable.isKnownFalsePositive(4, 8, 0))
    }

    @Test
    fun `(4,3,0) detected motor reversal is a known false positive -- NOTIFICATION_PUMP_BACK is never user-facing on Lumipod`() {
        assertTrue(LumipodAlarmTable.isKnownFalsePositive(4, 3, 0))
    }

    @Test
    fun `(4,2,2) infusion blockage is a real Lumipod alarm -- ALARM_PUMP_OCCLUSION`() {
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(4, 2, 2))
    }

    @Test
    fun `(4,3,2) motor malfunction is a real Lumipod alarm -- ALARM_PUMP_MOTOR_ERROR`() {
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(4, 3, 2))
    }

    @Test
    fun `(4,6,1) about-to-auto-off warning is real on Lumipod -- WARNING_PUMP_ABOUT_TO_AUTO_OFF`() {
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(4, 6, 1))
    }

    @Test
    fun `(4,6,2) auto off alarm is real on Lumipod -- ALARM_PUMP_AUTO_OFF`() {
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(4, 6, 2))
    }

    @Test
    fun `(5,1,2) abnormal infusion stopped is real on Lumipod -- ALARM_PUMP_ABNORMAL_DELIVER_STOP`() {
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(5, 1, 2))
    }

    @Test
    fun `(4,1,1) low reservoir is out of scope for this table -- handled separately by LumipodReservoirAlarm`() {
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(4, 1, 1))
    }

    @Test
    fun `a null component is treated as unclassifiable, not wrong`() {
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(null, 8, 0))
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(4, null, 0))
        assertFalse(LumipodAlarmTable.isKnownFalsePositive(4, 8, null))
    }

    // --- isUserFacingAlarm: the official 2.4.2 ALERT_TYPE set as the notification gate ---

    @Test
    fun `every delivery-stopping alarm is user facing regardless of what is running`() {
        // The headline case: occlusion on basal must reach the user, not only during a bolus.
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(4, 2, 2))
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(4, 3, 2))
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(4, 1, 2))
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(5, 0, 2))
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(5, 1, 2))
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(4, 6, 2))
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(5, 2, 2))
    }

    @Test
    fun `warnings the official app alerts on are user facing`() {
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(4, 1, 1)) // reservoir low
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(5, 0, 1)) // battery low
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(4, 6, 1)) // about to auto off
        assertTrue(LumipodAlarmTable.isUserFacingAlarm(4, 6, 0)) // about to auto off notification
    }

    @Test
    fun `the two audited false positives are never user facing`() {
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, 8, 0)) // fill/rewind
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, 3, 0)) // pump-back
    }

    @Test
    fun `ordinary notifications are not user facing`() {
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, 0, 0)) // rate changed
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, 7, 0)) // priming
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, 5, 0)) // deliver suspend
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, 12, 0)) // suspend 15
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, 9, 0)) // more-unknown
    }

    @Test
    fun `unknown triples and null components are not user facing`() {
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(9, 9, 9))
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(null, 2, 2))
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, null, 2))
        assertFalse(LumipodAlarmTable.isUserFacingAlarm(4, 2, null))
    }
}
