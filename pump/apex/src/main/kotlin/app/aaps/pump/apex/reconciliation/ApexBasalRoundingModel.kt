package app.aaps.pump.apex.reconciliation

import app.aaps.core.data.pump.defs.DoseStepSize
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.objects.extensions.convertedToAbsolute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.joda.time.DateTime
import kotlin.math.ceil

private const val WINDOW_MS = 30 * 60_000L
private const val HOUR_MS = 60 * 60_000L

/**
 * The pump's own basal rounding surplus — a known firmware behaviour, not a driver bug — that
 * [ApexReconciliation] must add to its expectation so a day running meaningful time above 2 U/h
 * doesn't look like a disagreement every single day.
 *
 * Confirmed from real BLE captures (2026-10-07, see memory `apex_basal_delivery_step_sizes_oct07`):
 * the pump resets its delivery schedule at every local `:00`/`:30` and, within each such 30-minute
 * window, delivers `ceil(windowMs / periodMs)` pulses of [DoseStepSize.Apex]'s step for the active
 * rate rather than the exact (possibly fractional) pulse count — rounding UP, never down, with no
 * remainder carried to the next window. At the confirmed 2.05 U/h (step 0.1 U, period ≈175.6s) that
 * is 11 pulses instead of the exact 10.25, i.e. +0.075 U (+7.3%) per window, every window, for as
 * long as the rate stays in that tier.
 *
 * At ≤1 U/h (step 0.025 U) a *separate*, confirmed carry-forward mechanism keeps the long-run
 * average exact (alternating 6/7 pulses per window average to the fractional 6.5) — modeled here as
 * zero surplus, not approximated, because approximating it would invent a discrepancy where real
 * hardware has none. The 1-2 U/h tier's behaviour (step 0.05 U) is **unconfirmed** — pending a
 * field capture, see the memory above — and is deliberately also treated as zero surplus rather
 * than guessed: an unconfirmed correction could turn a correct pump into a false mismatch just as
 * easily as it fixes a real one.
 */
@SingleIn(AppScope::class)
class ApexBasalRoundingModel @Inject constructor(
    private val profileFunction: ProfileFunction,
    private val processedTbrEbData: ProcessedTbrEbData,
) {
    /**
     * @return the known systematic over-delivery, in units, from [from] to [to] — zero if no
     * 30-minute window in the interval ran above 2 U/h, or if a window's rate can't be determined
     * (no active profile; treated as "nothing known to add", not as an error — [ApexReconciliation]
     * already fails the whole comparison via [app.aaps.core.interfaces.stats.TddCalculator] when
     * AAPS's own records don't cover the interval, so this model doesn't need to duplicate that).
     */
    suspend fun expectedRoundingSurplus(from: Long, to: Long): Double {
        if (to <= from) return 0.0
        var windowStart = alignToHalfHour(from)
        val temporaryBasals = processedTbrEbData.getTempBasalsIncludingConvertedExtended(windowStart, to)
        var surplus = 0.0
        while (windowStart < to) {
            surplus += windowSurplus(windowStart, temporaryBasals)
            windowStart += WINDOW_MS
        }
        return surplus
    }

    /**
     * The rate is read once, at the window's own start, and held constant for the whole window —
     * the same simplification [app.aaps.implementation.stats.TddCalculatorImpl] avoids by sampling
     * every 5 minutes, deliberately not followed here: unlike that calculator's exact arithmetic,
     * this model exists to match the pump's own 30-minute-aligned schedule, and a rate change mid-
     * window (a TBR starting off that boundary) is already rare enough, and this correction term
     * small enough next to [ApexService.RECONCILIATION_TOLERANCE_UNITS], that modeling the pump's
     * own per-pulse re-evaluation mid-window is not worth the complexity it would add here.
     */
    private suspend fun windowSurplus(windowStart: Long, temporaryBasals: ProcessedTbrEbData.TempBasalsInRange): Double {
        val profile = profileFunction.getProfile(windowStart) ?: return 0.0
        val rate = temporaryBasals.at(windowStart)?.convertedToAbsolute(windowStart, profile) ?: profile.getBasal(windowStart)
        if (rate <= 0.0) return 0.0

        val step = DoseStepSize.Apex.getStepSizeForAmount(rate)
        if (step != CONFIRMED_ROUNDING_STEP) return 0.0 // only the >2 U/h tier's rounding is confirmed

        val periodMs = HOUR_MS * step / rate
        val pulses = ceil(WINDOW_MS / periodMs)
        val roundedUnits = pulses * step
        val exactUnits = rate / 60.0 * (WINDOW_MS / 60_000.0)
        return (roundedUnits - exactUnits).coerceAtLeast(0.0)
    }

    /**
     * The pump's boundary is local wall-clock `:00`/`:30` (it is set via `syncDateTime` in local
     * time), not `epoch millis % WINDOW_MS` — those disagree in any zone whose UTC offset isn't a
     * multiple of 30 minutes (e.g. UTC+5:45, UTC+4:30).
     */
    private fun alignToHalfHour(t: Long): Long {
        val dt = DateTime(t)
        val minuteBucket = (dt.minuteOfHour / 30) * 30
        return dt.withTime(dt.hourOfDay, minuteBucket, 0, 0).millis
    }

    companion object {
        private const val CONFIRMED_ROUNDING_STEP = 0.1
    }
}
