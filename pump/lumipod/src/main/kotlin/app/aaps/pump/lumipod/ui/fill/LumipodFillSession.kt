package app.aaps.pump.lumipod.ui.fill

import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.pump.equil.manager.command.BaseCmd
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import android.os.Handler
import android.os.Looper

interface PumpLink {
    fun connect(): Boolean
    fun reconnect(): Boolean
    fun isUp(): Boolean
    fun execute(command: BaseCmd): PumpEnactResult
}

/** Owns the fill screen's connection and serializes every command on one worker. */
class LumipodFillSession(
    private val link: PumpLink,
    private val onState: (State) -> Unit,
    private val dispatch: ((() -> Unit) -> Unit)? = null,
    private val retryDelaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS
) {

    enum class State { CONNECTING, READY, RECONNECTING }

    private var worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var started = false

    fun start() {
        if (started) return
        if (worker.isShutdown) worker = Executors.newSingleThreadExecutor()
        started = true
        worker.execute { ensureConnected() }
    }

    fun stop() {
        started = false
        // Let queued commands report cancellation instead of dropping their callbacks.
        worker.shutdown()
    }

    fun execute(command: BaseCmd, retryOnReconnect: Boolean = false, onResult: (PumpEnactResult?) -> Unit) {
        if (!started) {
            report(onResult, null)
            return
        }
        try {
            worker.execute {
            if (!ensureConnected()) {
                report(onResult, null)
                return@execute
            }
            if (!started) {
                report(onResult, null)
                return@execute
            }
            var result = link.execute(command)
            if (!result.success && retryOnReconnect && started) {
                if (ensureReconnected() && started) result = link.execute(command)
            }
            report(onResult, result)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            report(onResult, null)
        }
    }

    private fun report(onResult: (PumpEnactResult?) -> Unit, result: PumpEnactResult?) {
        (dispatch ?: { action -> mainHandler.post(action) }) { onResult(result) }
    }

    private fun ensureConnected(): Boolean {
        if (link.isUp()) {
            onState(State.READY)
            return true
        }
        onState(State.CONNECTING)
        var delay = 0L
        while (started && !link.isUp()) {
            if (link.connect()) {
                onState(State.READY)
                return true
            }
            if (!sleepBackoff(delay)) return false
            delay = if (delay == 0L) retryDelaysMs.getOrElse(1) { retryDelaysMs[0] } else minOf(delay * 2, retryDelaysMs.last())
        }
        return started
    }

    private fun ensureReconnected(): Boolean {
        var delay = 0L
        while (started) {
            onState(State.RECONNECTING)
            if (link.reconnect() && link.isUp()) {
                onState(State.READY)
                return true
            }
            if (!sleepBackoff(if (delay == 0L) retryDelaysMs[0] else delay)) return false
            delay = if (delay == 0L) retryDelaysMs.getOrElse(1) { retryDelaysMs[0] } else minOf(delay * 2, retryDelaysMs.last())
        }
        return false
    }

    private fun sleepBackoff(delay: Long): Boolean = try {
        Thread.sleep(delay)
        started
    } catch (_: InterruptedException) {
        false
    }

    companion object {
        private val DEFAULT_RETRY_DELAYS_MS = longArrayOf(250L, 500L, 1000L, 2000L, 4000L, 5000L)
    }
}
