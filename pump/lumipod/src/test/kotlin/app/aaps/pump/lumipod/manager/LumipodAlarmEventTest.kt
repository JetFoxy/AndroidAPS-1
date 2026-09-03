package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * PLAN P.7: `PumpEventType` codes are packed 24-bit big-endian `(category, level, parm)`, per
 * doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md § "P.7 SOLVED". `(4,1,1)` is exactly the
 * reservoir-low advertisement triple PLAN P.0.2 already confirmed on hardware.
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
}
