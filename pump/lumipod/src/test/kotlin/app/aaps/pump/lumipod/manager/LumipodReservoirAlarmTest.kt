package app.aaps.pump.lumipod.manager

import app.aaps.pump.lumipod.keys.LumipodIntKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * PLAN P.2. The bands this replaces were hardcoded `6..10` / `3..5` / `<= 2` and never consulted the
 * user's threshold, so the case that prompted this work — a 30 U reservoir against a 35 U threshold —
 * fell in no band at all and AAPS stayed silent.
 */
class LumipodReservoirAlarmTest {

    @Test
    fun `the case that used to fall through every band now warns`() {
        // 30 U with a 35 U threshold: silent under the old 6..10 / 3..5 / <=2 bands.
        assertEquals(LumipodReservoirAlarm.Level.LOW, LumipodReservoirAlarm.level(30, 35))
    }

    @Test
    fun `above the threshold is silent`() {
        assertEquals(LumipodReservoirAlarm.Level.NONE, LumipodReservoirAlarm.level(36, 35))
        assertEquals(LumipodReservoirAlarm.Level.NONE, LumipodReservoirAlarm.level(150, 35))
    }

    @Test
    fun `exactly at the threshold warns`() {
        assertEquals(LumipodReservoirAlarm.Level.LOW, LumipodReservoirAlarm.level(35, 35))
    }

    @Test
    fun `critical does not depend on the threshold`() {
        // Someone silencing warnings by setting the threshold to 0 must still be told the reservoir
        // is actually empty -- CRITICAL is a fact about the pump, not a preference.
        assertEquals(LumipodReservoirAlarm.Level.CRITICAL, LumipodReservoirAlarm.level(5, 0))
        assertEquals(LumipodReservoirAlarm.Level.CRITICAL, LumipodReservoirAlarm.level(0, 0))
        assertEquals(LumipodReservoirAlarm.Level.CRITICAL, LumipodReservoirAlarm.level(3, 50))
    }

    @Test
    fun `critical wins over low`() {
        assertEquals(LumipodReservoirAlarm.Level.CRITICAL, LumipodReservoirAlarm.level(5, 35))
        assertEquals(LumipodReservoirAlarm.Level.LOW, LumipodReservoirAlarm.level(6, 35))
    }

    @Test
    fun `an out-of-range threshold is coerced, not trusted`() {
        val max = LumipodIntKey.LowInsulinThreshold.max
        // A hand-edited or stale preference must not widen the warning band without limit.
        assertEquals(LumipodReservoirAlarm.Level.NONE, LumipodReservoirAlarm.level(max + 1, 9999))
        assertEquals(LumipodReservoirAlarm.Level.LOW, LumipodReservoirAlarm.level(max, 9999))
    }
}
