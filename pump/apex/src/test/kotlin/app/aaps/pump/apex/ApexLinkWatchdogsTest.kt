package app.aaps.pump.apex

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ApexLinkWatchdogsTest {

    private val silenceMs = 6 * 60_000L
    private val unreachableMs = 120_000L

    private class Counts {
        var silence = 0
        var unreachable = 0
    }

    private fun TestScope.watchdogs(counts: Counts) = ApexLinkWatchdogs(
        scope = this,
        heartbeatSilenceMs = silenceMs,
        unreachableAfterMs = unreachableMs,
        onHeartbeatSilence = { counts.silence++ },
        onUnreachable = { counts.unreachable++ },
    )

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `link lost after a heartbeat still raises unreachable`() = runTest {
        val counts = Counts()
        val w = watchdogs(counts)

        w.onHeartbeat()
        w.onLinkLost()
        advance(unreachableMs)

        assertEquals(1, counts.unreachable)
        w.reset()
    }

    @Test
    fun `link lost cancels the heartbeat silence watchdog`() = runTest {
        val counts = Counts()
        val w = watchdogs(counts)

        w.onHeartbeat()
        w.onLinkLost()
        advance(silenceMs * 2)

        assertEquals(0, counts.silence)
        w.reset()
    }

    @Test
    fun `heartbeat silence fires while link stays up`() = runTest {
        val counts = Counts()
        val w = watchdogs(counts)

        w.onHeartbeat()
        advance(silenceMs)

        assertEquals(1, counts.silence)
        w.reset()
    }

    @Test
    fun `each heartbeat restarts the silence window`() = runTest {
        val counts = Counts()
        val w = watchdogs(counts)

        w.onHeartbeat()
        advance(silenceMs - 1_000)
        w.onHeartbeat()
        advance(silenceMs - 1_000)

        assertEquals(0, counts.silence)
        w.reset()
    }

    @Test
    fun `repeated link loss within one outage does not restart the unreachable timer`() = runTest {
        val counts = Counts()
        val w = watchdogs(counts)

        w.onLinkLost()
        advance(unreachableMs - 10_000)
        w.onLinkLost()
        advance(10_000)

        assertEquals(1, counts.unreachable)
        w.reset()
    }

    @Test
    fun `unreachable is raised once per outage`() = runTest {
        val counts = Counts()
        val w = watchdogs(counts)

        w.onLinkLost()
        advance(unreachableMs)
        w.onLinkLost()
        advance(unreachableMs)

        assertEquals(1, counts.unreachable)
        w.reset()
    }

    @Test
    fun `reset after reconnect cancels pending unreachable and rearms for the next outage`() = runTest {
        val counts = Counts()
        val w = watchdogs(counts)

        w.onLinkLost()
        advance(unreachableMs / 2)
        w.reset()
        advance(unreachableMs)
        assertEquals(0, counts.unreachable)

        w.onLinkLost()
        advance(unreachableMs)
        assertEquals(1, counts.unreachable)
        w.reset()
    }
}
