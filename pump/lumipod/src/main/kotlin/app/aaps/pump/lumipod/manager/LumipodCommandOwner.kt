package app.aaps.pump.lumipod.manager

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The single serialising owner of the Lumipod pump link (PLAN O.2,
 * `doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md`).
 *
 * ### The problem this closes (O.2.0)
 *
 * There are three concurrency domains that touch this pump: AAPS's `CommandQueue` worker (one
 * command at a time, but a domain of its own), the fill screen's
 * [app.aaps.pump.lumipod.ui.fill.LumipodFillSession] worker, and BLE callback threads. Before this
 * class existed, domains 1 and 2 coordinated through a single `AtomicBoolean
 * connectionHeldForFill` consulted in exactly two places (`disconnect()` and `getPumpStatus()`) --
 * which did nothing to stop a bolus, a temp basal or a basal-profile push from reaching
 * `equilManager.executeCmd` *while a fill was in progress*, interleaving two senders' bytes onto a
 * protocol whose `runCode` chain and stale-frame fingerprint are single-valued globals.
 *
 * This class is the fix: **every** call that touches the pump link -- from either domain --
 * routes through [runBlocking], which hands the work to one single-threaded executor. Whichever
 * caller's work lands on that thread first runs to completion before the next one starts, so
 * nothing can ever interleave.
 *
 * ### Why this is a separate class from [app.aaps.pump.lumipod.ui.fill.LumipodFillSession]
 *
 * `LumipodFillSession` is the actor PLAN H built for the fill screen: per-screen lifecycle,
 * background reconnect-with-backoff, and a UI-facing `State` callback. Promoting *that instance*
 * into an app-wide singleton would tie ordinary dosing (bolus/TBR/profile pushes, which must work
 * whether or not the fill screen has ever been opened) to the fill screen's view lifecycle --
 * `stop()` on `onPause()`/`onDestroyView()` would then also stop the plugin's own connectivity.
 *
 * So this class promotes `LumipodFillSession`'s *shape* -- one single-threaded executor, one
 * blocking submit-and-wait primitive -- into an always-on singleton that both domains funnel
 * their actual pump-link I/O through. `LumipodFillSession` keeps owning the fill screen's
 * reconnect/backoff/UI-state orchestration exactly as PLAN H built it; its production `PumpLink`
 * implementation calls into this owner's [runBlocking] instead of `equilManager.executeCmd`
 * directly, so both domains still end up serialised on the very same worker thread.
 *
 * ### The pump/apex lesson this class deliberately follows
 *
 * `pump/apex`'s Phase 2 Command Actor found the hard way that retry must live *outside* the actor,
 * or the connect handshake's own reads deadlock behind the actor's single consumer. The same shape
 * applies here: [runBlocking] executes exactly one leaf action per call and never itself submits a
 * second item to this owner and waits on it. `LumipodFillSession`'s reconnect-with-backoff loop
 * lives on its *own* worker thread and calls into this owner one command at a time from there --
 * it never queues a retry from inside a queued item. Every call site in
 * [app.aaps.pump.lumipod.LumipodPumpPlugin] follows the same rule: one [runBlocking] call wraps
 * one leaf `equilManager` call, never a nested one.
 *
 * ### The bounded wait (PLAN O.2 review, defect 2)
 *
 * [runBlocking] used to end on a bare, untimed `latch.await()`. This driver's BLE layer
 * demonstrably stalls -- the PLAN N.0 baseline recorded a status read sitting for two minutes
 * while the link failed to connect 120 times in a row. An untimed wait turns that kind of
 * recoverable stall into a *permanent* one: it blocks whichever caller is waiting -- including
 * AAPS's CommandQueue worker -- forever instead of for two minutes, converting a recoverable stall
 * into a dead queue.
 *
 * [runBlocking] now bounds the wait at [WAIT_TIMEOUT_MS] and throws
 * [LumipodCommandOwnerTimeoutException] if it fires. This is a safety net against permanent
 * blockage, not a normal control-flow path -- see [waitTimeoutMs] for how the bound was chosen.
 * Critically, a timeout does **not** mean the submitted [action] stopped: it is still running on
 * the worker thread when this throws, and may go on to complete -- for an actuating command
 * (bolus, temp basal, basal profile, rewind/fill) that can mean it still reaches the pump. This
 * project has already shipped a real double dose from treating a lost/delayed acknowledgement as a
 * plain failure and letting the caller resend (`pump/apex`'s lost-ACK bug,
 * `apex_bolus_lost_ack_special_mode_fix.md`). Every call site that actuates must catch
 * [LumipodCommandOwnerTimeoutException] and report the outcome as unknown, never as "did not
 * happen" -- see `executeViaOwner` in [app.aaps.pump.lumipod.LumipodPumpPlugin] and
 * `PumpLink.execute` in `app.aaps.pump.lumipod.ui.fill.LumipodFillFragment`.
 *
 * `PumpEnactResult` itself has no field for "unknown" (only `success`/`enacted` booleans and a
 * free-text `comment`), so those call sites can only encode this as a `comment` that says UNKNOWN
 * in as many words plus a loud log line -- they cannot stop a caller upstream (a retry button, an
 * automation) from treating `success = false` as "safe to resend". Closing that gap for real would
 * mean either extending the shared `PumpEnactResult` contract (used by every pump driver, not just
 * this one) or gating the next actuating command on observed pump state the way `pump/apex` does
 * elsewhere. That is a decision for whoever owns that shared contract, not something to guess at
 * here.
 */
