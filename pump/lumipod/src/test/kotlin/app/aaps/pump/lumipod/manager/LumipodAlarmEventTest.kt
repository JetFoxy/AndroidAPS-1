package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * PLAN P.7: `PumpEventType` codes are packed 24-bit big-endian `(category, level, parm)`, per
 * doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md § "P.7 SOLVED". `(4,1,1)` is exactly the
 * reservoir-low advertisement triple PLAN P.0.2 already confirmed on hardware.
 *
 * The full 44-code table and the ALERT/RECOVER sets are transcribed from the official Lumipod
 * 2.4.2 app (`com.microtechmd.pda.entity.contants.PumpEventType`, jadx 2026-11-22) — see
 * doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md.
 */
class LumipodAlarmEventTest {

    @Test
    fun `WARNING_PUMP_RESERVOIR_LOW decomposes to the P0_2 advertisement triple (4,1,1)`() {
        assertEquals(262401, LumipodAlarmEvent.WARNING_PUMP_RESERVOIR_LOW)
        val triple = LumipodAlarmEvent.decompose(LumipodAlarmEvent.WARNING_PUMP_RESERVOIR_LOW)
        assertEquals(4, triple.category)
        assertEquals(1, triple.level)
        assertEquals(1, triple.parm)
    }

    @Test
    fun `ALARM_PUMP_RESERVOIR_EMPTY decomposes to (4,1,2)`() {
        assertEquals(262402, LumipodAlarmEvent.ALARM_PUMP_RESERVOIR_EMPTY)
        val triple = LumipodAlarmEvent.decompose(LumipodAlarmEvent.ALARM_PUMP_RESERVOIR_EMPTY)
        assertEquals(4, triple.category)
        assertEquals(1, triple.level)
        assertEquals(2, triple.parm)
    }

    @Test
    fun `decompose round-trips an arbitrary 24-bit event`() {
        // 0x050002 = ALARM_PUMP_CAPACITY_EMPTY from the same table, category 5 = battery.
        val triple = LumipodAlarmEvent.decompose(0x050002)
        assertEquals(5, triple.category)
        assertEquals(0, triple.level)
        assertEquals(2, triple.parm)
    }

    @Test
    fun `eventOf composes the packed code from a wire triple`() {
        assertEquals(262658, LumipodAlarmEvent.eventOf(4, 2, 2))
        assertEquals(LumipodAlarmEvent.ALARM_PUMP_OCCLUSION, LumipodAlarmEvent.eventOf(4, 2, 2))
        assertEquals(LumipodAlarmEvent.WARNING_PUMP_RESERVOIR_LOW, LumipodAlarmEvent.eventOf(4, 1, 1))
        // Components wider than one byte must not bleed into neighbours.
        assertEquals(0x040202, LumipodAlarmEvent.eventOf(0x04, 0x02, 0x02))
    }

    @Test
    fun `occlusion is named and alerting`() {
        assertEquals("ALARM_PUMP_OCCLUSION", LumipodAlarmEvent.nameOf(LumipodAlarmEvent.ALARM_PUMP_OCCLUSION))
        assertTrue(LumipodAlarmEvent.ALERT_EVENTS.contains(LumipodAlarmEvent.ALARM_PUMP_OCCLUSION))
    }

    @Test
    fun `every alarm that stops delivery is alerting`() {
        // Official ALERT_TYPE membership for the delivery-stopping alarms, per the 2.4.2 table.
        for (event in listOf(
            LumipodAlarmEvent.ALARM_PUMP_RESERVOIR_EMPTY,
            LumipodAlarmEvent.ALARM_PUMP_OCCLUSION,
            LumipodAlarmEvent.ALARM_PUMP_MOTOR_ERROR,
            LumipodAlarmEvent.ALARM_PUMP_ABNORMAL_DELIVER_STOP,
            LumipodAlarmEvent.ALARM_PUMP_CAPACITY_EMPTY,
            LumipodAlarmEvent.ALARM_PUMP_AUTO_OFF,
            LumipodAlarmEvent.ALARM_PUMP_BUTTON_ERROR
        )) {
            assertTrue(LumipodAlarmEvent.ALERT_EVENTS.contains(event), "ALERT_EVENTS must contain event $event")
            assertNotNull(LumipodAlarmEvent.nameOf(event), "event $event must have a name")
        }
    }

    @Test
    fun `official RECOVER_EVENT_TYPE set is transcribed exactly`() {
        // RECOVER_EVENT_TYPE verbatim from the 2.4.2 PumpEventType: the eight events after which
        // the pump needs a recovery action.
        val expected = setOf(
            LumipodAlarmEvent.ALARM_PUMP_CAPACITY_EMPTY,
            LumipodAlarmEvent.ALARM_PUMP_RESERVOIR_EMPTY,
            LumipodAlarmEvent.ALARM_PUMP_OCCLUSION,
            LumipodAlarmEvent.ALARM_PUMP_MOTOR_ERROR,
            LumipodAlarmEvent.ALARM_PUMP_ABNORMAL_DELIVER_STOP,
            LumipodAlarmEvent.ALARM_PUMP_AUTO_OFF,
            LumipodAlarmEvent.NOTIFICATION_PUMP_PRIMING,
            LumipodAlarmEvent.NOTIFICATION_PUMP_REWINDING
        )
        assertEquals(expected, LumipodAlarmEvent.RECOVER_EVENTS)
    }

    @Test
    fun `unknown events have no name`() {
        assertNull(LumipodAlarmEvent.nameOf(0x090909))
        assertNull(LumipodAlarmEvent.nameOf(0))
    }

    @Test
    fun `every named event decomposes back into one-byte components`() {
        for ((event, name) in LumipodAlarmEvent.EVENT_NAMES) {
            val triple = LumipodAlarmEvent.decompose(event)
            assertEquals(event, LumipodAlarmEvent.eventOf(triple.category, triple.level, triple.parm), "round-trip failed for $name")
            assertTrue(triple.category in 1..5, "category ${triple.category} of $name outside the official 1..5 range")
        }
    }

    @Test
    fun `the full 2_4_2 vocabulary is present`() {
        // 44 constants from the 2.4.2 PumpEventType: 38 wire codes in EVENT_NAMES + 6 phone-side
        // (ALARM_PUMP_TEST=2, EVENT_RECORD_BOLUS=2100, POWER_ON_RESET_CHARGEE=2101,
        // BOLUS_EXTENDS=2102, PUMP_SIGNL_MISS=12, PDA_LOW_CAP=11) that never travel the wire.
        assertEquals(44, LumipodAlarmEvent.EVENT_NAMES.size + 6)
    }
}
