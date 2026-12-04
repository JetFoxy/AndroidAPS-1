package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * P.E1 of doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md: the equil driver walks its history
 * (`EquilManager.loadEquilHistory()`, EquilManager.kt) from the last-read index to the advertised
 * newest, up to 20 records per call — the Lumipod port never did, reading exactly ONE record per
 * status poll at a stuck pod-state index, which is why occlusion (and every other pump event
 * between polls) never reached `decodeHistory`.
 *
 * The planner is the pure heart of that walk; the plugin feeds each returned index through one
 * `CmdHistoryGet` and advances the pointer on success.
 */
class LumipodHistoryWalkTest {

    @Test
    fun `nothing new reads nothing`() {
        assertEquals(emptyList<Int>(), LumipodHistoryWalk.indicesToRead(lastRead = 100, newest = 100))
    }

    @Test
    fun `a null newest reads nothing - no advertisement has been seen yet`() {
        assertEquals(emptyList<Int>(), LumipodHistoryWalk.indicesToRead(lastRead = 1, newest = null))
    }

    @Test
    fun `newest of zero or less reads nothing - the pump counts from one`() {
        assertEquals(emptyList<Int>(), LumipodHistoryWalk.indicesToRead(lastRead = 5, newest = 0))
        assertEquals(emptyList<Int>(), LumipodHistoryWalk.indicesToRead(lastRead = 5, newest = -1))
    }

    @Test
    fun `a null last-read seeds the pointer with just the newest record`() {
        assertEquals(listOf(42), LumipodHistoryWalk.indicesToRead(lastRead = null, newest = 42))
    }

    @Test
    fun `a backlog reads oldest first through the newest inclusive`() {
        assertEquals(listOf(11, 12, 13), LumipodHistoryWalk.indicesToRead(lastRead = 10, newest = 13))
    }

    @Test
    fun `the walk wraps past 2000 like equil's does`() {
        assertEquals(listOf(1999, 2000, 1, 2), LumipodHistoryWalk.indicesToRead(lastRead = 1998, newest = 2))
    }

    @Test
    fun `a backlog longer than the per-poll limit is bounded, oldest first`() {
        assertEquals(listOf(11, 12, 13, 14, 15), LumipodHistoryWalk.indicesToRead(lastRead = 10, newest = 30, limit = 5))
    }

    @Test
    fun `a bounded walk resumes from where it stopped`() {
        // Second poll after the bounded one above: last-read now 15, newest still 30.
        assertEquals(listOf(16, 17, 18, 19, 20), LumipodHistoryWalk.indicesToRead(lastRead = 15, newest = 30, limit = 5))
    }

    @Test
    fun `the default per-poll limit matches equil's twenty`() {
        assertEquals(20, LumipodHistoryWalk.MAX_PER_POLL)
    }
}
