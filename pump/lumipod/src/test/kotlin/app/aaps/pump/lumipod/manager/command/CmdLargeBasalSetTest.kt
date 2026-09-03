package app.aaps.pump.lumipod.manager.command

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * Ground-truth rows below were captured by emulating the real native
 * PumpController::setBolusProfile (libblecomm-lib.so, official Lumipod app) under unicorn ARM64
 * emulation - not derived from [CmdLargeBasalSet.computeBolusFields] itself. Each row is an
 * independent check that the Kotlin port reproduces the exact firmware integer arithmetic,
 * fixed at bigRate=0.5 (see companion object kdoc for why that constant was chosen).
 */
class CmdLargeBasalSetTest {

    @ParameterizedTest
    @CsvSource(
        "0.0,   0, 0",
        "0.05,  8, 2",
        "0.1,   16, 4",
        "0.25,  40, 10",
        "0.5,   80, 20",
        "0.75,  120, 30",
        "1.0,   160, 40",
        "1.5,   240, 60",
        "2.0,   320, 80",
        "2.55,  408, 102",
        "3.33,  536, 134",
        "5.0,   800, 200",
        "8.0,   1280, 320",
        "10.0,  1600, 400",
    )
    fun `computeBolusFields matches native firmware output for simple bolus`(dose: Double, expectedStep: Int, expectedStepTime: Int) {
        val fields = CmdLargeBasalSet.computeBolusFields(dose)
        assertArrayEquals(intArrayOf(expectedStep, expectedStepTime, 0, 0), fields)
    }

    @Test
    fun `computeBolusFields matches native firmware output for extended (dual-wave) bolus`() {
        assertArrayEquals(intArrayOf(64, 16, 96, 0), CmdLargeBasalSet.computeBolusFields(1.0, 0.6, 0))
        assertArrayEquals(intArrayOf(96, 24, 64, 1800), CmdLargeBasalSet.computeBolusFields(1.0, 0.4, 1800))
        assertArrayEquals(intArrayOf(160, 40, 160, 3600), CmdLargeBasalSet.computeBolusFields(2.0, 1.0, 3600))
        assertArrayEquals(intArrayOf(400, 100, 400, 0), CmdLargeBasalSet.computeBolusFields(5.0, 2.5, 0))
    }

    /**
     * PLAN M.3: `f2 = insulin_U * 60 / rate_U_per_min`, in seconds. Both rows are measured directly
     * on hardware -- a 2.0 U bolus at the pump's own "3" and "15" U/min settings -- not derived.
     */
    @Test
    fun `computeDurationSeconds matches hardware measurements at 3 and 15 U min`() {
        assertEquals(40, CmdLargeBasalSet.computeDurationSeconds(2.0, 3.0), "2.0 U at 3 U/min measured 40 s on hardware")
        assertEquals(8, CmdLargeBasalSet.computeDurationSeconds(2.0, 15.0), "2.0 U at 15 U/min measured 8 s on hardware")
    }

    /** 1.5 U/min is DERIVED (fits the captured (2,1) `01 0a` payload and the formula), not timed. */
    @Test
    fun `computeDurationSeconds at the derived 1_5 U min rate`() {
        assertEquals(80, CmdLargeBasalSet.computeDurationSeconds(2.0, 1.5))
    }
}
