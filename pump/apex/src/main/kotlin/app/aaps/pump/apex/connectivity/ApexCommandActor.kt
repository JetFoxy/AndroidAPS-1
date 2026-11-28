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

/**
 * Phase 2's command actor: the single owner of pump command traffic, replacing `ApexService`'s
 * `commandLock` + `getValueResult`/`commandResponse` wait/notifyAll pairs. See
 * doc/APEX_CONCURRENCY_REWRITE_PLAN.md, "Phase 2 — command actor".
 *
 * Deliberately a *pure serialiser*: exactly one request is on the wire at a time, and inbound
 * frames are classified into "completes the in-flight request" vs. "unsolicited traffic". It does
 * NOT own the retry-after-reconnect policy. That stays in `ApexService.getValue()`/
 * `executeWithResponse()`, which release control (they do not hold the actor's single consumer)
 * while `disconnect()`/`ensureConnected()` run — otherwise `onConnect()`'s own handshake reads,
 * which now also go through this actor, could never be serviced while the consumer sat blocked in
 * a reconnect, deadlocking the handshake. The old `commandLock` avoided this by being released
 * across `ensureConnected()`; the wrapper reproduces exactly that.
 *
 * Two things this owns that the old shared-holder design conflated:
 *  - **Serialisation**: one request in flight at a time, which is what the half-duplex wire allows
 *    anyway. Callers get a [CompletableDeferred] instead of sharing a mutable holder.
 *  - **Classification of inbound frames**: which frames complete the in-flight request, versus
 *    which are unsolicited traffic the service must handle regardless. The latter go to
 *    [onUnsolicited] and always fire, exactly as `processObject()` does today.
 *
 * @param onUnsolicited fired for every valid non-response frame. The wiring MUST dispatch each
 *   object on its own coroutine (`serviceScope.launch { processObject(it) }`); a handler that
 *   itself issues a read (e.g. `onHeartbeat`) would otherwise stall this inbound collector and the
 *   active fetch would time out.
 * @param isEmptyResult true for the pump's empty-history marker (a 0xFF fake `BolusEntry`), which
 *   completes a pending chunked read with an *empty list* — a success, not a timeout.
 */
