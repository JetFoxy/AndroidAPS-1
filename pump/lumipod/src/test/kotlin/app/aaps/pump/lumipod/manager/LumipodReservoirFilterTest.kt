package app.aaps.pump.lumipod.manager

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.shared.tests.TestBase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

/**
 * PLAN O.3.2 (`doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md`): the BLE-advertisement reservoir
 * sample that `EquilManager.decodeData` writes into `equilState.currentInsulin` is fresh (O.3.1)
 * but noisy. Measured on hardware 2026-08-30 on a nearly-empty pod: of 23 samples, 6 read `154`
 * and 2 read `0`, against 15 correct readings of 36/37 -- with a timeline proving the `154` was
 * physically impossible (`154 -> 37` in 90 s with nothing delivered in between, while the next real
 * 1 U bolus moved it a plausible `37 -> 36`). These tests are the O.3.2 acceptance test for the
 * filter that sits between that raw sample and whatever the driver publishes.
 */
class LumipodReservoirFilterTest : TestBase() {

    private fun filter() = LumipodReservoirFilter(aapsLogger)

    @Test
    fun `zero is rejected and never becomes the published value`() {
        val filter = filter()

        val result = filter.evaluate(raw = 0, fillInProgress = false)

        assertNull(result, "zero must never be published as a reading")
        assertNull(filter.currentValue)
    }

    @Test
    fun `zero after a real reading holds the last accepted value instead of dropping to zero`() {
        val filter = filter()
        filter.evaluate(raw = 37, fillInProgress = false, nowMs = 0L)

        val result = filter.evaluate(raw = 0, fillInProgress = false, nowMs = 1_000L)

        assertEquals(37, result, "a zero sample must not overwrite a good prior reading")
        assertEquals(37, filter.currentValue)
    }

    @Test
    fun `an increase outside a fill is rejected`() {
        val filter = filter()
        filter.evaluate(raw = 37, fillInProgress = false, nowMs = 0L)

        // Hardware evidence: currentInsulin jumped 37 -> 154 with no fill in progress and nothing
        // that could have added insulin to the pod.
        val result = filter.evaluate(raw = 154, fillInProgress = false, nowMs = 1_000L)

        assertEquals(37, result, "an increase with no fill in progress must be rejected")
        assertEquals(37, filter.currentValue)
    }

    @Test
    fun `an increase during a fill is accepted`() {
        val filter = filter()
        filter.evaluate(raw = 10, fillInProgress = true, nowMs = 0L)

        val result = filter.evaluate(raw = 45, fillInProgress = true, nowMs = 5_000L)

        assertEquals(45, result, "the reservoir legitimately rises while a fill is in progress")
        assertEquals(45, filter.currentValue)
    }

    @Test
    fun `an implausible decrease is rejected`() {
        val filter = filter()
        filter.evaluate(raw = 154, fillInProgress = false, nowMs = 0L)

        // Hardware timeline: 154 -> 37 in 90 s with only a SET MODE command (delivers nothing) in
        // between. Even at the fastest bolus rate (15 U/min) the pump could deliver at most
        // 1.5 * 15 = 22.5 U in 90 s -- nowhere near the 117 U drop this sample implies.
        val result = filter.evaluate(raw = 37, fillInProgress = false, nowMs = 90_000L)

        assertEquals(154, result, "a drop far beyond what the pump could physically deliver must be rejected")
        assertEquals(154, filter.currentValue)
    }

    @Test
    fun `a plausible decrease from a real bolus is accepted`() {
        val filter = filter()
        filter.evaluate(raw = 37, fillInProgress = false, nowMs = 0L)

        // Hardware evidence: a 1.0 U bolus moved currentInsulin 37 -> 36, ~32 s after the prior
        // accepted sample.
        val result = filter.evaluate(raw = 36, fillInProgress = false, nowMs = 32_000L)

        assertEquals(36, result, "a decrease within the pump's deliverable rate must be accepted")
        assertEquals(36, filter.currentValue)
    }

    @Test
    fun `the first-ever sample becomes the baseline with no prior value to compare against`() {
        val filter = filter()

        val result = filter.evaluate(raw = 90, fillInProgress = false, nowMs = 0L)

        assertEquals(90, result)
        assertEquals(90, filter.currentValue)
    }

    @Test
    fun `reset clears the baseline so a new pod is not compared against the old one's value`() {
        val filter = filter()
        filter.evaluate(raw = 5, fillInProgress = false, nowMs = 0L)

        filter.reset()

        assertNull(filter.currentValue, "reset must clear the accepted baseline")
        // A fresh pod's first real reading, however different from the old pod's last value, must
        // be accepted as the new baseline rather than rejected as an implausible jump.
        val result = filter.evaluate(raw = 200, fillInProgress = false, nowMs = 1_000L)
        assertEquals(200, result)
    }

    @Test
    fun `freshValue expires an accepted reading that has had no plausible sample for too long`() {
        val filter = filter()
        filter.evaluate(raw = 37, fillInProgress = false, nowMs = 0L)

        assertEquals(37, filter.freshValue(nowMs = LumipodReservoirFilter.STALE_AFTER_MS))
        assertNull(filter.freshValue(nowMs = LumipodReservoirFilter.STALE_AFTER_MS + 1))
    }

    @Test
    fun `freshValue keeps a reading refreshed by a plausible sample`() {
        val filter = filter()
        filter.evaluate(raw = 37, fillInProgress = false, nowMs = 0L)
        filter.evaluate(raw = 36, fillInProgress = false, nowMs = 60_000L)

        assertEquals(36, filter.freshValue(nowMs = 60_000L + LumipodReservoirFilter.STALE_AFTER_MS))
    }

    @Test
    fun `rejected samples are logged with the value and the reason`() {
        val logger: AAPSLogger = mock()
        val filter = LumipodReservoirFilter(logger)
        filter.evaluate(raw = 37, fillInProgress = false, nowMs = 0L)

        filter.evaluate(raw = 154, fillInProgress = false, nowMs = 1_000L)

        verify(logger).warn(
            eq(LTag.PUMPCOMM),
            org.mockito.kotlin.check<String> { message ->
                assert(message.contains("154")) { "rejection log must include the rejected value: $message" }
                assert(message.contains("outside a fill")) { "rejection log must include the reason: $message" }
            }
        )
    }

    @Test
    fun `an accepted sample does not log a rejection`() {
        val logger: AAPSLogger = mock()
        val filter = LumipodReservoirFilter(logger)

        filter.evaluate(raw = 37, fillInProgress = false, nowMs = 0L)

        verify(logger, org.mockito.kotlin.never()).warn(any(), any<String>())
    }
}
