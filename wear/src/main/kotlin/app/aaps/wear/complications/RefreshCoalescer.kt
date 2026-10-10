package app.aaps.wear.complications

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Turns a burst of refresh requests into one [onRefresh], issued once [request]s have stopped for the
 * requested quiet time. When requests with different waits overlap, the shortest wins: a preference
 * change while data is arriving means the user is looking at the watch.
 *
 * Event-driven: while nothing is pending it waits on a channel. It replaces a loop that woke every
 * 200 ms for the life of the watch process (#5242).
 */
internal class RefreshCoalescer(
    scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val onRefresh: (reason: String) -> Unit
) {

    private data class Pending(val reason: String, val quietMs: Long)

    private val pending = AtomicReference<Pending?>(null)
    private val lastRequest = AtomicLong(0)

    // Conflated: a request that lands between "nothing pending" and the receive is not lost.
    private val wake = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            while (true) {
                val waiting = pending.get()
                if (waiting == null) {
                    wake.receive()
                    continue
                }
                val remaining = waiting.quietMs - (now() - lastRequest.get())
                if (remaining > 0) {
                    // Woken early by a new request, which may want a shorter wait: recompute.
                    withTimeoutOrNull(remaining) { wake.receive() }
                    continue
                }
                pending.getAndSet(null)?.let { onRefresh(it.reason) }
            }
        }
    }

    fun request(reason: String, quietMs: Long) {
        pending.getAndUpdate { current ->
            if (current == null || quietMs < current.quietMs) Pending(reason, quietMs) else current
        }
        lastRequest.set(now())
        wake.trySend(Unit)
    }
}