@SingleIn(AppScope::class)
class LumipodCommandOwner @Inject constructor(private val aapsLogger: AAPSLogger) {

    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LumipodCommandOwner").apply { isDaemon = true }
    }

    /**
     * Bound on [runBlocking]'s wait, in milliseconds. `internal var` (not `private val`) purely so
     * a test can shrink it and exercise the timeout path in milliseconds instead of really waiting
     * [WAIT_TIMEOUT_MS] -- production code never touches this and always sees the default.
     *
     * Reasoning for 45 s ([WAIT_TIMEOUT_MS]):
     *  - The slowest single leaf action ever run through here is one `BaseCmd` exchange, whose own
     *    internal wait tops out at `BaseCmd.timeOut` = 22_000 ms (`connectTimeOut` = 15_000 ms for
     *    the BLE connect step). No call site in this codebase nests a second command inside one
     *    [action] (see class kdoc), so a legitimate call never needs more than that single ~22 s
     *    bound plus scheduling slack.
     *  - 45_000 ms is roughly double that -- generous enough that it should never fire during a
     *    real connect handshake or command exchange, however slow BLE gets that day.
     *  - It is still a small fraction of the 120_000 ms (2 minute) connect-failure stall recorded in
     *    the N.0 baseline (120 consecutive reconnect failures), so a stall that used to freeze
     *    AAPS's CommandQueue worker permanently now frees it in well under a minute instead of never.
     */
    internal var waitTimeoutMs: Long = WAIT_TIMEOUT_MS

    /**
     * Runs [action] on the single owner worker thread and blocks the calling thread until it
     * completes, or until [waitTimeoutMs] elapses, whichever comes first.
     *
     * Returns [default] only if the owner has been [shutdown] and can no longer accept work, i.e.
     * [action] never started -- this deliberately does NOT swallow an exception thrown by [action]
     * itself: that is captured on the worker thread and rethrown here, on the caller's thread, once
     * the worker has finished (so the caller sees the real failure, and the latch this method waits
     * on always counts down no matter what [action] does).
     *
     * Throws [LumipodCommandOwnerTimeoutException] if the wait times out. Unlike the
     * already-shutdown case above, [action] may still be running (or may have already finished) on
     * the worker thread when this happens -- see the class kdoc's "bounded wait" section. Callers
     * must not treat this the same as a clean failure for anything that actuates.
     *
     * Safe to call from any thread except this owner's own worker thread -- calling it from
     * *inside* an [action] already running here would deadlock, since the single worker thread
     * cannot also run the nested item while blocked waiting for it. No call site in this codebase
     * does that; see the class kdoc.
     */
    fun <T> runBlocking(default: T, action: () -> T): T {
        val latch = CountDownLatch(1)
        val holder = AtomicReference(default)
        val error = AtomicReference<Throwable?>(null)
        try {
            worker.execute {
                try {
                    holder.set(action())
                } catch (t: Throwable) {
                    error.set(t)
                } finally {
                    latch.countDown()
                }
            }
        } catch (e: RejectedExecutionException) {
            return default
        }
        if (!latch.await(waitTimeoutMs, TimeUnit.MILLISECONDS)) {
            aapsLogger.error(
                LTag.PUMPCOMM,
                "LumipodCommandOwner: action did not complete within ${waitTimeoutMs}ms -- pump link " +
                    "may be stalled. The action may still be running on the worker and may still " +
                    "complete; treat this as UNKNOWN, never as \"did not happen\"."
            )
            throw LumipodCommandOwnerTimeoutException(
                "Lumipod command owner wait timed out after ${waitTimeoutMs}ms"
            )
        }
        error.get()?.let { throw it }
        return holder.get()
    }

    companion object {

        private const val WAIT_TIMEOUT_MS = 45_000L
    }

    /**
     * Releases the worker thread. Not wired into the plugin's `onStop()`: this is a `@Singleton`
     * expected to live for the app process's lifetime (mirroring `EquilManager` itself, and O.3's
     * "AAPS keeps one pump plugin active" assumption) -- shutting it down on a plugin
     * disable/re-enable cycle within the same process would permanently fail every subsequent
     * command, since a shut-down [ExecutorService] cannot be restarted. Exposed for tests that
     * want to release the thread promptly.
     */
    fun shutdown() {
        worker.shutdown()
    }
}

/**
 * Thrown by [LumipodCommandOwner.runBlocking] when its bounded wait elapses before the action
 * completes. Deliberately a distinct type from any exception the action itself might throw (which
 * [runBlocking] rethrows unchanged) and from the silent [default] return used when the owner has
 * already been shut down: this specifically means the wait gave up while the action's fate was
 * still unknown, not that it failed or never ran. See [LumipodCommandOwner]'s kdoc for why call
 * sites that actuate must not treat this as "did not happen".
 */
class LumipodCommandOwnerTimeoutException(message: String) : RuntimeException(message)
