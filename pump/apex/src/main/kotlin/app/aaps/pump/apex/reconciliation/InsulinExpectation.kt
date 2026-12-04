package app.aaps.pump.apex.reconciliation

/**
 * What AAPS's own records say should have been delivered over some interval — basal and bolus
 * kept as two components rather than one total because a disagreement that is basal-only
 * (continuous, grows with elapsed time) and one that is bolus-only (a single missed/extra dose)
 * point at different causes and want different messages to the user.
 *
 * Built from [app.aaps.core.interfaces.stats.TddCalculator.calculateInterval] — see
 * [ApexReconciliation] — not from a from-scratch resolution of profile/temp-basal records: that
 * calculation (percent-vs-absolute TBRs, profile-switch boundaries, the 5-minute sampling AAPS's
 * own IOB code uses for exactly this) already exists and is exercised daily by AAPS's own TDD/
 * stats screens, and duplicating it here would just be a second, unreviewed implementation of the
 * same arithmetic sitting next to the original.
 */
data class InsulinExpectation(
    val basalUnits: Double,
    val bolusUnits: Double,
    /**
     * The pump's own known-and-confirmed basal rounding surplus for the same interval — see
     * [ApexBasalRoundingModel]. Kept separate from [basalUnits] rather than folded into it: it
     * isn't what AAPS's own treatment records say should have been delivered, it's a documented
     * correction for a known firmware quirk, and keeping it visible here is what lets a caller
     * (or a test) tell "AAPS expected this much" apart from "and the pump rounds up by this much".
     */
    val pumpRoundingSurplusUnits: Double = 0.0,
) {
    init {
        require(basalUnits >= 0) { "negative expected basal: $basalUnits" }
        require(bolusUnits >= 0) { "negative expected bolus: $bolusUnits" }
        require(pumpRoundingSurplusUnits >= 0) { "negative rounding surplus: $pumpRoundingSurplusUnits" }
    }

    val totalUnits: Double get() = basalUnits + bolusUnits + pumpRoundingSurplusUnits
}

/**
 * Compares an [InsulinExpectation] against what the pump itself reports having delivered over the
 * same interval (e.g. a [app.aaps.pump.apex.connectivity.commands.pump.TDDEntry] delta or
 * [app.aaps.pump.apex.connectivity.commands.pump.StatusV1.totalDailyDose] difference).
 *
 * [toleranceUnits] exists because every input here is itself an approximation: the pump quantises
 * delivery to 0.025U steps and AAPS's own records are not perfectly timestamped against it.
 * Callers should size it off something meaningful (e.g. a few basal steps' worth), not a bare
 * constant — this type does not pick one for them.
 */
data class ReconciliationResult(
    val expected: InsulinExpectation,
    val pumpReportedUnits: Double,
    val toleranceUnits: Double,
) {
    init {
        require(toleranceUnits >= 0) { "negative tolerance: $toleranceUnits" }
    }

    /** Positive: the pump reports more delivered than AAPS's records expect. */
    val differenceUnits: Double get() = pumpReportedUnits - expected.totalUnits

    val withinTolerance: Boolean get() = kotlin.math.abs(differenceUnits) <= toleranceUnits
}
