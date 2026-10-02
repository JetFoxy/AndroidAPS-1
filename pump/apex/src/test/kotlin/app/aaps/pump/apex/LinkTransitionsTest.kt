package app.aaps.pump.apex

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class LinkTransitionsTest {

    private fun next(from: LinkState, event: LinkEvent, now: Long = 1000L) =
        LinkTransitions.next(from, event, now)

    // ---- ConnectRequested ----

    @Test
    fun `ConnectRequested starts connecting from every resting state`() {
        for (from in listOf(
            LinkState.Idle,
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue,
            LinkState.StoppedByUser
        )) {
            assertEquals(LinkState.Connecting, next(from, LinkEvent.ConnectRequested), "from $from")
        }
    }

    @Test
    fun `ConnectRequested is ignored while the radio is off`() {
        val from = LinkState.AdapterOff(wasStoppedByUser = false)
        assertSame(from, next(from, LinkEvent.ConnectRequested))
    }

    @Test
    fun `ConnectRequested is ignored while connecting handshaking or ready`() {
        val handshaking = LinkState.Handshaking(500L)
        val ready = LinkState.Ready(600L)
        assertSame(LinkState.Connecting, next(LinkState.Connecting, LinkEvent.ConnectRequested))
        assertSame(handshaking, next(handshaking, LinkEvent.ConnectRequested))
        assertSame(ready, next(ready, LinkEvent.ConnectRequested))
    }

    // ---- HandshakeStarted ----

    @Test
    fun `HandshakeStarted always enters Handshaking stamped with now`() {
        val now = 12345L
        assertEquals(LinkState.Handshaking(now), next(LinkState.Connecting, LinkEvent.HandshakeStarted, now))
        // Even from states where it "should not" happen: BLE is ground truth, the table has no guard.
        assertEquals(LinkState.Handshaking(now), next(LinkState.StoppedByUser, LinkEvent.HandshakeStarted, now))
        assertEquals(LinkState.Handshaking(now), next(LinkState.AdapterOff(true), LinkEvent.HandshakeStarted, now))
    }

    // ---- HandshakeSucceeded ----

    @Test
    fun `HandshakeSucceeded turns Handshaking into Ready`() {
        val now = 4242L
        assertEquals(LinkState.Ready(now), next(LinkState.Handshaking(1L), LinkEvent.HandshakeSucceeded, now))
    }

    @Test
    fun `HandshakeSucceeded outside Handshaking changes nothing`() {
        for (from in listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue,
            LinkState.StoppedByUser,
            LinkState.AdapterOff(false)
        )) {
            assertSame(from, next(from, LinkEvent.HandshakeSucceeded), "from $from")
        }
    }

    // ---- HandshakeFailed ----

    @Test
    fun `HandshakeFailed backs off from every state but the two the user or the radio owns`() {
        for (from in listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Handshaking(1L),
            LinkState.Ready(1L),
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue
        )) {
            assertEquals(
                LinkState.Backoff("handshake.getVersion"),
                next(from, LinkEvent.HandshakeFailed("getVersion")),
                "from $from"
            )
        }
        val stoppedByUser = LinkState.StoppedByUser
        val adapterOff = LinkState.AdapterOff(true)
        assertSame(stoppedByUser, next(stoppedByUser, LinkEvent.HandshakeFailed("getVersion")))
        assertSame(adapterOff, next(adapterOff, LinkEvent.HandshakeFailed("getVersion")))
    }

    // ---- ManualDisconnect / ReconnectRequested ----

    @Test
    fun `ManualDisconnect wins from every state`() {
        for (from in listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Handshaking(1L),
            LinkState.Ready(1L),
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue,
            LinkState.StoppedByUser,
            LinkState.AdapterOff(false)
        )) {
            assertEquals(LinkState.StoppedByUser, next(from, LinkEvent.ManualDisconnect), "from $from")
        }
    }

    @Test
    fun `ReconnectRequested connects from anything except AdapterOff`() {
        for (from in listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Handshaking(1L),
            LinkState.Ready(1L),
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue,
            LinkState.StoppedByUser
        )) {
            assertEquals(LinkState.Connecting, next(from, LinkEvent.ReconnectRequested), "from $from")
        }
        val adapterOff = LinkState.AdapterOff(false)
        assertSame(adapterOff, next(adapterOff, LinkEvent.ReconnectRequested))
    }

    // ---- LinkDown ----

    @Test
    fun `LinkDown backs off only from Ready and Handshaking`() {
        for (from in listOf(LinkState.Ready(1L), LinkState.Handshaking(1L))) {
            assertEquals(LinkState.Backoff("link.down"), next(from, LinkEvent.LinkDown), "from $from")
        }
        for (from in listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue,
            LinkState.StoppedByUser,
            LinkState.AdapterOff(false)
        )) {
            assertSame(from, next(from, LinkEvent.LinkDown), "from $from")
        }
    }

    // ---- GattDisconnected ----

    @Test
    fun `GattDisconnected with manual set changes nothing`() {
        for (from in listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Handshaking(1L),
            LinkState.Ready(1L),
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue
        )) {
            assertSame(from, next(from, LinkEvent.GattDisconnected(manual = true)), "from $from")
        }
    }

    @Test
    fun `GattDisconnected mid Connecting is a no-op`() {
        // Case C: the old link's callback fires while a fresh reconnect is already in flight, and
        // today's loop is a no-op while status is CONNECTING. Mirrored on purpose.
        val from = LinkState.Connecting
        assertSame(from, next(from, LinkEvent.GattDisconnected(manual = false)))
    }

    @Test
    fun `GattDisconnected leaves AdapterOff and StoppedByUser alone`() {
        val adapterOff = LinkState.AdapterOff(false)
        val stoppedByUser = LinkState.StoppedByUser
        assertSame(adapterOff, next(adapterOff, LinkEvent.GattDisconnected(manual = false)))
        assertSame(stoppedByUser, next(stoppedByUser, LinkEvent.GattDisconnected(manual = false)))
    }

    @Test
    fun `GattDisconnected backs off from the remaining states`() {
        for (from in listOf(
            LinkState.Idle,
            LinkState.Handshaking(1L),
            LinkState.Ready(1L),
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue
        )) {
            assertEquals(
                LinkState.Backoff("gatt.disconnected"),
                next(from, LinkEvent.GattDisconnected(manual = false)),
                "from $from"
            )
        }
    }

    // ---- StopRequestedByQueue ----

    @Test
    fun `StopRequestedByQueue stops from Idle Connecting and Backoff`() {
        for (from in listOf(LinkState.Idle, LinkState.Connecting, LinkState.Backoff("link.down"))) {
            assertEquals(LinkState.StoppedByQueue, next(from, LinkEvent.StopRequestedByQueue), "from $from")
        }
    }

    @Test
    fun `StopRequestedByQueue is inert while the link is up or already stopped`() {
        // Today the flag is set but nothing reads it while BLE is CONNECTED.
        for (from in listOf(
            LinkState.Handshaking(1L),
            LinkState.Ready(1L),
            LinkState.StoppedByUser,
            LinkState.AdapterOff(false)
        )) {
            assertSame(from, next(from, LinkEvent.StopRequestedByQueue), "from $from")
        }
    }

    // ---- Adapter ----

    @Test
    fun `AdapterTurnedOff records whether the user had stopped the link`() {
        assertEquals(
            LinkState.AdapterOff(wasStoppedByUser = true),
            next(LinkState.StoppedByUser, LinkEvent.AdapterTurnedOff)
        )
        assertEquals(
            LinkState.AdapterOff(wasStoppedByUser = false),
            next(LinkState.Ready(1L), LinkEvent.AdapterTurnedOff)
        )
    }

    @Test
    fun `AdapterTurnedOff on an already off radio changes nothing`() {
        val from = LinkState.AdapterOff(wasStoppedByUser = false)
        assertSame(from, next(from, LinkEvent.AdapterTurnedOff))
    }

    @Test
    fun `AdapterTurnedOn restores a user stop and otherwise backs off`() {
        assertEquals(
            LinkState.StoppedByUser,
            next(LinkState.AdapterOff(wasStoppedByUser = true), LinkEvent.AdapterTurnedOn)
        )
        assertEquals(
            LinkState.Backoff("adapter.on"),
            next(LinkState.AdapterOff(wasStoppedByUser = false), LinkEvent.AdapterTurnedOn)
        )
    }

    @Test
    fun `AdapterTurnedOn outside AdapterOff changes nothing`() {
        for (from in listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Handshaking(1L),
            LinkState.Ready(1L),
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue,
            LinkState.StoppedByUser
        )) {
            assertSame(from, next(from, LinkEvent.AdapterTurnedOn), "from $from")
        }
    }

    // ---- Sequences, where the real bugs lived ----

    @Test
    fun `a reconnect whose own close fires the old link's callbacks lands in Connecting`() {
        // Ready -> ReconnectRequested -> LinkDown -> GattDisconnected(false).
        // The last event belongs to the link we just abandoned; it must not knock the new attempt over.
        var state: LinkState = LinkState.Ready(0L)
        state = next(state, LinkEvent.ReconnectRequested)
        assertEquals(LinkState.Connecting, state)
        // Both late callbacks from the abandoned link are no-ops from Connecting.
        state = next(state, LinkEvent.LinkDown)
        assertEquals(LinkState.Connecting, state)
        state = next(state, LinkEvent.GattDisconnected(manual = false))
        assertEquals(LinkState.Connecting, state)
    }

    @Test
    fun `a LinkDown arriving before ReconnectRequested lands in Connecting`() {
        // Same race, but the async connected-collector wins and reports the drop first.
        var state: LinkState = LinkState.Ready(0L)
        state = next(state, LinkEvent.LinkDown)
        assertEquals(LinkState.Backoff("link.down"), state)
        state = next(state, LinkEvent.ReconnectRequested)
        assertEquals(LinkState.Connecting, state)
    }

    @Test
    fun `a manual disconnect survives its own link teardown`() {
        var state: LinkState = LinkState.Ready(0L)
        state = next(state, LinkEvent.ManualDisconnect)
        assertEquals(LinkState.StoppedByUser, state)
        state = next(state, LinkEvent.LinkDown)
        assertEquals(LinkState.StoppedByUser, state)
        state = next(state, LinkEvent.GattDisconnected(manual = true))
        assertEquals(LinkState.StoppedByUser, state)
    }

    @Test
    fun `a queue stop is undone by the GATT callback that follows it`() {
        // Mirrors today: onDisconnect() calls spawnLoop(), which resets stopConnectionRequested, so
        // the queue's request never actually held. Wrong, but Part 1's job is agreement, not the fix.
        var state: LinkState = LinkState.Connecting
        state = next(state, LinkEvent.StopRequestedByQueue)
        assertEquals(LinkState.StoppedByQueue, state)
        state = next(state, LinkEvent.GattDisconnected(manual = false))
        assertEquals(LinkState.Backoff("gatt.disconnected"), state)
    }

    @Test
    fun `a radio toggle does not resurrect a user stop`() {
        var state: LinkState = LinkState.StoppedByUser
        state = next(state, LinkEvent.AdapterTurnedOff)
        assertEquals(LinkState.AdapterOff(wasStoppedByUser = true), state)
        state = next(state, LinkEvent.AdapterTurnedOn)
        assertEquals(LinkState.StoppedByUser, state)
    }

    @Test
    fun `Ready carries the timestamp it was given`() {
        val now = 987654L
        assertEquals(
            LinkState.Ready(now),
            next(LinkState.Handshaking(111L), LinkEvent.HandshakeSucceeded, now)
        )
    }

    @Test
    fun `the same event twice is idempotent in every state`() {
        val states = listOf(
            LinkState.Idle,
            LinkState.Connecting,
            LinkState.Handshaking(1L),
            LinkState.Ready(1L),
            LinkState.Backoff("link.down"),
            LinkState.StoppedByQueue,
            LinkState.StoppedByUser,
            LinkState.AdapterOff(false)
        )
        val events = listOf(
            LinkEvent.LinkDown,
            LinkEvent.GattDisconnected(manual = false),
            LinkEvent.StopRequestedByQueue,
            LinkEvent.AdapterTurnedOff
        )
        for (start in states) {
            var once = start
            for (event in events) once = next(once, event)
            // Replaying the same batch from a settled state must be a fixed point, not a drift.
            for (event in events) once = next(once, event)
            var twice = start
            for (event in events) twice = next(twice, event)
            for (event in events) twice = next(twice, event)
            assertEquals(twice, once, "not a fixed point from $start")
        }
    }

    // ---- traceName ----

    @Test
    fun `traceName is stable and timestamp-free`() {
        assertEquals("idle", LinkState.Idle.traceName)
        assertEquals("connecting", LinkState.Connecting.traceName)
        assertEquals("handshaking", LinkState.Handshaking(123L).traceName)
        assertEquals("ready", LinkState.Ready(123L).traceName)
        assertEquals("backoff", LinkState.Backoff("link.down").traceName)
        assertEquals("stopQueue", LinkState.StoppedByQueue.traceName)
        assertEquals("stopUser", LinkState.StoppedByUser.traceName)
        assertEquals("adapterOff", LinkState.AdapterOff(true).traceName)
        // Two Ready states seconds apart must trace identically or the census cannot group them.
        assertEquals(LinkState.Ready(0L).traceName, LinkState.Ready(999_999L).traceName)
    }
}
