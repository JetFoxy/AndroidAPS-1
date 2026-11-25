package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.data.RunMode
import app.aaps.pump.equil.driver.definition.ActivationProgress
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * HW 2026-11-25: a 15 U bolus was allowed on a pod that was still PRIMING with an empty reservoir,
 * twice, because the stale accepted reservoir (290 U) masked the real 0 and PRIMING was not checked.
 */
class LumipodBolusGateTest {

    @Test
    fun `a bolus while the pod is priming is rejected before any reservoir check`() {
        assertEquals(
            LumipodBolusGate.Rejection.PRIMING,
            LumipodBolusGate.check(
                insulin = 15.0,
                runMode = RunMode.RUN,
                activationProgress = ActivationProgress.PRIMING,
                reservoirUnits = 290
            )
        )
    }

    @Test
    fun `a zero amount is invalid`() {
        assertEquals(
            LumipodBolusGate.Rejection.INVALID_AMOUNT,
            LumipodBolusGate.check(0.0, RunMode.RUN, ActivationProgress.NONE, 100)
        )
    }

    @Test
    fun `a known non-running mode is rejected`() {
        assertEquals(
            LumipodBolusGate.Rejection.NOT_RUNNING,
            LumipodBolusGate.check(1.0, RunMode.SUSPEND, ActivationProgress.NONE, 100)
        )
    }

    @Test
    fun `an unknown run mode stays permissive`() {
        assertEquals(
            LumipodBolusGate.Rejection.NONE,
            LumipodBolusGate.check(1.0, null, ActivationProgress.NONE, 100)
        )
    }

    @Test
    fun `a bolus larger than the fresh reservoir is rejected`() {
        assertEquals(
            LumipodBolusGate.Rejection.INSUFFICIENT_RESERVOIR,
            LumipodBolusGate.check(15.0, RunMode.RUN, ActivationProgress.NONE, 12)
        )
    }

    @Test
    fun `an unknown reservoir cannot cover a bolus`() {
        assertEquals(
            LumipodBolusGate.Rejection.INSUFFICIENT_RESERVOIR,
            LumipodBolusGate.check(1.0, RunMode.RUN, ActivationProgress.NONE, null)
        )
    }

    @Test
    fun `a valid bolus passes`() {
        assertEquals(
            LumipodBolusGate.Rejection.NONE,
            LumipodBolusGate.check(1.0, RunMode.RUN, ActivationProgress.NONE, 100)
        )
    }
}
