package app.aaps.pump.lumipod.ui.fill

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Regression guard for Plan I.1.
 *
 * `MAX_SENDS` / `MAX_HOLD_MS` are runaway-motor backstops, not the intended stop condition, and
 * they were originally set (160 sends / 45 s) without checking them against a real fill. Counting
 * `02 07 78` pulses in the reference captures of the OFFICIAL app performing one COMPLETE fill:
 *
 *     captures/official_fill_260811_110101.log   164 pulses
 *     captures/official_drop_260811_112431.log   174 pulses
 *
 * i.e. ~55 s of continuous holding at the measured ~3.2 Hz. Anything at or below those numbers
 * makes a complete fill impossible — the 2026-08-11 hardware pass died on "limit reached" at the
 * 161st pulse. These assertions exist so a later "cleanup" cannot silently lower the caps back
 * under the observed physical requirement.
 */
class LumipodFillCapsTest {

    @Test
    fun `send cap clears the pulse count a complete fill needs`() {
        assertTrue(
            LumipodFillFragment.MAX_SENDS >= OBSERVED_PULSES_FOR_COMPLETE_FILL,
            "MAX_SENDS=${LumipodFillFragment.MAX_SENDS} is below the $OBSERVED_PULSES_FOR_COMPLETE_FILL pulses" +
                " a complete fill was observed to need; a fill can never finish"
        )
    }

    @Test
    fun `hold cap clears the time a complete fill needs`() {
        assertTrue(
            LumipodFillFragment.MAX_HOLD_MS >= OBSERVED_HOLD_MS_FOR_COMPLETE_FILL,
            "MAX_HOLD_MS=${LumipodFillFragment.MAX_HOLD_MS} is below the ${OBSERVED_HOLD_MS_FOR_COMPLETE_FILL}ms" +
                " a complete fill was observed to need; a single hold can never finish a fill"
        )
    }

    companion object {

        /** Worst case of the two reference captures (official_drop_260811_112431.log). */
        private const val OBSERVED_PULSES_FOR_COMPLETE_FILL = 174

        /** 174 pulses at the measured ~3.2 Hz. */
        private const val OBSERVED_HOLD_MS_FOR_COMPLETE_FILL = 55_000L
    }
}
