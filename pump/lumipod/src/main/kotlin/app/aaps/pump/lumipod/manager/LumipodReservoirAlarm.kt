package app.aaps.pump.lumipod.manager

import app.aaps.pump.lumipod.keys.LumipodIntKey

/**
 * The numeric policy behind the low-reservoir notification (PLAN P.2,
 * `doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md`). Pure and stateless on purpose — the latching
 * and the actual notification stay in [app.aaps.pump.lumipod.LumipodPumpPlugin]; only the number
 * comparison lives here, because that is the part that was wrong and the part worth testing.
 *
 * ### What was broken
 *
 * `playAlarm()` inherited equil's hardcoded bands — `6..10`, `3..5`, `<= 2` U — and never consulted
 * [LumipodIntKey.LowInsulinThreshold] at all. Measured on hardware 2026-08-30: with the pump-side
 * threshold at 35 U and the reservoir at 30 U the pod lit orange and vibrated, while AAPS stayed
 * completely silent, because 30 falls in none of those bands. The user-configurable threshold
 * existed but drove nothing on the phone (and, until PLAN P.1, nothing on the pump either).
 *
 * ### Why AAPS derives this itself instead of reading the pump's alarm
 *
 * The pump *does* publish a live alarm classifier in its BLE advertisement — `(port, level, parm)`
 * at `data[25..27]`, `(4, 1, 1)` for this condition, captured 2026-08-30 (P.0.2). But
 * `EquilManager.getEquilError` only recognises seven triples and `(4, 1, 1)` is not among them, so
 * it returns `""` and no `EventEquilAlarm` is ever sent. Teaching that shared table a Lumipod code
 * would change the equil driver's behaviour on a value never observed on real equil hardware, and
 * equil's table already misfires here in the other direction — `(4, 8, 0)` maps to "Equil auto off"
 * and raises a spurious alarm during an ordinary Lumipod fill (P.3).
 *
 * AAPS already holds both numbers this needs: the plausibility-filtered reservoir from
 * [LumipodReservoirFilter] and the threshold preference. So it does not need the pump to tell it the
 * reservoir is low, and deriving it locally keeps `pump/equil` untouched.
 */
object LumipodReservoirAlarm {

    enum class Level {

        /** Above the configured threshold — nothing to say, and any prior warning should be cleared. */
        NONE,

        /** At or below the user's configured threshold. Matches when the pump itself raises `(4,1,1)`. */
        LOW,

        /** At or below [CRITICAL_UNITS] — nearly empty regardless of how the threshold is configured. */
        CRITICAL
    }

    /**
     * Absolute floor for the urgent warning, independent of [LumipodIntKey.LowInsulinThreshold].
     *
     * The threshold is the user's *preference* about when to be told; this is the point at which the
     * reservoir is nearly empty as a matter of fact. Someone who sets the threshold to 0 to silence
     * routine warnings should still be told when there are a handful of units left, so this is
     * deliberately not derived from the threshold. 5 U is what equil used for its urgent band and is
     * kept for continuity.
     */
    const val CRITICAL_UNITS: Int = 5

    /**
     * Classifies one reservoir reading.
     *
     * @param insulinUnits the **filtered** reading ([LumipodReservoirFilter.currentValue]), never the
     *   raw advertisement sample. Callers substitute a safe high value for "no reading yet" — an
     *   unknown reservoir must never read as empty, which is the PLAN N.3 defect. The filter never
     *   accepts 0, so a genuine 0 cannot reach here either.
     * @param thresholdUnits [LumipodIntKey.LowInsulinThreshold], coerced into the key's declared
     *   range rather than trusted raw (PLAN M.5).
     */
    fun level(insulinUnits: Int, thresholdUnits: Int): Level {
        val threshold = thresholdUnits.coerceIn(LumipodIntKey.LowInsulinThreshold.min, LumipodIntKey.LowInsulinThreshold.max)
        return when {
            insulinUnits <= CRITICAL_UNITS -> Level.CRITICAL
            insulinUnits <= threshold      -> Level.LOW
            else                           -> Level.NONE
        }
    }
}
