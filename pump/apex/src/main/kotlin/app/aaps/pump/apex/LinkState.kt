package app.aaps.pump.apex

/**
 * Connection state of the Apex BLE link, as a single sealed value instead of the four
 * `@Volatile` booleans in `ApexService`.
 *
 * Part 1 of the Phase 3 rewrite writes this **next to** the booleans and reads it nowhere, so the
 * transition census can be compared against the existing behaviour before anything switches over.
 * [LinkTransitions] therefore mirrors today's booleans exactly, including their odd parts; the
 * improvements belong to Part 2.
 */
sealed interface LinkState {
    data object Idle : LinkState
    data object Connecting : LinkState
    data class Handshaking(val since: Long) : LinkState
    data class Ready(val since: Long) : LinkState
    data class Backoff(val reason: String) : LinkState
    data object StoppedByQueue : LinkState
    data object StoppedByUser : LinkState
    data class AdapterOff(val wasStoppedByUser: Boolean) : LinkState
}

/**
 * Short, stable, timestamp-free name for `APEXTRACE`. The generated `data class toString()` carries
 * the timestamps, which would break the `sort | uniq -c` census grouping.
 */
val LinkState.traceName: String
    get() = when (this) {
        LinkState.Idle -> "idle"
        LinkState.Connecting -> "connecting"
        is LinkState.Handshaking -> "handshaking"
        is LinkState.Ready -> "ready"
        is LinkState.Backoff -> "backoff"
        LinkState.StoppedByQueue -> "stopQueue"
        LinkState.StoppedByUser -> "stopUser"
        is LinkState.AdapterOff -> "adapterOff"
    }

sealed interface LinkEvent {
    data object ConnectRequested : LinkEvent                          // startConnection()
    data object HandshakeStarted : LinkEvent                          // onConnect() entry
    data object HandshakeSucceeded : LinkEvent                        // onConnect() success, next to connectionFinished = true
    data class HandshakeFailed(val step: String) : LinkEvent          // disconnectAfterHandshakeFailure(step)
    data object ManualDisconnect : LinkEvent                          // disconnect(isReconnect=false), after the suppression check
    data object ReconnectRequested : LinkEvent                        // disconnect(isReconnect=true), NOT suppressed
    data object LinkDown : LinkEvent                                  // apexBluetooth.connected emits false
    data class GattDisconnected(val manual: Boolean) : LinkEvent      // onDisconnect() entry
    data object StopRequestedByQueue : LinkEvent                      // stopConnectionLoop()
    data object AdapterTurnedOff : LinkEvent
    data object AdapterTurnedOn : LinkEvent
}

object LinkTransitions {

    /** Returns the next state, or `current` when the event does not apply. Never throws. */
    fun next(current: LinkState, event: LinkEvent, now: Long): LinkState = when (event) {
        LinkEvent.ConnectRequested -> when (current) {
            LinkState.Idle, is LinkState.Backoff, LinkState.StoppedByQueue, LinkState.StoppedByUser -> LinkState.Connecting
            // Radio off: the connect will fail, so don't pretend to be connecting.
            is LinkState.AdapterOff -> current
            LinkState.Connecting, is LinkState.Handshaking, is LinkState.Ready -> current
        }

        // Ground truth: BLE just reported CONNECTED, whatever we thought before.
        LinkEvent.HandshakeStarted -> LinkState.Handshaking(now)

        LinkEvent.HandshakeSucceeded -> when (current) {
            is LinkState.Handshaking -> LinkState.Ready(now)
            else -> current // caller traces link.unexpected
        }

        is LinkEvent.HandshakeFailed -> when (current) {
            LinkState.StoppedByUser, is LinkState.AdapterOff -> current
            else -> LinkState.Backoff("handshake.${event.step}")
        }

        LinkEvent.ManualDisconnect -> LinkState.StoppedByUser

        LinkEvent.ReconnectRequested -> when (current) {
            is LinkState.AdapterOff -> current
            // Today disconnect(isReconnect=true) also clears manualDisconnect, so a user stop is
            // deliberately not sticky here.
            else -> LinkState.Connecting
        }

        LinkEvent.LinkDown -> when (current) {
            is LinkState.Ready, is LinkState.Handshaking -> LinkState.Backoff("link.down")
            else -> current
        }

        is LinkEvent.GattDisconnected -> when {
            event.manual -> current // already StoppedByUser
            // Case C: the old link's callback fires mid-reconnect; today's loop is a no-op while CONNECTING.
            current == LinkState.Connecting -> current
            current is LinkState.AdapterOff || current == LinkState.StoppedByUser -> current
            // Today onDisconnect() calls spawnLoop(), which resets stopConnectionRequested, so a
            // queue-stop is undone. Mirrored.
            else -> LinkState.Backoff("gatt.disconnected")
        }

        LinkEvent.StopRequestedByQueue -> when (current) {
            LinkState.Idle, LinkState.Connecting, is LinkState.Backoff -> LinkState.StoppedByQueue
            // Today the flag is set but has no effect while BLE is CONNECTED.
            else -> current
        }

        LinkEvent.AdapterTurnedOff -> when (current) {
            is LinkState.AdapterOff -> current
            else -> LinkState.AdapterOff(wasStoppedByUser = current == LinkState.StoppedByUser)
        }

        LinkEvent.AdapterTurnedOn -> when (current) {
            is LinkState.AdapterOff -> if (current.wasStoppedByUser) LinkState.StoppedByUser
            else LinkState.Backoff("adapter.on")
            else -> current
        }
    }
}
