package app.aaps.pump.apex

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The two link watchdogs, kept in separate jobs.
 *
 * They used to share one `Job?`, and "pump unreachable" was armed only when it was null. After any
 * heartbeat it held the silence watchdog, so a link loss never raised the notification, and the
 * stale silence watchdog later forced a reconnect into the middle of the reconnect loop.
 *
 * - silence: armed per heartbeat, only meaningful while the link is up; cancelled on link loss.
 * - unreachable: armed on the first link loss of an outage, once; cleared only by [reset]
 *   (handshake done or intentional disconnect), so repeated disconnect callbacks during one outage
 *   neither restart the 120 s timer nor post twice.
 */
class ApexLinkWatchdogs(
    private val scope: CoroutineScope,
    private val heartbeatSilenceMs: Long,
    private val unreachableAfterMs: Long,
    private val onHeartbeatSilence: () -> Unit,
    private val onUnreachable: () -> Unit,
) {

    private val lock = Any()
    private var silenceJob: Job? = null
    private var unreachableJob: Job? = null

    fun onHeartbeat() = synchronized(lock) {
        silenceJob?.cancel()
        silenceJob = scope.launch {
            delay(heartbeatSilenceMs)
            onHeartbeatSilence()
        }
    }

    fun onLinkLost() = synchronized(lock) {
        silenceJob?.cancel()
        silenceJob = null
        if (unreachableJob == null)
            unreachableJob = scope.launch {
                delay(unreachableAfterMs)
                onUnreachable()
            }
    }

    fun reset() = synchronized(lock) {
        silenceJob?.cancel()
        silenceJob = null
        unreachableJob?.cancel()
        unreachableJob = null
    }
}
