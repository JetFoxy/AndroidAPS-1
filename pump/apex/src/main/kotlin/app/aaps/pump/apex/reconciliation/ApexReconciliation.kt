package app.aaps.pump.apex.reconciliation

import app.aaps.core.interfaces.stats.TddCalculator
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Compares AAPS's own treatment records against what the pump itself reports having delivered,
 * over the same interval — see [InsulinExpectation] and [ReconciliationResult] for what this is
 * for and why it's split into basal/bolus/rounding-surplus.
 *
 * Called from [app.aaps.pump.apex.ApexService.reconcileCompletedDay], once per fully-elapsed day,
 * with `pumpReportedUnits` taken from that day's [app.aaps.pump.apex.connectivity.commands.pump.
 * TDDEntry.total]. Still open: [ApexBasalRoundingModel] folds in the one *confirmed* firmware
 * rounding behaviour (see its own doc), but [app.aaps.pump.apex.ApexService.
 * RECONCILIATION_TOLERANCE_UNITS] itself remains an initial guess for connection/timestamp jitter,
 * not tuned against real field data — and the 1-2 U/h tier's rounding behaviour is still
 * unconfirmed (same memory), so a day that spends real time there is only as accurate as that gap
 * allows. The decision already made, deliberately: a disagreement is logged and traced, not
 * alarmed — see `RECONCILIATION_TOLERANCE_UNITS`'s own doc for why.
 */
@SingleIn(AppScope::class)
class ApexReconciliation @Inject constructor(
    private val tddCalculator: TddCalculator,
    private val basalRoundingModel: ApexBasalRoundingModel,
) {
    /**
     * @param pumpReportedUnits what the pump itself reports delivered over the same `[from, to)`.
     * @param toleranceUnits see [ReconciliationResult.toleranceUnits] — size it off the caller's
     *   own notion of "close enough", not a bare constant.
     * @return null if AAPS's own records don't cover the interval (e.g. no profile active for
     *   part of it) — [TddCalculator.calculateInterval] is asked not to guess at missing data, so
     *   there is then nothing meaningful to compare against.
     */
    suspend fun reconcile(from: Long, to: Long, pumpReportedUnits: Double, toleranceUnits: Double): ReconciliationResult? {
        val tdd = tddCalculator.calculateInterval(from, to, allowMissingData = false) ?: return null
        val expected = InsulinExpectation(
            basalUnits = tdd.basalAmount,
            bolusUnits = tdd.bolusAmount,
            pumpRoundingSurplusUnits = basalRoundingModel.expectedRoundingSurplus(from, to),
        )
        return ReconciliationResult(expected, pumpReportedUnits, toleranceUnits)
    }
}
