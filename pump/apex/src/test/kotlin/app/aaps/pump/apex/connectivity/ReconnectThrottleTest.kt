package app.aaps.pump.apex.connectivity

import app.aaps.shared.tests.TestBase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReconnectThrottleTest : TestBase() {

    @Test
    fun `first attempt proceeds immediately`() {
        assertEquals(0L, ReconnectThrottle().gate(1_000L))
    }

    @Test
    fun `duplicate call while an attempt is in flight returns the duplicate wait`() {
        val throttle = ReconnectThrottle()
        assertEquals(0L, throttle.gate(1_000L))
        assertEquals(2_000L, throttle.gate(1_100L))
        // peekWait is read-only: repeated peeks neither consume nor mutate anything
        assertEquals(2_000L, throttle.peekWait(1_100L))
        assertEquals(2_000L, throttle.peekWait(1_100L))
    }

    @Test
    fun `failed attempt backs off by the base interval`() {
        val throttle = ReconnectThrottle()
        assertEquals(0L, throttle.gate(1_000L))
        throttle.markAttemptFailed(3_000L)
        assertEquals(1_000L, throttle.gate(4_000L)) // nextAllowed = 5s
        assertEquals(0L, throttle.gate(5_000L))
    }

    @Test
    fun `consecutive failures escalate exponentially up to the cap`() {
        val throttle = ReconnectThrottle()
        var now = 0L
        // 2s doubling, capped at 120s (6 doublings), matching the beta spawnLoop constants
        val expected = longArrayOf(2_000, 4_000, 8_000, 16_000, 32_000, 64_000, 120_000, 120_000)
        for (round in expected.indices) {
            assertEquals(0L, throttle.gate(now), "round $round should proceed")
            throttle.markAttemptFailed(now + 500)
            now += 500
            assertEquals(expected[round], throttle.gate(now), "backoff after failure ${round + 1}")
            now += expected[round]
        }
    }

    @Test
    fun `a successful connection clears the failure history`() {
        val throttle = ReconnectThrottle()
        assertEquals(0L, throttle.gate(0L))
        throttle.markAttemptFailed(1_000L)
        throttle.markConnected(2_000L)
        assertEquals(0L, throttle.peekWait(2_100L))
        assertEquals(0L, throttle.gate(2_100L))
    }

    @Test
    fun `an attempt older than the ttl is reaped and counted as failed`() {
        val throttle = ReconnectThrottle()
        assertEquals(0L, throttle.gate(0L))
        // no disconnect callback ever arrives; TTL = 30s, first failure backs off 2s
        assertEquals(2_000L, throttle.gate(31_000L))
        assertEquals(0L, throttle.gate(33_000L))
    }

    @Test
    fun `manual reset forgives the pending backoff`() {
        val throttle = ReconnectThrottle()
        assertEquals(0L, throttle.gate(0L))
        throttle.markAttemptFailed(1_000L)
        throttle.reset()
        assertEquals(0L, throttle.peekWait(1_100L))
    }

    @Test
    fun `the disconnect callback of a manually-closed link does not count as a failure`() {
        val throttle = ReconnectThrottle()
        assertEquals(0L, throttle.gate(0L))
        throttle.reset() // disconnect(manual) path
        throttle.markAttemptFailed(1_100L) // late onDisconnect from the manual close
        assertEquals(0L, throttle.peekWait(1_200L))
    }
}
