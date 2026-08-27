package app.aaps.pump.apex.connectivity

import app.aaps.pump.apex.connectivity.commands.device.Bolus
import app.aaps.pump.apex.connectivity.commands.device.CancelBolus
import app.aaps.pump.apex.connectivity.commands.device.CancelTemporaryBasal
import app.aaps.pump.apex.connectivity.commands.device.DeviceCommand
import app.aaps.pump.apex.connectivity.commands.device.GetValue
import app.aaps.pump.apex.connectivity.commands.pump.CommandResponse
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.connectivity.commands.pump.PumpObjectModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 2's command actor: the single owner of pump command traffic, replacing `ApexService`'s
 * `commandLock` + `getValueResult`/`commandResponse` wait/notifyAll pairs. See
 * doc/APEX_CONCURRENCY_REWRITE_PLAN.md, "Phase 2 — command actor".
 *
 * Not yet wired into `ApexService` — the cutover is a later commit. Built and tested standalone
 * against `FakeApexBluetoothIO` first, since this is the path every bolus takes.
 *
 * Two things this owns that the old shared-holder design conflated:
 *  - **Serialisation**: exactly one request is in flight at a time, which is what the half-duplex
 *    wire allows anyway. Callers get a [CompletableDeferred] instead of sharing a mutable holder.
 *  - **Classification of inbound frames**: which frames complete the in-flight request, versus
 *    which are unsolicited traffic the service must handle regardless. The latter go to
 *    [onUnsolicited] and always fire, exactly as `processObject()` does today.
 *
 * @param reconnectAndWait retry-after-reconnect policy, injected rather than reached into so this
 *   class stays testable without a live BLE stack. Replaces the `doNotReconnect` flag dance in
 *   `getValueInternal`/`executeWithResponse`. Returns true if the link came back up.
 */
