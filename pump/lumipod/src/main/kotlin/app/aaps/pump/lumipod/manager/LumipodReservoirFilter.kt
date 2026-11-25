package app.aaps.pump.lumipod.manager

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.lumipod.keys.LumipodIntKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Plausibility filter sitting between `EquilManager.decodeData`'s BLE-advertisement reservoir
 * sample and whatever [app.aaps.pump.lumipod.LumipodPumpPlugin] publishes as the live reservoir
 * (PLAN O.3.2, `doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md`).
 *
 * O.3.1 made the advertisement the live source, and it is fresh by construction -- but it is also
 * *noisy*, and nothing filtered it before this. Measured on hardware 2026-08-30, with the operator
 * confirming the pod was nearly empty:
 *
 * ```
 * value   samples
 *    36      9     <- true
 *    37      6     <- true
 *   154      6     <- wrong
 *     0      2     <- wrong
 * ```
 *
 * About a third of the samples were physically impossible -- `154` was not a one-off glitch, and
 * the timeline proves it: `currentInsulin` went 154 -> 37 in 90 s with nothing delivered in
 * between (a `SET MODE` command delivers nothing), while the very next real bolus (1.0 U) moved it
 * a plausible 37 -> 36. A reader who glances at the screen during a bad sample draws the *opposite*
 * conclusion about how much insulin is left in the pod -- a safety-relevant display defect, not
 * cosmetics.
 *
 * This class holds three plausibility rules and nothing else -- no smoothing, no averaging. A
 * wrong-but-smooth number is worse than a stale-but-true one for a safety readout, so a rejected
 * sample never moves the published value; the last trustworthy reading is held instead:
 *
 *  - **Zero means "no reading", not "empty".** It is never accepted, so it is never published.
 *    This is also what finally closes PLAN N.3: the zero window that made `deliverBolus` reject
 *    with "not enough insulin" in the minutes after a fill disappears here, rather than needing its
 *    own guard (O.3.1's claim to have closed N.3 by removing `CmdHistoryGet`'s write was wrong --
 *    the advertisement produces zeros too, and the observed window got *longer*, not shorter).
 *  - **The reservoir cannot increase except during a fill.** A sample above the last accepted value
 *    is rejected unless the caller says a fill is in progress.
 *  - **It cannot drop faster than the pump can physically deliver.** The bound is the fastest bolus
 *    rate the driver can command ([LumipodIntKey.BolusSpeed]'s max, 15 U/min) -- basal delivery is
 *    far slower and is already inside that ceiling, so one bound covers both, plus a 1 U margin for
 *    the wire reading's whole-unit rounding.
 *
 * Every rejection is logged with the value and the reason (never silently swallowed) so the noise
 * this class is built to hide from the UI stays visible in the logs.
 *
 * Deliberately does not know what a "fill" is -- the caller passes `fillInProgress`, backed by
 * [app.aaps.pump.lumipod.LumipodPumpPlugin]'s `connectionHeldForFill`, which PLAN O.2 already
 * reduced to exactly this policy meaning (true only while the fill screen holds the connection).
 *
 * Deliberately does not touch `pump/equil` at all: [EquilManager][app.aaps.pump.equil.manager.EquilManager]
 * is a `@Singleton` shared with the equil driver, and this filter has no reason to change what that
 * module writes -- it only decides what `pump/lumipod` reads back out.
 */
@SingleIn(AppScope::class)
class LumipodReservoirFilter @Inject constructor(private val aapsLogger: AAPSLogger) {

    @Volatile private var lastAccepted: Int? = null
    @Volatile private var lastAcceptedAtMs: Long = 0L

    /**
     * The last plausible reservoir reading, in units, or `null` if no plausible sample has ever
     * arrived. Callers MUST treat `null` as "no reading yet" and never substitute it for "empty" --
     * that substitution is exactly the PLAN N.3 defect this class exists to close.
     */
    val currentValue: Int? get() = lastAccepted

    /**
     * The accepted value only while it is still recent enough to trust for a dosing decision.
     * HW 2026-11-25: zero samples are rejected by design, so an actually empty pod kept the last
     * non-zero value (290 U) and a 15 U bolus passed the reservoir gate. Dosing must not use an
     * arbitrarily old reading; the UI keeps [currentValue] as before.
     */
    fun freshValue(nowMs: Long = System.currentTimeMillis()): Int? {
        val value = lastAccepted ?: return null
        return if (nowMs - lastAcceptedAtMs > STALE_AFTER_MS) null else value
    }

    /**
     * Evaluates one raw advertisement sample and returns the value a caller should publish: [raw]
     * itself if it passes all three plausibility rules, or the previously accepted value (which may
     * still be `null`, meaning "no reading yet") if it does not.
     *
     * @param raw the reservoir in units, already decoded via [LumipodStatusCodec.decodeReservoir] --
     *   NOT `equilState.currentInsulin` directly, which is missing this value's 9th bit.
     * @param fillInProgress true only while the fill screen holds the connection -- the one window
     *   in which the reservoir legitimately rises.
     * @param nowMs wall-clock time of this sample; defaults to [System.currentTimeMillis] and is
     *   only a parameter so tests can control elapsed time without sleeping.
     */
    fun evaluate(raw: Int, fillInProgress: Boolean, nowMs: Long = System.currentTimeMillis()): Int? {
        if (raw == 0) {
            reject(raw, "zero reading -- treated as no data, not empty")
            return lastAccepted
        }
        val previous = lastAccepted
        if (previous != null) {
            if (raw > previous && !fillInProgress) {
                reject(raw, "increase from $previous U outside a fill")
                return previous
            }
            if (raw < previous) {
                val elapsedMs = (nowMs - lastAcceptedAtMs).coerceAtLeast(0L)
                val maxPlausibleDrop = maxDeliverable(elapsedMs)
                val drop = previous - raw
                if (drop > maxPlausibleDrop) {
                    reject(
                        raw,
                        "drop of $drop U in ${elapsedMs}ms exceeds the max the pump could physically " +
                            "deliver (${"%.1f".format(maxPlausibleDrop)} U)"
                    )
                    return previous
                }
            }
        }
        lastAccepted = raw
        lastAcceptedAtMs = nowMs
        return raw
    }

    /**
     * Clears the accepted baseline. Must be called on a full pod reset ([forceRecover] in
     * [app.aaps.pump.lumipod.LumipodPumpPlugin]) so a new pod's first real reading is never
     * compared against a previous pod's stale accepted value.
     */
    fun reset() {
        lastAccepted = null
        lastAcceptedAtMs = 0L
    }

    private fun reject(raw: Int, reason: String) {
        aapsLogger.warn(
            LTag.PUMPCOMM,
            "Lumipod reservoir sample rejected: value=$raw reason=\"$reason\" lastAccepted=$lastAccepted"
        )
    }

    companion object {

        /** How long the last accepted reservoir reading stays valid for a dosing decision. */
        const val STALE_AFTER_MS: Long = 180_000L

        // LumipodIntKey.BolusSpeed.max is 150 (tenths of U/min, PLAN M.3/M.5) -- the fastest rate
        // this driver can command. Basal delivery is far slower and already inside that ceiling, so
        // it is a safe single bound for "physically possible" reservoir drop without needing to
        // separately model basal.
        private val MAX_DELIVERY_RATE_U_PER_MIN: Double = LumipodIntKey.BolusSpeed.max / 10.0

        // The wire reading is a whole unit; this covers a same-instant duplicate or a rounding-edge
        // gap so a real 1 U change reported back-to-back is never rejected.
        private const val MARGIN_UNITS = 1.0

        private fun maxDeliverable(elapsedMs: Long): Double =
            elapsedMs / 60_000.0 * MAX_DELIVERY_RATE_U_PER_MIN + MARGIN_UNITS
    }
}
