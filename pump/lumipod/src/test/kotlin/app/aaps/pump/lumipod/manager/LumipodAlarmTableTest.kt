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
}
