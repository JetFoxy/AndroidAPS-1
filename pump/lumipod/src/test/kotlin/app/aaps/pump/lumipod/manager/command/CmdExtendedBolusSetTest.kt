package app.aaps.pump.lumipod.manager.command

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * Ground-truth rows captured by emulating the real native PumpController::setBolusProfile
 * (libblecomm-lib.so) with numBolus == extraAmount, the encoding confirmed (via the same
 * emulator) to represent a 100%-extended bolus with no immediate portion - unlike pump/equil's
 * own CmdExtendedBolusSet, which passes numBolus=0 and produces an all-zero extended-steps
 * field (silently delivers nothing) per the real function.
 */
class CmdExtendedBolusSetTest {

    @ParameterizedTest
    @CsvSource(
        "0.5,   900,  80",
        "1.0,   1800, 160",
        "2.5,   3600, 400",
    )
    fun `computeBolusFields with numBolus equal to extraAmount encodes an extended-only bolus`(
        insulin: Double,
        durationSeconds: Int,
        expectedExtendedSteps: Int
    ) {
        val fields = CmdLargeBasalSet.computeBolusFields(insulin, insulin, durationSeconds)
        assertEquals(0, fields[0], "immediate steps must be 0 for an extended-only bolus")
        assertEquals(expectedExtendedSteps, fields[2])
        assertEquals(durationSeconds, fields[3])
    }
}
