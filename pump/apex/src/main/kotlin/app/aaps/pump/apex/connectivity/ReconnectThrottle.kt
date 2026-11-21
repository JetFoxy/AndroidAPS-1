package app.aaps.pump.apex.connectivity

/**
 * Shared reconnect pacing for every ApexService.startConnection() caller.
 *
 * The exponential reconnect backoff used to live only in the service's reconnect loop
 * (spawnLoop). Direct callers — ApexPumpPlugin.connect(), the serial/fw-changed paths,
 * the system-BT-disconnect receiver — bypassed it entirely: during the 2026-11-21
 * pump-side auth lockout the loop correctly escalated to its 120 s cap (failure #44 in
 * the field log) while those direct calls still hammered the pump with ~870 FFC0
 * authentication attempts at a ~8 s cadence for two hours, draining both devices'
 * batteries and re-posting the password notification 858 times.
 *
 * Attempt lifecycle: [gate] opens an attempt, [markAttemptFailed] closes it without a
 * handshake (every failure path converges on the service's onDisconnect callback),
 * [markConnected] closes it successfully. [reset] is for manual disconnects — the user's
 * explicit action must never be blocked by a leftover backoff, and the disconnect
 * callback of the manually-closed link must not count as a failure.
 *
 * All timing is caller-injected (elapsedRealtime millis) so the class stays pure and
 * unit-testable.
 *
 * @param baseMs backoff after the first failed attempt
 * @param maxMs  backoff cap
 * @param duplicateWaitMs wait returned while an attempt is still in flight
 * @param attemptTtlMs an attempt older than this is auto-declared failed even if no
 *        disconnect callback was observed (heals lost-callback leaks)
 */
class ReconnectThrottle(
    private val baseMs: Long = 2_000L,
    private val maxMs: Long = 120_000L,
    private val duplicateWaitMs: Long = 2_000L,
    private val attemptTtlMs: Long = 30_000L,
) {

    // All four fields are cross-thread: gate() runs on binder/BT-callback threads, the
    // polling loop on the service scope.
    @Volatile private var failures = 0
    @Volatile private var nextAllowedAt = Long.MIN_VALUE
    @Volatile private var attemptStartedAt = 0L
    @Volatile private var attemptInFlight = false

    /**
     * Call before every connection attempt. Returns 0 to proceed, otherwise the ms to
     * wait before retrying the call.
     */
    fun gate(now: Long): Long {
        if (attemptInFlight && now - attemptStartedAt >= attemptTtlMs) {
            // No disconnect callback ever arrived — declare the stale attempt failed so a
            // later gate() can proceed instead of returning duplicate-wait forever.
            markAttemptFailed(now)
        }
        if (now < nextAllowedAt) return nextAllowedAt - now
        if (attemptInFlight) return duplicateWaitMs
        attemptInFlight = true
        attemptStartedAt = now
        return 0L
    }

    /** Read-only view for polling loops. Returns the same wait [gate] would, without touching state. */
    fun peekWait(now: Long): Long {
        if (attemptInFlight && now - attemptStartedAt >= attemptTtlMs) return 0L // stale, gate() will reap it
        if (now < nextAllowedAt) return nextAllowedAt - now
        if (attemptInFlight) return duplicateWaitMs
        return 0L
    }

    /** The in-flight attempt ended without reaching handshake-ready (converges on onDisconnect). */
    fun markAttemptFailed(now: Long) {
        if (!attemptInFlight) return
        attemptInFlight = false
        failures++
        val shift = (failures - 1).coerceAtMost(30)
        nextAllowedAt = now + (baseMs shl shift).coerceAtMost(maxMs)
    }

    /** Handshake-ready: the attempt succeeded and the failure history is forgiven. */
    fun markConnected(now: Long) {
        attemptInFlight = false
        failures = 0
        nextAllowedAt = Long.MIN_VALUE
        attemptStartedAt = now
    }

    /** Manual disconnect: forgive everything; a late disconnect callback must not count as a failure. */
    fun reset() {
        attemptInFlight = false
        failures = 0
        nextAllowedAt = Long.MIN_VALUE
    }
}
