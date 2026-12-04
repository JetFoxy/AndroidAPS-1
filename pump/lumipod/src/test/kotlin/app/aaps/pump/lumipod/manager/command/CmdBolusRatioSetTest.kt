package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * PLAN M.3: the pump's `01 0a` bolus-rate field is `(field1, field2)` with
 * `rate U/min = 3 * field2 / field1`. Three payloads were ever captured on hardware / in the
 * official app -- (1,1) for 3 U/min, (1,5) for 15 U/min, and (2,1) for 1.5 U/min -- and
 * [LumipodIntKey.BolusSpeed] only ever offers those three rates (stored as U/min x 10: 30/150/15).
 */
class CmdBolusRatioSetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    @Test
    fun `buildPayload emits (1,1) for 3 U min`() {
        val cmd = CmdBolusRatioSet(30, aapsLogger, preferences, equilManager, operationalState)

        assertArrayEquals(byteArrayOf(0x01, 0x0a, 0x01, 0x00, 0x01, 0x00), cmd.buildPayload())
    }

    @Test
    fun `buildPayload emits (1,5) for 15 U min`() {
        val cmd = CmdBolusRatioSet(150, aapsLogger, preferences, equilManager, operationalState)

        assertArrayEquals(byteArrayOf(0x01, 0x0a, 0x01, 0x00, 0x05, 0x00), cmd.buildPayload())
    }

    /** 1.5 U/min is DERIVED from the (2,1) payload and the formula, not independently timed. */
    @Test
    fun `buildPayload emits (2,1) for the derived 1_5 U min rate`() {
        val cmd = CmdBolusRatioSet(15, aapsLogger, preferences, equilManager, operationalState)

        assertArrayEquals(byteArrayOf(0x01, 0x0a, 0x02, 0x00, 0x01, 0x00), cmd.buildPayload())
    }

    @Test
    fun `fieldsFor satisfies rate = 3 times field2 over field1 at all three offered rates`() {
        val (f1_3, f2_3) = CmdBolusRatioSet.fieldsFor(30)
        val (f1_15, f2_15) = CmdBolusRatioSet.fieldsFor(150)
        val (f1_1_5, f2_1_5) = CmdBolusRatioSet.fieldsFor(15)

        assert3TimesRatio(3.0, f1_3, f2_3)
        assert3TimesRatio(15.0, f1_15, f2_15)
        assert3TimesRatio(1.5, f1_1_5, f2_1_5)
    }

    private fun assert3TimesRatio(expectedRate: Double, field1: Int, field2: Int) {
        val actual = 3.0 * field2 / field1
        assertEquals(expectedRate, actual, 1e-9)
    }
}