class ApexCommandActor(
    private val io: ApexBluetoothIO,
    private val scope: CoroutineScope,
    private val buildGetValue: (GetValue.Value) -> DeviceCommand,
    private val parseObject: (PumpCommand) -> Pair<PumpObject, PumpObjectModel>?,
    private val isEmptyResult: (PumpCommand) -> Boolean,
    private val onUnsolicited: (PumpObjectModel) -> Unit,
    private val onBolusProgress: (Double) -> Unit,
    private val onBolusCompleted: (Double) -> Unit,
    private val isLinkUp: () -> Boolean,
) {
    companion object {
        const val COMMAND_RESPONSE_TIMEOUT = 5000L
        const val SINGLE_VALUE_RESPONSE_TIMEOUT = 10000L
        const val COMPLEX_VALUE_RESPONSE_TIMEOUT = 30000L

        /** Chunked reads end when the pump stops sending for this long — the old runGetThread rule. */
        const val CHUNK_DEBOUNCE_MS = 500L
    }

    private sealed interface Request {
        data class Execute(
            val cmd: DeviceCommand,
            val reply: CompletableDeferred<CommandResponse?>,
        ) : Request

        data class Fetch(
            val value: GetValue.Value,
            val reply: CompletableDeferred<List<PumpObjectModel>?>,
        ) : Request
    }

    private val requests = Channel<Request>(Channel.BUFFERED)
    private val priorityRequests = Channel<Request>(Channel.BUFFERED)

    /** In-flight request state. Exactly one of these is non-null at a time, by construction. */
    @Volatile private var pendingExecute: CompletableDeferred<CommandResponse?>? = null
    @Volatile private var pendingFetch: PendingFetch? = null

    private class PendingFetch(
        val targetObject: PumpObject,
        val chunks: Channel<PumpObjectModel>,
    ) {
        /** Set when the empty-history marker arrives, so a closed channel reads as empty-success. */
        @Volatile var emptySuccess = false
    }

    private var consumerJob: Job? = null
    private var dispatcherJob: Job? = null
    private var disconnectJob: Job? = null

    fun start() {
        consumerJob = scope.launch { consumeRequests() }
        dispatcherJob = scope.launch { dispatchInbound() }
        disconnectJob = scope.launch { watchDisconnect() }
    }

    /** Called from `ApexService.onDestroy()`; both loops run forever until cancelled. */
    fun stop() {
        consumerJob?.cancel()
        dispatcherJob?.cancel()
        disconnectJob?.cancel()
    }

    // ---- public API, mirrors ApexService.getValue()/executeWithResponse() ----

    suspend fun fetch(value: GetValue.Value): List<PumpObjectModel>? {
        val reply = CompletableDeferred<List<PumpObjectModel>?>()
        enqueue(Request.Fetch(value, reply), priority = false)
        return reply.await()
    }

    suspend fun execute(cmd: DeviceCommand): CommandResponse? {
        val reply = CompletableDeferred<CommandResponse?>()
        enqueue(Request.Execute(cmd, reply), priority = cmd.isPriority())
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
        if (priority) priorityRequests.send(req) else requests.send(req)
    }

    // ---- the two loops ----

    private suspend fun consumeRequests() {
        while (true) {
            // Drain the priority lane first on every iteration, not just at initial dequeue:
            // select{} gives no ordering guarantee when both channels are ready simultaneously.
            val req = priorityRequests.tryReceive().getOrNull()
                ?: select {
                    priorityRequests.onReceive { it }
                    requests.onReceive { it }
                }
            when (req) {
                is Request.Fetch   -> handleFetch(req)
                is Request.Execute -> handleExecute(req)
            }
        }
    }

    private suspend fun dispatchInbound() {
        io.incoming.collect { command ->
            // Empty-history marker (0xFF fake BolusEntry) completes a pending chunked read with an
            // empty list — a success, not a timeout. Handled before parseObject, which would
            // otherwise route the fake entry through onUnsolicited as if it were a real bolus.
            // Mirrors the old notifyAboutResponse() 0xFF path in ApexService.
            if (isEmptyResult(command)) {
                pendingFetch?.let { it.emptySuccess = true; it.chunks.close() }
                return@collect
            }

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

    /**
     * Fails whatever is in flight the moment the link drops, instead of letting it wait out its
     * full timeout for a reply that can no longer arrive. This is what `ApexService.onDisconnect()`
     * used to do by clearing `waiting` and calling `notifyAll()` on both shared holders.
     *
     * Only false->true->false transitions matter, so the initial `false` from a cold StateFlow is
     * harmless: nothing is in flight at that point.
     */
    private suspend fun watchDisconnect() {
        io.connected.collect { isConnected ->
            if (isConnected) return@collect
            pendingExecute?.complete(null)
            pendingFetch?.chunks?.close()
        }
    }

    // ---- request handling (single attempt; retry lives in ApexService, see class KDoc) ----

    private suspend fun handleFetch(req: Request.Fetch) {
        req.reply.complete(fetchOnce(req.value))
    }

    private suspend fun handleExecute(req: Request.Execute) {
        req.reply.complete(executeOnce(req.cmd))
    }

    private suspend fun fetchOnce(value: GetValue.Value): List<PumpObjectModel>? {
        if (!isLinkUp()) return null
        val target = targetObjectFor(value) ?: return null
        val chunks = Channel<PumpObjectModel>(Channel.UNLIMITED)
        val pending = PendingFetch(target, chunks)
        pendingFetch = pending
        try {
            io.send(buildGetValue(value))
            val timeout = if (isSingleObject(value)) SINGLE_VALUE_RESPONSE_TIMEOUT else COMPLEX_VALUE_RESPONSE_TIMEOUT
            return withTimeoutOrNull(timeout) {
                if (isSingleObject(value)) chunks.receiveCatching().getOrNull()?.let { listOf(it) }
                else collectChunked(pending)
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
     * [CHUNK_DEBOUNCE_MS]. Returns an empty list if the pump signalled "no entries" (the 0xFF
     * marker), and null if the read was aborted (channel closed on a type mismatch) before any
     * chunk arrived, so the caller can tell "empty result" from "nothing".
     */
    private suspend fun collectChunked(pending: PendingFetch): List<PumpObjectModel>? {
        val first = pending.chunks.receiveCatching().getOrNull()
            ?: return if (pending.emptySuccess) emptyList() else null
        val acc = mutableListOf(first)
        while (true) {
            val next = withTimeoutOrNull(CHUNK_DEBOUNCE_MS) { pending.chunks.receiveCatching().getOrNull() } ?: break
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
