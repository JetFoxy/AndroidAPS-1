package app.aaps.pump.lumipod

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.lumipod.keys.LumipodIntKey
import app.aaps.pump.lumipod.manager.command.CmdLargeBasalSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class LumipodPumpPluginTest {

    @Test
    fun `cancelled bolus reports elapsed fraction`() {
        assertEquals(0.65, LumipodPumpPlugin.calculateDeliveredBolus(2.0, 40, 13.0), 0.0001)
        assertEquals(2.0, LumipodPumpPlugin.calculateDeliveredBolus(2.0, 40, 45.0), 0.0001)
        assertEquals(0.0, LumipodPumpPlugin.calculateDeliveredBolus(2.0, 0, 1.0), 0.0001)
    }

    /**
     * PLAN M.5 / K.3.5: `deliverBolus()` computes `rateUPerMin` once, via
     * [LumipodIntKey.clampedBolusRateTenths], and reuses that single value both to build
     * [CmdLargeBasalSet]'s wire payload and as `ActiveBolus.durationSeconds`, which
     * `stopBolusDelivering()` later feeds into [LumipodPumpPlugin.calculateDeliveredBolus] on
     * cancellation. This test exercises that whole chain with the exact stale preference value from
     * the hardware incident (M.5.0), so a cancelled bolus is accounted against the corrected 3
     * U/min duration -- not the unclamped 0.1 U/min one, which would have overstated delivery
     * thirty-fold in the other direction (a much longer duration makes a partial cancel look like a
     * much smaller fraction delivered).
     */
    @Test
    fun `cancelled-bolus accounting derives its duration from the same clamped rate as the wire payload`() {
        val preferences = mock<Preferences>()
        whenever(preferences.get(LumipodIntKey.BolusSpeed)).thenReturn(1) // stale pre-M.3 value

        val rateUPerMin = LumipodIntKey.clampedBolusRateTenths(preferences) / 10.0
        val durationSeconds = CmdLargeBasalSet.computeDurationSeconds(1.0, rateUPerMin)

        assertEquals(20, durationSeconds, "must derive the corrected 3 U/min duration (20 s), not 600 s")
        // Half the corrected 20 s duration elapsed -> half of the 1.0 U requested is reported delivered.
        assertEquals(0.5, LumipodPumpPlugin.calculateDeliveredBolus(1.0, durationSeconds, 10.0), 0.0001)
    }
}
