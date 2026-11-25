package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.data.RunMode
import app.aaps.pump.equil.driver.definition.ActivationProgress

/**
 * HW 2026-11-25: two 15 U boluses were allowed on a pod still in PRIMING with an empty reservoir.
 * The bolus path checked only the (stale) accepted reservoir, so the pod's own low-reservoir alarm
 * was the first thing to reject the dose. This gate makes PRIMING an explicit rejection and uses
 * the fresh reservoir value.
 */
object LumipodBolusGate {

    enum class Rejection { NONE, INVALID_AMOUNT, PRIMING, NOT_RUNNING, INSUFFICIENT_RESERVOIR }

    fun check(
        insulin: Double,
        runMode: RunMode?,
        activationProgress: ActivationProgress?,
        reservoirUnits: Int?,
        fillInProgress: Boolean
    ): Rejection = when {
        insulin == 0.0 -> Rejection.INVALID_AMOUNT
        // Lumipod never advances the persisted flag to COMPLETED, so the bare flag stays PRIMING
        // forever. The hazardous window is the active fill/priming session (the screen holds the
        // connection); after it closes, the reservoir/run-mode gates take over.
        activationProgress == ActivationProgress.PRIMING && fillInProgress -> Rejection.PRIMING
        runMode != null && runMode !== RunMode.RUN -> Rejection.NOT_RUNNING
        insulin > (reservoirUnits ?: 0) -> Rejection.INSUFFICIENT_RESERVOIR
        else -> Rejection.NONE
    }
}
