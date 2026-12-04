package app.aaps.pump.lumipod.manager.command

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * Ground-truth pairs below were captured by emulating the real native
 * PumpController::setTemporaryProfile (libblecomm-lib.so, official Lumipod app) under unicorn
 * ARM64 emulation - not derived from [CmdTempBasalSet.computeStep] itself. Each row is an
 * independent check that the Kotlin port reproduces the exact firmware integer arithmetic.
 */
class CmdTempBasalSetTest {

    @ParameterizedTest
    @CsvSource(
        "0.0,   0,    0",
        "0.0,   3600, 0",
        "0.05,  1800, 4",
        "0.05,  3600, 8",
        "0.05,  7200, 16",
        "0.1,   60,   1",
        "0.1,   1800, 8",
        "0.1,   3600, 16",
        "0.1,   7200, 32",
        "0.5,   30,   1",
        "0.5,   60,   2",
        "0.5,   1800, 40",
        "0.5,   3600, 80",
        "0.5,   7200, 160",
        "1.0,   30,   2",
        "1.0,   60,   3",
        "1.0,   1800, 80",
        "1.0,   3600, 160",
        "1.0,   7200, 320",
        "1.5,   3600, 240",
        "2.0,   3600, 320",
        "2.55,  3600, 408",
        "3.0,   3600, 480",
    )
    fun `computeStep matches native firmware output`(rate: Double, durationSeconds: Int, expectedStep: Int) {
        assertEquals(expectedStep, CmdTempBasalSet.computeStep(rate, durationSeconds))
    }
}
