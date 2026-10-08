package app.aaps.pump.apex.reconciliation

import app.aaps.core.interfaces.stats.TddCalculator
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Compares AAPS's own treatment records against what the pump itself reports having delivered,
 * over the same interval — see [InsulinExpectation] and [ReconciliationResult] for what this is
 * for and why it's split into basal/bolus.
 *
 * Not yet called from anywhere in the driver. What's still missing before it can be: a source for
 * [reconcile]'s `pumpReportedUnits` argument (a running counter read from the pump — candidates
 * are [app.aaps.pump.apex.connectivity.commands.pump.StatusV1.totalDailyDose] or successive
 * [app.aaps.pump.apex.connectivity.commands.pump.TDDEntry] reads, neither wired up for this yet),
 * a tolerance tuned against real connection/timestamp jitter rather than guessed, where in
 * [app.aaps.pump.apex.ApexService]'s lifecycle to actually run the comparison, and a decision on
 * what a persistent disagreement should do — alarm the user, just log it, or something in between.
 */
@SingleIn(AppScope::class)
class ApexReconciliation @Inject constructor(
    private val tddCalculator: TddCalculator,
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
        val expected = InsulinExpectation(basalUnits = tdd.basalAmount, bolusUnits = tdd.bolusAmount)
        return ReconciliationResult(expected, pumpReportedUnits, toleranceUnits)
    }
}
