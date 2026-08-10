package app.aaps.pump.apex

import app.aaps.pump.apex.connectivity.commands.device.GetValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class ApexDataFreshnessTest {
    private val freshness = ApexDataFreshness(mock())
    private val value = GetValue.Value.Fill

    @Test
    fun `tracks attempts failures and recovery`() {
        freshness.onAttempt(value)
        freshness.onFailure(value)
        freshness.onFailure(value)
        assertEquals(2, freshness.get(value)?.consecutiveFailures)
        assertEquals(2, freshness.get(value)?.totalFailures)

        freshness.onSuccess(value)
        assertEquals(0, freshness.get(value)?.consecutiveFailures)
        assertEquals(1, freshness.get(value)?.totalSuccesses)
    }

    @Test
    fun `never successful has no age and empty result is represented by success`() {
        assertNull(freshness.get(value)?.ageMs(1000))
        freshness.onSuccess(value)
        assertEquals(0, freshness.get(value)?.consecutiveFailures)
    }

    @Test
    fun `link down does not count as failure`() {
        freshness.onSkippedLinkDown(value)
        assertEquals(0, freshness.get(value)?.consecutiveFailures)
        assertEquals(0, freshness.get(value)?.totalFailures)
    }

    @Test
    fun `availability can be changed`() {
        freshness.markAvailability(value, ApexDataFreshness.Availability.Disabled)
        assertEquals(ApexDataFreshness.Availability.Disabled, freshness.get(value)?.availability)
        freshness.markAvailability(value, ApexDataFreshness.Availability.Polled)
        assertEquals(ApexDataFreshness.Availability.Polled, freshness.get(value)?.availability)
    }
}