class ApexCommandActor(
    private val io: ApexBluetoothIO,
    private val scope: CoroutineScope,
    private val buildGetValue: (GetValue.Value) -> DeviceCommand,
    private val parseObject: (PumpCommand) -> Pair<PumpObject, PumpObjectModel>?,
    private val onUnsolicited: (PumpObjectModel) -> Unit,
    private val onBolusProgress: (Double) -> Unit,
    private val onBolusCompleted: (Double) -> Unit,
    private val reconnectAndWait: suspend () -> Boolean,
    private val isLinkUp: () -> Boolean,
    private val canRetry: () -> Boolean,
) {
    companion object {
        const val COMMAND_RESPONSE_TIMEOUT = 5000L
        const val SINGLE_VALUE_RESPONSE_TIMEOUT = 10000L
        const val COMPLEX_VALUE_RESPONSE_TIMEOUT = 30000L

        /** Chunked reads end when the pump stops sending for this long — the old runGetThread rule. */
        const val CHUNK_DEBOUNCE_MS = 500L
    }

    private sealed interface Request {
        val noOptimizations: Boolean

        data class Execute(
            val cmd: DeviceCommand,
            override val noOptimizations: Boolean,
            val reply: CompletableDeferred<CommandResponse?>,
        ) : Request

        data class Fetch(
            val value: GetValue.Value,
            override val noOptimizations: Boolean,
            val reply: CompletableDeferred<List<PumpObjectModel>?>,
        ) : Request
    }

    private val requests = Channel<Request>(Channel.BUFFERED)
    private val priorityRequests = Channel<Request>(Channel.BUFFERED)

    /**
     * Number of priority requests enqueued and not yet dequeued. Read by [handleFetch]/
     * [handleExecute] to skip the retry-with-reconnect dance (which can take ~85s) when something
     * urgent is already waiting behind them.
     */
    private val priorityQueued = AtomicInteger(0)
    private val priorityWaiting: Boolean get() = priorityQueued.get() > 0

    /** In-flight request state. Exactly one of these is non-null at a time, by construction. */
    @Volatile private var pendingExecute: CompletableDeferred<CommandResponse?>? = null
    @Volatile private var pendingFetch: PendingFetch? = null

    private class PendingFetch(
        val targetObject: PumpObject,
        val chunks: Channel<PumpObjectModel>,
    )

    private var consumerJob: Job? = null
    private var dispatcherJob: Job? = null

    fun start() {
        consumerJob = scope.launch { consumeRequests() }
        dispatcherJob = scope.launch { dispatchInbound() }
    }

    /** Called from `ApexService.onDestroy()`; both loops run forever until cancelled. */
    fun stop() {
        consumerJob?.cancel()
        dispatcherJob?.cancel()
    }

    // ---- public API, mirrors ApexService.getValue()/executeWithResponse() ----

    suspend fun fetch(value: GetValue.Value, noOptimizations: Boolean = false): List<PumpObjectModel>? {
        val reply = CompletableDeferred<List<PumpObjectModel>?>()
        enqueue(Request.Fetch(value, noOptimizations, reply), priority = false)
        return reply.await()
    }

    suspend fun execute(cmd: DeviceCommand, noOptimizations: Boolean = false): CommandResponse? {
        val reply = CompletableDeferred<CommandResponse?>()
        enqueue(Request.Execute(cmd, noOptimizations, reply), priority = cmd.isPriority())
        return reply.await()
    }

    /**
     * Bolus and both cancels jump the queue. Without this a CancelBolus can sit behind routine
     * reads, each paying its own timeout, while insulin is still being delivered — the failure
     * mode an independent Apex rewrite shipped with (plan doc, D1).
     */
    private fun DeviceCommand.isPriority() =
        this is Bolus || this is CancelBolus || this is CancelTemporaryBasal

    private suspend fun enqueue(req: Request, priority: Boolean) {
        if (priority) {
            priorityQueued.incrementAndGet()
            priorityRequests.send(req)
        } else {
            requests.send(req)
        }
    }

    // ---- the two loops ----

    private suspend fun consumeRequests() {
        while (true) {
            // Drain the priority lane first on every iteration, not just at initial dequeue:
            // select{} gives no ordering guarantee when both channels are ready simultaneously.
            var fromPriority = true
            val req = priorityRequests.tryReceive().getOrNull()
                ?: select {
                    priorityRequests.onReceive { it }
                    requests.onReceive { fromPriority = false; it }
                }
            if (fromPriority) priorityQueued.decrementAndGet()
            when (req) {
                is Request.Fetch   -> handleFetch(req)
                is Request.Execute -> handleExecute(req)
            }
        }
    }

    private suspend fun dispatchInbound() {
        io.incoming.collect { command ->
            val (type, obj) = parseObject(command) ?: return@collect

            if (type == PumpObject.CommandResponse) {
                val response = obj as? CommandResponse ?: return@collect
                when (response.code) {
                    CommandResponse.Code.Accepted,
                    CommandResponse.Code.Invalid               -> pendingExecute?.complete(response)
                    CommandResponse.Code.StandardBolusProgress -> onBolusProgress(response.dose * 0.025)
                    CommandResponse.Code.Completed             -> onBolusCompleted(response.dose * 0.025)
                    else                                       -> {}
                }
                return@collect
            }

            // Unsolicited side effects fire for every valid frame regardless of what is in
            // flight — heartbeats, status updates and bolus entries must not be swallowed just
            // because a read happens to be waiting. Same contract as processObject() today.
            onUnsolicited(obj)

            val fetch = pendingFetch ?: return@collect
            when {
                type == fetch.targetObject     -> fetch.chunks.trySend(obj)
                // A late chunk from a previous history read, or a routine heartbeat, must not
                // cancel the read we are actually waiting on.
                type == PumpObject.BolusEntry  -> {}
                type == PumpObject.Heartbeat   -> {}
                // Any other mismatch means the pump answered something else entirely: give up on
                // this read rather than waiting out the full timeout.
                else                           -> fetch.chunks.close()
            }
        }
    }

    // ---- request handling ----

    private suspend fun handleFetch(req: Request.Fetch) {
        var result = fetchOnce(req.value)
        if (result == null && !req.noOptimizations && canRetry() && !priorityWaiting) {
            if (reconnectAndWait()) result = fetchOnce(req.value)
        }
        req.reply.complete(result)
    }

    private suspend fun handleExecute(req: Request.Execute) {
        var result = executeOnce(req.cmd)
        if (result == null && !req.noOptimizations && canRetry() && !priorityWaiting) {
            if (reconnectAndWait()) result = executeOnce(req.cmd)
        }
        req.reply.complete(result)
    }

    private suspend fun fetchOnce(value: GetValue.Value): List<PumpObjectModel>? {
        if (!isLinkUp()) return null
        val target = targetObjectFor(value) ?: return null
        val chunks = Channel<PumpObjectModel>(Channel.UNLIMITED)
        pendingFetch = PendingFetch(target, chunks)
        try {
            io.send(buildGetValue(value))
            val timeout = if (isSingleObject(value)) SINGLE_VALUE_RESPONSE_TIMEOUT else COMPLEX_VALUE_RESPONSE_TIMEOUT
            return withTimeoutOrNull(timeout) {
                if (isSingleObject(value)) chunks.receiveCatching().getOrNull()?.let { listOf(it) }
                else collectChunked(chunks)
            }
        } catch (_: Exception) {
            // A send() that could never have succeeded (BT off, link down mid-write) fails the
            // request now instead of waiting out the full timeout for a reply that cannot come.
            return null
        } finally {
            // Must clear before the consumer loop advances, or a late frame for this timed-out
            // request could be misrouted into the next request's accumulator.
            pendingFetch = null
        }
    }

    /**
     * The old runGetThread heuristic: a chunked read is done once the pump goes quiet for
     * [CHUNK_DEBOUNCE_MS]. Returns null if the read was aborted (channel closed on a type
     * mismatch) before any chunk arrived, so the caller can tell "nothing" from "empty result".
     */
    private suspend fun collectChunked(chunks: Channel<PumpObjectModel>): List<PumpObjectModel>? {
        val first = chunks.receiveCatching().getOrNull() ?: return null
        val acc = mutableListOf(first)
        while (true) {
            val next = withTimeoutOrNull(CHUNK_DEBOUNCE_MS) { chunks.receiveCatching().getOrNull() } ?: break
            acc.add(next)
        }
        return acc
    }

    private suspend fun executeOnce(cmd: DeviceCommand): CommandResponse? {
        if (!isLinkUp()) return null
        val reply = CompletableDeferred<CommandResponse?>()
        pendingExecute = reply
        try {
            io.send(cmd)
            return withTimeoutOrNull(COMMAND_RESPONSE_TIMEOUT) { reply.await() }
        } catch (_: Exception) {
            return null
        } finally {
            pendingExecute = null
        }
    }

    private fun isSingleObject(value: GetValue.Value) = when (value) {
        GetValue.Value.StatusV1, GetValue.Value.StatusV2, GetValue.Value.Version -> true
        else                                                                     -> false
    }

    private fun targetObjectFor(value: GetValue.Value): PumpObject? = when (value) {
        GetValue.Value.StatusV1                                    -> PumpObject.StatusV1
        GetValue.Value.StatusV2                                    -> PumpObject.StatusV2
        GetValue.Value.TDDs                                        -> PumpObject.TDDEntry
        GetValue.Value.Alarms                                      -> PumpObject.AlarmEntry
        GetValue.Value.BasalProfiles                               -> PumpObject.BasalProfile
        GetValue.Value.Version                                     -> PumpObject.FirmwareEntry
        GetValue.Value.BolusHistory, GetValue.Value.LatestBoluses  -> PumpObject.BolusEntry
        GetValue.Value.Fill                                        -> PumpObject.FillEntry
        GetValue.Value.LatestTemporaryBasals                       -> null
        GetValue.Value.WizardStatus                                -> null
    }
}
