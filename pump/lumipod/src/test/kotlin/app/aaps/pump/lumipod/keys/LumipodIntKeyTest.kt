package app.aaps.pump.lumipod.keys

import app.aaps.pump.lumipod.manager.command.CmdLargeBasalSet
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever

/**
 * PLAN M.5 (BLOCKING, found on hardware 2026-08-13): PLAN M.3 changed the meaning of the persisted
 * `key_lumipod_bolus_speed` preference from a 1..5 speed index (default 1) to U/min x 10 (default
 * 30), without renaming the key. Every upgraded install still held the old value `1`, silently
 * reinterpreted under the new unit as `1 / 10 = 0.1 U/min` -- thirty times slower than intended, so
 * a 1.0 U bolus carried `f2 = 600` seconds instead of 20 and the pump was still delivering when the
 * next bolus arrived.
 *
 * The key was renamed to `key_lumipod_bolus_rate_tenths` (a renamed key has no stored value, so
 * every install falls back to the default) and every read now goes through
 * [LumipodIntKey.clampedBolusRateTenths], which treats any stored value outside `15..150` as absent
 * rather than dividing it by 10 blindly.
 */
class LumipodIntKeyTest : TestBaseWithProfile() {

    @Test
    fun `key was renamed so upgraded installs cannot resurrect the old ambiguous value`() {
        assertEquals("key_lumipod_bolus_rate_tenths", LumipodIntKey.BolusSpeed.key)
    }

    @Test
    fun `clampedBolusRateTenths falls back to the default for the stale pre-M3 speed index`() {
        // The exact regression: an upgraded install still has this stored from before M.3.
        whenever(preferences.get(LumipodIntKey.BolusSpeed)).thenReturn(1)

        assertEquals(30, LumipodIntKey.clampedBolusRateTenths(preferences))
    }

    @Test
    fun `clampedBolusRateTenths falls back to the default below the valid range`() {
        whenever(preferences.get(LumipodIntKey.BolusSpeed)).thenReturn(14)

        assertEquals(30, LumipodIntKey.clampedBolusRateTenths(preferences))
    }

    @Test
    fun `clampedBolusRateTenths falls back to the default above the valid range`() {
        whenever(preferences.get(LumipodIntKey.BolusSpeed)).thenReturn(151)

        assertEquals(30, LumipodIntKey.clampedBolusRateTenths(preferences))
    }

    @Test
    fun `clampedBolusRateTenths falls back to the default for a negative or zero value`() {
        whenever(preferences.get(LumipodIntKey.BolusSpeed)).thenReturn(0)
        assertEquals(30, LumipodIntKey.clampedBolusRateTenths(preferences))

        whenever(preferences.get(LumipodIntKey.BolusSpeed)).thenReturn(-1)
        assertEquals(30, LumipodIntKey.clampedBolusRateTenths(preferences))
    }

    @Test
    fun `clampedBolusRateTenths passes through all three valid offered rates unchanged`() {
        listOf(15, 30, 150).forEach { valid ->
            whenever(preferences.get(LumipodIntKey.BolusSpeed)).thenReturn(valid)
            assertEquals(valid, LumipodIntKey.clampedBolusRateTenths(preferences))
        }
    }

    @Test
    fun `stale stored value yields the corrected 3 U min bolus duration, not 30x slower`() {
        // The regression that was missed by every unit test before M.5: reading the stale value
        // raw and dividing by 10 gives 0.1 U/min (f2 = 600 s for 1.0 U); the clamp must instead
        // fall back to the default 3 U/min (f2 = 20 s).
        whenever(preferences.get(LumipodIntKey.BolusSpeed)).thenReturn(1)

        val rateTenths = LumipodIntKey.clampedBolusRateTenths(preferences)
        val f2Seconds = CmdLargeBasalSet.computeDurationSeconds(1.0, rateTenths / 10.0)

        assertEquals(20, f2Seconds, "must be 3 U/min (20 s), not the unclamped 0.1 U/min (600 s)")
    }
}
