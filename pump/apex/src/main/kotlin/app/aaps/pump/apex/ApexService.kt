package app.aaps.pump.apex

import app.aaps.pump.apex.interfaces.ApexBluetoothCallback
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.bluetooth.BluetoothAdapter
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.TE
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.Command
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventBTChange
import app.aaps.core.interfaces.rx.events.EventProfileChangeRequested
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import app.aaps.core.utils.notifyAll
import app.aaps.core.utils.toHex
import app.aaps.pump.apex.connectivity.ApexBluetooth
import app.aaps.pump.apex.connectivity.ApexCommandActor
import app.aaps.pump.apex.connectivity.FirmwareVersion
import app.aaps.pump.apex.connectivity.ReconnectThrottle
import app.aaps.pump.apex.connectivity.PasswordAuth
import app.aaps.pump.apex.connectivity.ProtocolVersion
import app.aaps.pump.apex.connectivity.commands.device.Bolus
import app.aaps.pump.apex.connectivity.commands.device.CancelBolus
import app.aaps.pump.apex.connectivity.commands.device.CancelTemporaryBasal
import app.aaps.pump.apex.connectivity.commands.device.DeviceCommand
import app.aaps.pump.apex.connectivity.commands.device.GetValue
import app.aaps.pump.apex.connectivity.commands.device.RequestHeartbeat
import app.aaps.pump.apex.connectivity.commands.device.SetBluetoothPassword
import app.aaps.pump.apex.connectivity.commands.device.SyncDateTime
import app.aaps.pump.apex.connectivity.commands.device.TemporaryBasal
import app.aaps.pump.apex.connectivity.commands.device.UpdateBasalProfileRates
import app.aaps.pump.apex.connectivity.commands.device.UpdateSystemState
import app.aaps.pump.apex.connectivity.commands.device.UpdateUsedBasalProfile
import app.aaps.pump.apex.connectivity.commands.pump.Alarm
import app.aaps.pump.apex.connectivity.commands.pump.AlarmLength
import app.aaps.pump.apex.connectivity.commands.pump.AlarmType
import app.aaps.pump.apex.connectivity.commands.pump.BolusDeliverySpeed
import app.aaps.pump.apex.connectivity.commands.pump.AlarmObject
import app.aaps.pump.apex.connectivity.commands.pump.BasalProfile
import app.aaps.pump.apex.connectivity.commands.pump.BolusEntry
import app.aaps.pump.apex.connectivity.commands.pump.FillEntry
import app.aaps.pump.apex.connectivity.commands.pump.CommandResponse
import app.aaps.pump.apex.connectivity.commands.pump.Heartbeat
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.connectivity.commands.pump.PumpObjectModel
import app.aaps.pump.apex.connectivity.commands.pump.StatusV1
import app.aaps.pump.apex.connectivity.commands.pump.StatusV2
import app.aaps.pump.apex.connectivity.commands.pump.TDDEntry
import app.aaps.pump.apex.connectivity.commands.pump.Version
import app.aaps.pump.apex.events.EventApexPumpDataChanged
import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.pump.apex.reconciliation.ApexReconciliation
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import app.aaps.pump.apex.utils.keys.ApexDoubleKey
import app.aaps.pump.apex.utils.keys.ApexStringKey
import app.aaps.core.objects.workflow.MetroService
import app.aaps.core.interfaces.rx.collectResilient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.joda.time.DateTime
import java.util.concurrent.Executors
import dev.zacsweers.metro.Inject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * @author Roman Rikhter (teledurak@gmail.com)
 */
class ApexService : MetroService(), ApexBluetoothCallback {
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var apexBluetooth: ApexBluetooth
    @Inject lateinit var apexDeviceInfo: ApexDeviceInfo
    @Inject lateinit var apexPumpPlugin: ApexPumpPlugin
    @Inject lateinit var uiInteraction: UiInteraction
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var commandQueue: CommandQueue
    @Inject lateinit var pumpSync: PumpSync
    @Inject lateinit var pump: ApexPump
    @Inject lateinit var config: Config
    @Inject lateinit var status: ApexDriverStatus
    @Inject lateinit var notificationManager: NotificationManager
    @Inject lateinit var bolusProgressData: BolusProgressData
    @Inject lateinit var apexTrace: ApexTrace
    @Inject lateinit var freshness: ApexDataFreshness
    @Inject lateinit var apexReconciliation: ApexReconciliation

    companion object {
        const val COMMAND_RESPONSE_TIMEOUT = 5000L
        const val SINGLE_VALUE_RESPONSE_TIMEOUT = 10000L
        const val COMPLEX_VALUE_RESPONSE_TIMEOUT = 30000L

        const val USED_BASAL_PATTERN_INDEX = 7
        const val HEARTBEAT_PERIOD_MINUTES = 2
        // Cannula/insulin changes happen at most a few times a week, not every 2 minutes - no
        // need to poll Fill on every single heartbeat. Throttling also keeps this low-priority
        // read off the BLE link right around a bolus, where it previously raced ongoing comms
        // and forced an unnecessary reconnect (log 1785609761803: Get Fill timeout 12s after a
        // bolus completed, visible to the user as a connection blip in the bolus-entry screen).
        const val FILL_HISTORY_CHECK_INTERVAL_MS = 10 * 60_000L
        val FIRST_SUPPORTED_PROTO = ProtocolVersion.PROTO_4_9
        val LAST_SUPPORTED_PROTO = ProtocolVersion.PROTO_4_12

        const val DAY_MS = 24 * 60 * 60_000L

        // First guess, not a validated figure: a few basal steps' worth (0.025U each), meant to
        // cover connection/timestamp jitter only. Observe-only for now (see onTDDEntry/
        // reconcileCompletedDay) — nothing alarms on this yet, so a too-tight value only means
        // noisier logs, not a false alarm to the user. Revisit once there is field data on what a
        // normal day's jitter actually looks like.
        //
        // The known +7.3%-at-2.05U/h basal-rounding bias (30-minute delivery-schedule reset, see
        // memory apex_basal_delivery_step_sizes_oct07.md) is NOT this tolerance's job any more —
        // ApexReconciliation folds that confirmed behaviour into the expectation itself via
        // ApexBasalRoundingModel, so this constant only has to absorb everything else. The 1-2U/h
        // tier's rounding behaviour is still unconfirmed (same memory) and is deliberately treated
        // as exact rather than guessed — a day spending real time there is only as accurate as that
        // remaining gap allows.
        const val RECONCILIATION_TOLERANCE_UNITS = 0.1
    }

    // Dedicated pool, deliberately NOT Dispatchers.IO. This scope runs blocking pump I/O and hosts
    // the command actor's two loops: a single getValue() can park its thread for ~110s worst case
    // (30s response wait + 50s ensureConnected + 30s retry). On the app-wide IO dispatcher those
    // blockers would compete with every other AAPS module (Nightscout sync alone has 30+ call
    // sites). A dedicated cached pool reproduces the pre-coroutine Thread{}.start() semantics.
    private val apexDispatcher = Executors.newCachedThreadPool { r -> Thread(r, "ApexService-worker") }.asCoroutineDispatcher()
    private val serviceScope = CoroutineScope(SupervisorJob() + apexDispatcher)

    // Phase 2: the single owner of pump command traffic (replaces commandLock + the getValueResult/
    // commandResponse holders + wait/notifyAll + runGetThread). Built in onCreate() once the @Inject
    // fields it needs are populated. Retry-after-reconnect stays in getValue()/executeWithResponse()
    // (see retryReconnectInFlight), NOT in the actor — the actor's single consumer must stay free to
    // service onConnect()'s own handshake reads while a reconnect is in progress.
    private lateinit var commandActor: ApexCommandActor

    private val linkWatchdogs = ApexLinkWatchdogs(
        scope = serviceScope,
        heartbeatSilenceMs = HEARTBEAT_PERIOD_MINUTES * 3 * 60000L,
        unreachableAfterMs = 120000L,
        onHeartbeatSilence = {
            aapsLogger.error(LTag.PUMPCOMM, "Heartbeat watchdog: no heartbeat for ${HEARTBEAT_PERIOD_MINUTES * 3} min, forcing reconnect")
            trace("watchdog.heartbeatSilence.fire")
            disconnect(isReconnect = true, force = true)
        },
        onUnreachable = {
            notificationManager.post(
                NotificationId.PUMP_UNREACHABLE,
                rh.gs(R.string.error_pump_unreachable),
                level = NotificationLevel.URGENT
            )
            aapsLogger.error(LTag.PUMP, "Pump unreachable!")
        },
    )
    private var heartbeatJob: Job? = null
    private var fillStaleNotificationPosted = false

    private var lastBolusDateTime = DateTime(0)
    private val lastConnectedFlow = MutableStateFlow(System.currentTimeMillis())
    @Volatile private var cancelRequested = false

    // Set while getValue()/executeWithResponse() runs its own reconnect-and-retry. Read by
    // onConnect() (skip the handshake re-sync) and spawnLoop() (suppress a competing reconnect).
    // Was `doNotReconnect` before the Phase 2 actor cutover.
    @Volatile private var retryReconnectInFlight = false

    /**
     * Phase 3 Part 2 (step 2.7): the single source of connection state — replaces
     * manualDisconnect, connectionFinished, stopConnectionRequested and connectionId, all deleted
     * this step. See LinkState.kt.
     */
    private val _linkState = MutableStateFlow<LinkState>(LinkState.Idle)
    val linkState: StateFlow<LinkState> = _linkState.asStateFlow()

    private fun linkEvent(event: LinkEvent) {
        val now = System.currentTimeMillis()
        var from: LinkState = LinkState.Idle
        val to = _linkState.updateAndGet { cur -> from = cur; LinkTransitions.next(cur, event, now) }
        if (from != to) trace("link.transition", "from=${from.traceName} to=${to.traceName} event=${event::class.simpleName}")
        else if (event is LinkEvent.HandshakeSucceeded) trace("link.unexpected", "event=HandshakeSucceeded in=${from.traceName}")
    }

    // Tracks whether we've already sent UpdateUsedBasalProfile for USED_BASAL_PATTERN_INDEX
    // to avoid re-sending on every heartbeat while pump returns stale currentBasalPattern.
    private var pendingBasalPatternIndex: Int = -1

    // Zombie connection detector: GATT stays "connected" but pump stops responding.
    // Each heartbeat that fails getStatus increments this; success or reconnect resets it.
    // After 3 consecutive failures we force a reconnect to break the zombie state.
    private var consecutiveHeartbeatTimeouts = 0

    // Preference polling: track last-seen values to detect changes made while service is running.
    // EventPreferenceChange does not exist in 4.0; we check on each heartbeat instead.
    private var lastKnownSerial = ""
    private var lastKnownFwVer = ""
    private var lastKnownMaxBolus = 0.0
    private var lastKnownMaxBasal = 0.0
    private var lastKnownAlarmType = ""
    private var lastKnownAlarmLength = ""
    private var lastKnownBolusSpeed = ""
    private var lastKnownCalcBatteryType = ""
    private var lastKnownBatteryLow = 0.0
    private var lastKnownBatteryHigh = 0.0
    private var lastKnownCalculateBattery = false

    // Phase 3 Part 2 (step 2.2): the `connectionStatus` check in ApexPumpPlugin.isConnected()/
    // isConnecting() stays alongside this — LinkDown arrives through an async collector, so there
    // is a window of milliseconds where BLE is already down but linkState is still Ready.
    val isReadyForExecutingCommands: Boolean get() = linkState.value is LinkState.Ready

    /**
     * Phase 3 Part 2 (step 2.7): state snapshot in a fixed key order so occurrences can be counted
     * with sort|uniq. mDis, conFin, stopReq and loop are gone — the `link=` key (linkState) is now
     * the only source of truth for all four. See [ApexTrace] and doc/APEX_CONCURRENCY_REWRITE_PLAN.md.
     */
    private val traceState: String
        get() = "ble=${apexBluetooth.status.name}" +
            " noRec=${retryReconnectInFlight.i}" +
            " bolus=${pump.inProgressBolus?.let { if (it.lockHistory) "locking" else "open" } ?: "-"}" +
            " unconf=${if (pump.unconfirmedBolusSend != null) "y" else "-"}" +
            " link=${_linkState.value.traceName}"

    private val Boolean.i get() = if (this) 1 else 0

    private fun trace(event: String, detail: String = "") = apexTrace.event(event, traceState, detail)

    val lastConnected: Long
        get() = if (connectionStatus != ApexBluetooth.Status.CONNECTED) {
            lastConnectedFlow.value
        } else System.currentTimeMillis()

    private val cannotBeReconnected: Boolean
        get() =
            apexBluetooth.status != ApexBluetooth.Status.CONNECTED || // if pump was disconnected
            retryReconnectInFlight || // if some command has already requested reconnect
            linkState.value !is LinkState.Ready || // if driver is initializing
            pump.inProgressBolus?.lockHistory == true // if driver is listening to bolus progress

    // Retry-after-reconnect orchestration. Deliberately NOT inside the actor: ensureConnected()
    // must run on THIS caller thread (not the actor's single consumer), so onConnect()'s own
    // handshake reads — which now also go through the actor — can be serviced while we wait for the
    // reconnect. retryReconnectInFlight makes onConnect() skip its getStatus/getBoluses re-sync and
    // stops spawnLoop() launching a competing reconnect, exactly as doNotReconnect did before.
    private fun getValueInternal(value: GetValue.Value, noOptimizations: Boolean = false): List<PumpObjectModel>? {
        val firstTry = fetchViaActor(value)
        if (firstTry != null || noOptimizations || cannotBeReconnected) return firstTry
        trace("retry.reconnect.begin", "op=getValue ${value.name}")
        retryReconnectInFlight = true
        status.addAction(ApexDriverStatus.Action.Reconnecting, R.string.action_reconnecting)
        disconnect(true)

        if (!ensureConnected()) {
            trace("retry.reconnect.timeout", "op=getValue ${value.name}")
            aapsLogger.error(LTag.PUMPCOMM, "Get ${value.name} | Timed out waiting for reconnection")
            status.removeAction(ApexDriverStatus.Action.Reconnecting)
            retryReconnectInFlight = false
            return null
        }

        status.removeAction(ApexDriverStatus.Action.Reconnecting)
        retryReconnectInFlight = false
        return fetchViaActor(value)
    }

    private fun fetchViaActor(value: GetValue.Value): List<PumpObjectModel>? {
        status.addAction(ApexDriverStatus.Action.FallbackGettingValue, rh.gs(R.string.action_fallback_getting_obj, value.name))
        try {
            aapsLogger.debug(LTag.PUMPCOMM, "Get ${value.name} | Waiting for response")
            val result = awaitActor { commandActor.fetch(value) }
            aapsLogger.debug(LTag.PUMPCOMM, "Get ${value.name} | ${if (result == null) "Timed out" else "Completed"}")
            return result
        } finally {
            status.removeAction(ApexDriverStatus.Action.FallbackGettingValue)
        }
    }

    /**
     * Bridges the synchronous public API onto the actor's suspend one.
     *
     * Runs in [serviceScope]'s context deliberately, NOT a bare `runBlocking {}`: a bare one is its
     * own root job, so `onDestroy()`'s `serviceScope.cancel()` would kill the actor coroutine that
     * owns this request's timeout while leaving the caller thread blocked on a reply that can now
     * never arrive — a permanently stuck CommandQueue thread. As a child of [serviceScope] the
     * cancellation reaches us instead, and callers get the same null they get from any other
     * failure rather than an exception thrown out of a plain (non-coroutine) method.
     */
    private fun <T> awaitActor(block: suspend () -> T): T? =
        try {
            runBlocking(serviceScope.coroutineContext) { block() }
        } catch (_: CancellationException) {
            aapsLogger.debug(LTag.PUMPCOMM, "Actor request cancelled (service shutting down)")
            null
        }

    fun getValue(value: GetValue.Value, noOptimizations: Boolean = false): List<PumpObjectModel>? {
        freshness.onAttempt(value)
        val linkWasUp = connectionStatus == ApexBluetooth.Status.CONNECTED
        val result = getValueInternal(value, noOptimizations)
        when {
            result != null -> freshness.onSuccess(value)
            linkWasUp -> freshness.onFailure(value)
            else -> freshness.onSkippedLinkDown(value)
        }
        return result
    }

    private fun executeWithResponse(command: DeviceCommand, noOptimizations: Boolean = false): CommandResponse? {
        val firstTry = executeViaActor(command)
        if (firstTry != null || noOptimizations || cannotBeReconnected) return firstTry
        trace("retry.reconnect.begin", "op=$command")
        retryReconnectInFlight = true
        status.addAction(ApexDriverStatus.Action.Reconnecting, R.string.action_reconnecting)
        disconnect(true)

        if (!ensureConnected()) {
            trace("retry.reconnect.timeout", "op=$command")
            aapsLogger.error(LTag.PUMPCOMM, "$command | Timed out waiting for reconnection")
            status.removeAction(ApexDriverStatus.Action.Reconnecting)
            retryReconnectInFlight = false
            return null
        }

        status.removeAction(ApexDriverStatus.Action.Reconnecting)
        retryReconnectInFlight = false
        return executeViaActor(command)
    }

    private fun executeViaActor(command: DeviceCommand): CommandResponse? {
        status.addAction(ApexDriverStatus.Action.FallbackExecutingCommand, rh.gs(R.string.action_fallback_executing_obj, command.toString()))
        try {
            aapsLogger.debug(LTag.PUMPCOMM, "$command | Waiting for response")
            val result = awaitActor { commandActor.execute(command) }
            aapsLogger.debug(LTag.PUMPCOMM, "$command | ${if (result == null) "Timed out" else "Completed"}")
            return result
        } finally {
            status.removeAction(ApexDriverStatus.Action.FallbackExecutingCommand)
        }
    }

    // Phase 3 Part 2 (step 2.6): stays non-suspend — callers are synchronous. awaitActor() already
    // runs in serviceScope's context, so onDestroy() still unblocks it. No behaviour change, except
    // the return comes up to 500ms sooner (no more fixed 500ms poll interval).
    private fun ensureConnected(): Boolean =
        awaitActor { withTimeoutOrNull(50_000) { linkState.first { it is LinkState.Ready } } } != null

    override fun onCreate() {
        super.onCreate()
        aapsLogger.debug(LTag.PUMP, "Service created")
        apexBluetooth.setCallback(this)

        // Build the command actor now that @Inject fields are populated, and start its two loops
        // (request consumer + inbound dispatcher). It consumes ApexBluetooth.incoming, so from here
        // on the callback's onPumpCommand() is a no-op — see onPumpCommand() below.
        commandActor = ApexCommandActor(
            io = apexBluetooth,
            scope = serviceScope,
            buildGetValue = { value -> GetValue(apexDeviceInfo, value) },
            parseObject = ::parseInboundFrame,
            isEmptyResult = ::isEmptyBolusHistoryMarker,
            onUnsolicited = { obj -> serviceScope.launch { processObject(obj) } },
            onBolusProgress = ::onBolusProgress,
            onBolusCompleted = ::onBolusCompleted,
            isLinkUp = { connectionStatus == ApexBluetooth.Status.CONNECTED },
        )
        commandActor.start()

        // Phase 3 Part 1: the BLE link's own drop signal, next to the GATT callback. `connected` is
        // backed by a StateFlow that starts false, so drop(1) skips the replay of the current value.
        serviceScope.launch { apexBluetooth.connected.drop(1).filter { !it }.collect { linkEvent(LinkEvent.LinkDown) } }

        // Initialize preference polling baseline (EventPreferenceChange not available in 4.0).
        lastKnownSerial = preferences.get(ApexStringKey.SerialNumber)
        lastKnownFwVer = preferences.get(ApexStringKey.FirmwareVer)
        lastKnownMaxBolus = preferences.get(ApexDoubleKey.MaxBolus)
        lastKnownMaxBasal = preferences.get(ApexDoubleKey.MaxBasal)
        lastKnownAlarmType = preferences.get(ApexStringKey.AlarmSignalType)
        lastKnownAlarmLength = preferences.get(ApexStringKey.AlarmSoundLength)
        lastKnownBolusSpeed = preferences.get(ApexStringKey.BolusSpeed)
        lastKnownCalcBatteryType = preferences.get(ApexStringKey.CalcBatteryType)
        lastKnownBatteryLow = preferences.get(ApexDoubleKey.BatteryLowVoltage)
        lastKnownBatteryHigh = preferences.get(ApexDoubleKey.BatteryHighVoltage)
        lastKnownCalculateBattery = preferences.get(ApexBooleanKey.CalculateBatteryPercentage)

        // Handle system-level BT disconnect broadcasts that may not fire GATT callback
        rxBus.toFlow(EventBTChange::class)
            .collectResilient(serviceScope, aapsLogger, LTag.PUMPCOMM, start = CoroutineStart.UNDISPATCHED) { event ->
                if (event.state == EventBTChange.Change.DISCONNECT &&
                    preferences.get(ApexStringKey.BluetoothAddress) == event.deviceAddress &&
                    apexBluetooth.status != ApexBluetooth.Status.DISCONNECTED
                ) {
                    aapsLogger.debug(LTag.PUMPCOMM, "System BT disconnect received for pump, forcing reconnect")
                    apexBluetooth.disconnect()
                    onDisconnect()
                }
            }

        pump.serialNumber = apexDeviceInfo.serialNumber

        registerReceiver(screenOnReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))
        registerReceiver(adapterStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
    }

    override fun onDestroy() {
        aapsLogger.debug(LTag.PUMP, "Service destroyed")
        commandActor.stop()
        serviceScope.cancel()
        unregisterReceiver(screenOnReceiver)
        unregisterReceiver(adapterStateReceiver)
        disconnect()
        apexDispatcher.close()
        apexBluetooth.shutdown()
        super.onDestroy()
    }

    private fun onSerialChanged() {
        val newSerial = preferences.get(ApexStringKey.SerialNumber)
        aapsLogger.debug(LTag.PUMP, "Serial number changed to: $newSerial")
        pump.serialNumber = apexDeviceInfo.serialNumber
        if (apexBluetooth.status != ApexBluetooth.Status.DISCONNECTED) {
            aapsLogger.debug(LTag.PUMP, "Disconnecting due to serial number change")
            disconnect()
        }
        preferences.put(ApexStringKey.BluetoothAddress, "")
        aapsLogger.debug(LTag.PUMP, "Starting reconnection with new serial number")
        startConnection()
    }

    private fun onFwVerChanged() {
        if (apexBluetooth.status != ApexBluetooth.Status.DISCONNECTED) disconnect()
        startConnection()
    }

    private fun onBatteryStuffChanged() {
        getStatus("ApexService-onBatteryStuffChanged", force = true)
    }

    //////// Public methods

    fun checkPump(caller: String, optimize: Boolean = false): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "checkPump - $caller")

        try {
            status.addAction(ApexDriverStatus.Action.CheckingPump, R.string.action_checking_pump)
            return getStatus("ApexService-checkPump", optimize)
        } finally {
            status.removeAction(ApexDriverStatus.Action.CheckingPump)
        }
    }

    fun syncDateTime(caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "syncDateTime - $caller")

        status.addAction(ApexDriverStatus.Action.UpdatingDateTime, R.string.action_updating_dt)
        val now = DateTime.now()
        val cmd = SyncDateTime(apexDeviceInfo, now)
        aapsLogger.debug(LTag.PUMPCOMM, "Sending SyncDateTime: $cmd with serial ${apexDeviceInfo.serialNumber}")
        aapsLogger.debug(LTag.PUMPCOMM, "SyncDateTime payload: ${cmd.additionalData.toHex()} (YY=${now.year % 100} MM=${now.monthOfYear} DD=${now.dayOfMonth} HH=${now.hourOfDay} mm=${now.minuteOfHour} ss=${now.secondOfMinute})")
        val response = executeWithResponse(cmd, noOptimizations = true)
        status.removeAction(ApexDriverStatus.Action.UpdatingDateTime)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[syncDateTime caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        aapsLogger.debug(LTag.PUMPCOMM, "SyncDateTime response: code=${response.code.name}, rawData=${response.command.objectData.toHex()}")
        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to sync time: ${response.code.name}")
            return false
        }

        return true
    }

    fun requestHeartbeat(caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "requestHeartbeat - $caller")
        aapsLogger.debug(LTag.PUMPCOMM, "requestHeartbeat: pump.firmwareVersion = ${pump.firmwareVersion}, atleastProto4.10 = ${pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_10)}")

        if (pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_10) != true) {
            aapsLogger.warn(LTag.PUMPCOMM, "requestHeartbeat isn't supported yet.")
            return true
        }

        status.addAction(ApexDriverStatus.Action.RequestingHeartbeat, R.string.action_requesting_heartbeat)
        val response = executeWithResponse(RequestHeartbeat(apexDeviceInfo, HEARTBEAT_PERIOD_MINUTES), noOptimizations = true)
        status.removeAction(ApexDriverStatus.Action.RequestingHeartbeat)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[requestHeartbeat caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to notify about connection: ${response.code.name}")
            return false
        }

        return true
    }

    fun bolus(dbi: DetailedBolusInfo, caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "bolus - $caller")
        cancelRequested = false  // reset stale flag from any previous bolus
        trace("bolus.request", "dose=${dbi.insulin} type=${dbi.bolusType}")
        if (pump.inProgressBolus != null) {
            aapsLogger.error(LTag.PUMPCOMM, "[bolus caller=$caller] Bolus already in progress, refusing new bolus")
            trace("bolus.refuse", "reason=alreadyInProgress")
            return false
        }
        // A previous Bolus command's ACK never arrived (BLE timeout) and its worst-case delivery
        // window hasn't elapsed yet. The pump may still be delivering that earlier dose — sending
        // a new one now would either get a genuinely confusing Invalid rejection or, worse, start
        // stacking on top of a bolus we don't know is running. Refuse without touching the BLE link.
        pump.unconfirmedBolusSend?.let { pending ->
            if (System.currentTimeMillis() < pending.deadlineMs) {
                aapsLogger.error(
                    LTag.PUMPCOMM,
                    "[bolus caller=$caller] Previous ${pending.requestedDose}U bolus command (sent ${DateTime(pending.sentAt)}) was never " +
                        "confirmed by the pump and may still be delivering; refusing new bolus until ${DateTime(pending.deadlineMs)} or history confirms"
                )
                trace("bolus.refuse", "reason=unconfirmedPriorSend prior=${pending.requestedDose} ageMs=${System.currentTimeMillis() - pending.sentAt}")
                createPendingConfirmationAlarm(pending.requestedDose)
                return false
            }
            aapsLogger.warn(LTag.PUMPCOMM, "[bolus caller=$caller] Unconfirmed ${pending.requestedDose}U bolus send from ${DateTime(pending.sentAt)} expired without confirmation, clearing")
            pump.unconfirmedBolusSend = null
        }
        if (dbi.insulin > pump.maxBolus) {
            aapsLogger.error(LTag.PUMP, "[bolus caller=$caller] Requested ${dbi.insulin}U is greater than maximum set ${pump.maxBolus}")
            return false
        }

        val doseRaw = (dbi.insulin / 0.025).roundToInt()
        // Include current-millisecond offset so two boluses starting in the same minute
        // get different temporaryIds. The pump stores boluses at second :59 of the minute;
        // the matching condition (delta <= 1000ms) still holds since ms offset is 0–999.
        val now = System.currentTimeMillis()
        val temporaryId = DateTime(now).withSecondOfMinute(59).withMillisOfSecond((now % 1000).toInt()).millis

        val action = if (dbi.bolusType == BS.Type.SMB)
            ApexDriverStatus.Action.SettingMicroBolus
        else
            ApexDriverStatus.Action.SettingBolus

        if (!checkPump("ApexService-bolus", optimize = true)) return false

        if (cancelRequested) {
            cancelRequested = false
            aapsLogger.debug(LTag.PUMPCOMM, "[bolus caller=$caller] Cancelled before BLE send (cancel pressed during checkPump)")
            return false
        }

        // Take the speed the pump itself reports (checkPump() above just refreshed StatusV1).
        // ApexStringKey.BolusSpeed is only ever pushed to the pump, never read back, so it
        // silently desyncs when the speed is changed on the pump itself. A stale "Standard"
        // against a pump running Low makes this deadline 5x too short, which force-fails a bolus
        // that is still delivering (log 1784731474522: 4.9U aborted at 3.6U).
        // When the speed is unknown, assume the slowest: an over-long deadline only delays
        // clearing a leaked flag, an under-long one aborts a live bolus.
        val speed = pump.lastV1?.deliverySpeed
            ?: BolusDeliverySpeed.entries.find { it.name == preferences.get(ApexStringKey.BolusSpeed) }
        val stepSeconds = if (speed == BolusDeliverySpeed.Standard) 1L else 5L
        val deliveryDeadlineMs = now + ((dbi.insulin / 0.025).toLong() * stepSeconds + 120L) * 1000L

        status.addAction(action, rh.gs(
            if (dbi.bolusType == BS.Type.SMB)
                R.string.action_setting_smb
            else
                R.string.action_setting_bolus,
            dbi.insulin,
        ))
        pump.unconfirmedBolusSend = ApexPump.UnconfirmedBolusSend(dbi.insulin, now, deliveryDeadlineMs)
        val response = executeWithResponse(Bolus(apexDeviceInfo, doseRaw), noOptimizations = true)
        status.removeAction(action)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[bolus caller=$caller] Timed out while trying to communicate with the pump; pump may still receive/deliver it")
            trace("bolus.ackLost", "dose=${dbi.insulin} deadlineMs=$deliveryDeadlineMs")
            return false
        }

        // Any definitive response (Accepted or Invalid) resolves the ambiguity from this send.
        pump.unconfirmedBolusSend = null

        if (response.code == CommandResponse.Code.Invalid) {
            if (pump.inProgressBolus != null) {
                aapsLogger.warn(LTag.PUMPCOMM, "[caller=$caller] Pump rejected bolus: bolus already delivering")
                trace("bolus.reject", "code=Invalid interpreted=alreadyDelivering")
            } else {
                aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Cannot begin bolus: pump in special mode")
                trace("bolus.reject", "code=Invalid interpreted=specialMode")
                createSpecialModeAlarm()
            }
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to begin bolus: ${response.code.name}")
            // The native app distinguishes a `declined` code from `invalid` (see
            // doc/APEX_NATIVE_APP_ENUMS.md, enum sO); we have no byte value for it, so it lands
            // in Code.Unknown. Capture the raw byte so a field log can pin it down.
            trace("bolus.reject", "code=${response.code.name} raw=0x${(response.command.objectData[0].toInt() and 0xFF).toString(16)}")
            return false
        }

        // Cancel was pressed while the Bolus BLE command was in-flight or just after ACK,
        // before inProgressBolus was set. Send CancelBolus immediately — delivery is already
        // starting on the pump. The partial delivery (if any) will be synced via getBoluses().
        if (cancelRequested) {
            cancelRequested = false
            aapsLogger.debug(LTag.PUMPCOMM, "[bolus caller=$caller] Cancel requested during Bolus BLE — sending CancelBolus immediately")
            status.addAction(ApexDriverStatus.Action.CancelingBolus, R.string.action_canceling_bolus)
            executeWithResponse(CancelBolus(apexDeviceInfo))
            status.removeAction(ApexDriverStatus.Action.CancelingBolus)
            return false
        }

        var syncResult = false
        serviceScope.launch {
            syncResult = pumpSync.addBolusWithTempId(
                timestamp = dbi.timestamp,
                amount = PumpInsulin(dbi.insulin),
                temporaryId = temporaryId,
                type = dbi.bolusType,
                pumpSerial = apexDeviceInfo.serialNumber,
                pumpType = PumpType.APEX_TRUCARE_III,
            )
            aapsLogger.debug(LTag.PUMP, "Initial bolus [${dbi.insulin}U] sync succeeded? $syncResult")
        }

        bolusProgressData.start(insulin = dbi.insulin, isSMB = dbi.bolusType == BS.Type.SMB)
        // deliveryDeadlineMs was computed pre-send from the pump-reported speed (see above) so it
        // could also serve as the unconfirmedBolusSend deadline; reused here for inProgressBolus.
        pump.inProgressBolus = ApexPump.InProgressBolus(
            requestedDose = dbi.insulin,
            temporaryId = temporaryId,
            detailedBolusInfo = dbi,
            lockHistory = true,
            deadlineMs = deliveryDeadlineMs,
        )
        trace("bolus.accepted", "dose=${dbi.insulin} speed=${speed?.name ?: "unknown"} budgetMs=${deliveryDeadlineMs - now}")

        return true
    }

    // ponytail: no extendedBolus() — ApexPumpPlugin.setExtendedBolus() reports "not supported",
    // so nothing could ever call it. Re-add together with the plugin override, not before.

    fun temporaryBasal(dose: Double, durationMinutes: Int, type: PumpSync.TemporaryBasalType? = null, caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "temporaryBasal - $caller")
        if (dose > pump.maxBasal) {
            aapsLogger.error(LTag.PUMP, "[temporaryBasal caller=$caller] Requested ${dose}U is greater than maximum set ${pump.maxBasal}U")
            return false
        }

        val doseRaw = (dose / 0.025).roundToInt()

        val durationRaw = durationMinutes / 15
        if (durationMinutes % 15 > 0) aapsLogger.warn(LTag.PUMPCOMM, "[temporaryBasal caller=$caller] Bolus duration is not aligned to 15 minute steps! Rounded down.")

        if (!checkPump("ApexService-temporaryBasal", optimize = true)) return false

        status.addAction(
            ApexDriverStatus.Action.SettingTBR,
            rh.gs(R.string.action_setting_tbr, dose, durationMinutes)
        )
        val response = executeWithResponse(TemporaryBasal(apexDeviceInfo, true, durationRaw, doseRaw))
        status.removeAction(ApexDriverStatus.Action.SettingTBR)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[temporaryBasal caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to start temporary basal: ${response.code.name}")
            return false
        }

        val id = System.currentTimeMillis()
        serviceScope.launch {
            pumpSync.syncTemporaryBasalWithPumpId(
                timestamp = id,
                pumpId = id,
                pumpType = PumpType.APEX_TRUCARE_III,
                pumpSerial = apexDeviceInfo.serialNumber,
                rate = PumpRate(dose),
                duration = durationMinutes.toLong() * 60 * 1000,
                isAbsolute = true,
                type = type,
            )
        }

        if (type == PumpSync.TemporaryBasalType.EMULATED_PUMP_SUSPEND) {
            aapsLogger.debug(LTag.PUMP, "Emulated pump suspend detected - disconnecting pump after the queue ends.")
            onEmulatedSuspend()
        }

        aapsLogger.debug(LTag.PUMP, "Started TBR ${dose}U for ${durationMinutes}min by $caller")
        getStatus("ApexService-temporaryBasal")
        return true
    }

    fun cancelBolus(caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "cancelBolus - $caller")
        cancelRequested = true  // stop bolus() if checkPump() is still running

        pump.inProgressBolus?.let {
            // Communication would take longer than just finishing the bolus.
            if (it.requestedDose - it.currentDose < 0.10) {
                aapsLogger.debug(LTag.PUMPCOMM, "[cancelBolus caller=$caller] Skipping, progress ${it.currentDose} / ${it.requestedDose} U")
                return@cancelBolus true
            }
        } ?: return true  // bolus not started yet; cancelRequested will stop bolus() after checkPump()

        cancelRequested = false  // bolus is in progress; handle via CancelBolus BLE command
        status.addAction(ApexDriverStatus.Action.CancelingBolus, R.string.action_canceling_bolus)
        val response = executeWithResponse(CancelBolus(apexDeviceInfo))
        status.removeAction(ApexDriverStatus.Action.CancelingBolus)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[cancelBolus caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to cancel bolus: ${response.code.name}")
            return false
        }

        onBolusFailed(true)
        getStatus("ApexService-cancelBolus")
        return true
    }

    fun cancelTemporaryBasal(caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "cancelTemporaryBasal - $caller")

        status.addAction(ApexDriverStatus.Action.CancelingTBR, R.string.action_canceling_tbr)
        val response = executeWithResponse(CancelTemporaryBasal(apexDeviceInfo))
        status.removeAction(ApexDriverStatus.Action.CancelingTBR)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[cancelTemporaryBasal caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to cancel temporary basal: ${response.code.name}")
            return false
        }

        val stop = System.currentTimeMillis()
        serviceScope.launch {
            pumpSync.syncStopTemporaryBasalWithPumpId(
                timestamp = stop,
                endPumpId = stop,
                pumpType = PumpType.APEX_TRUCARE_III,
                pumpSerial = apexDeviceInfo.serialNumber,
            )
        }

        getStatus("ApexService-cancelTBR")
        return true
    }

    fun updateSettings(caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "updateSettings - $caller")

        status.addAction(ApexDriverStatus.Action.UpdatingSettings, R.string.action_updating_settings)
        val alarmType = AlarmType.valueOf(preferences.get(ApexStringKey.AlarmSignalType))
        val alarmLength = AlarmLength.valueOf(preferences.get(ApexStringKey.AlarmSoundLength))
        val maxBolus = (preferences.get(ApexDoubleKey.MaxBolus) / 0.025).roundToInt()
        val maxBasal = (preferences.get(ApexDoubleKey.MaxBasal) / 0.025).roundToInt()
        val bolusSpeed = BolusDeliverySpeed.entries.find { it.name == preferences.get(ApexStringKey.BolusSpeed) }
            ?: BolusDeliverySpeed.Standard
        // Always use V1 settings command (0x32) — verified against fw 4.12 HCI logs.
        // UpdateSettingsV2 (0x34) was wrong: in fw 4.12 the 0x34 command is "activate profile",
        // not a settings update. V1 works on all supported protocol versions.
        val command = pump.lastV1!!.toUpdateSettingsV1(
            apexDeviceInfo,
            alarmLength,
            alarmType = alarmType,
            maxSingleBolus = maxBolus,
            maxBasalRate = maxBasal,
            enableAdvancedBolus = false,
            bolusSpeed = bolusSpeed,
        )
        val response = executeWithResponse(command)
        status.removeAction(ApexDriverStatus.Action.UpdatingSettings)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[updateSettings caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            // Skip UpdateSettings error for fw 1.1 - returns Invalid
            if (pump.firmwareVersion?.firmwareMajor == 1 && pump.firmwareVersion?.firmwareMinor == 1) {
                aapsLogger.warn(LTag.PUMPCOMM, "[caller=$caller] UpdateSettings returned Invalid for fw 1.1 (skipping, not critical)")
                return true
            }
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to update settings: ${response.code.name}")
            return false
        }

        return true
    }

    fun updateSystemState(suspend: Boolean, caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "updateSystemState - $caller")

        status.addAction(ApexDriverStatus.Action.UpdatingSystemState, R.string.action_updating_sys_state)
        val response = executeWithResponse(UpdateSystemState(apexDeviceInfo, suspend))
        status.removeAction(ApexDriverStatus.Action.UpdatingSystemState)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[updateSystemState caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to update system state: ${response.code.name}")
            return false
        }

        return true
    }

    fun updateBasalPatternIndex(id: Int, caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "updateBasalPatternIndex - $caller")

        status.addAction(ApexDriverStatus.Action.SettingBasalProfileIndex, R.string.action_setting_basal_no)
        var proto411 = pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) == true
        var response = executeWithResponse(UpdateUsedBasalProfile(apexDeviceInfo, id, proto411Plus = proto411))

        // Fallback: if got Invalid response, try opposite format
        if (response != null && response.code == CommandResponse.Code.Invalid) {
            if (proto411) {
                // proto4.11+ (0x34) failed, retry with proto4.10 format (0x04)
                aapsLogger.warn(LTag.PUMPCOMM, "[updateBasalPatternIndex caller=$caller] proto4.11 format (0x34) returned Invalid, retrying with proto4.10 format (0x04)")
                proto411 = false
                response = executeWithResponse(UpdateUsedBasalProfile(apexDeviceInfo, id, proto411Plus = false))
            } else {
                // proto4.10 (0x04) failed, retry with proto4.11+ format (0x34)
                aapsLogger.warn(LTag.PUMPCOMM, "[updateBasalPatternIndex caller=$caller] proto4.10 format (0x04) returned Invalid, retrying with proto4.11 format (0x34)")
                proto411 = true
                response = executeWithResponse(UpdateUsedBasalProfile(apexDeviceInfo, id, proto411Plus = true))
            }
        }

        status.removeAction(ApexDriverStatus.Action.SettingBasalProfileIndex)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[updateBasalPatternIndex caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to update basal pattern index: ${response.code.name}")
            return false
        }

        if (!commandQueue.isRunning(Command.CommandType.BASAL_PROFILE) && "ApexPumpPlugin" !in caller) {
            aapsLogger.debug(LTag.PUMPCOMM, "Firing profile change requested event")
            rxBus.send(EventProfileChangeRequested())
        }
        return true
    }

    fun updateCurrentBasalPattern(doses: List<Double>, caller: String): Boolean {
        require(doses.size == 48)

        aapsLogger.debug(LTag.PUMPCOMM, "updateCurrentBasalPattern - $caller")

        status.addAction(ApexDriverStatus.Action.SettingBasalProfileContents, R.string.action_setting_basal_profile)
        val response = executeWithResponse(UpdateBasalProfileRates(
            apexDeviceInfo,
            doses.map { (it / 0.025).roundToInt() }
        ))
        status.removeAction(ApexDriverStatus.Action.SettingBasalProfileContents)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[updateCurrentBasalPattern caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        if (response.code != CommandResponse.Code.Accepted) {
            aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Failed to update basal profile rates: ${response.code.name}")
            return false
        }

        return true
    }

    fun getTDDs(caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "getTDDs - $caller")

        if (pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) != true) {
            aapsLogger.warn(LTag.PUMPCOMM, "TDDs are unreliable on 6.25 and older!")
            return false
        }

        status.addAction(ApexDriverStatus.Action.GettingTDDs, R.string.action_getting_tdds)
        val response = getValue(GetValue.Value.TDDs)
        status.removeAction(ApexDriverStatus.Action.GettingTDDs)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[getTDDs caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        return true
    }

    /**
     * Read cannula-fill/reservoir-load history so [onFillEntry] can log a precise
     * INSULIN_CHANGE/CANNULA_CHANGE, replacing the reservoir-level-delta guess in
     * [onReservoirChanged] on firmware that supports it (see that function's proto gate).
     */
    fun getFillHistory(caller: String): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "getFillHistory - $caller")

        if (!preferences.get(ApexBooleanKey.FetchFillHistory)) {
            freshness.markAvailability(GetValue.Value.Fill, ApexDataFreshness.Availability.Disabled)
            aapsLogger.debug(LTag.PUMPCOMM, "getFillHistory - skipped, disabled in settings")
            return true
        }

        if (pump.inProgressBolus?.lockHistory == true) {
            aapsLogger.debug(LTag.PUMPCOMM, "getFillHistory - skipped, bolus in progress")
            return true
        }

        val since = freshness.msSinceLastSuccess(GetValue.Value.Fill)
        if (since != null && since < FILL_HISTORY_CHECK_INTERVAL_MS) return true

        if (pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) != true) {
            freshness.markAvailability(GetValue.Value.Fill, ApexDataFreshness.Availability.Unsupported)
            return false
        }
        freshness.markAvailability(GetValue.Value.Fill, ApexDataFreshness.Availability.Polled)

        // noOptimizations=true: skip getValue()'s force-a-reconnect-and-retry recovery path.
        // That path is meant for commands where a stuck link genuinely needs kicking; for Fill
        // it means EVERY timeout (this pump answers Fill inconsistently - field logs show it
        // failing on nearly every heartbeat) forces a full BLE disconnect/reconnect, which is
        // wildly disproportionate for cannula-change detection and was the actual cause of a
        // reconnect-frequency regression report (logs from 2026-08-02: 15-82 Fill timeouts per
        // session, each one forcing a reconnect cycle - occasionally landing mid-bolus and
        // costing the in-flight command its ACK). A plain failed read here is fine; the next
        // heartbeat tries again naturally.
        val response = getValue(GetValue.Value.Fill, noOptimizations = true)
        if (response == null) {
            aapsLogger.warn(LTag.PUMPCOMM, "[getFillHistory caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        return true
    }

    fun getBoluses(caller: String, isFullHistory: Boolean = false): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "getBoluses - $caller")

        if (pump.inProgressBolus?.lockHistory == true) {
            aapsLogger.info(LTag.PUMPCOMM, "Pump history is locked. Bolus is in progress.")
            return true
        }

        status.addAction(ApexDriverStatus.Action.GettingBoluses, R.string.action_getting_boluses)
        val response = getValue((if (isFullHistory) GetValue.Value.BolusHistory else GetValue.Value.LatestBoluses))
        status.removeAction(ApexDriverStatus.Action.GettingBoluses)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[getBoluses full=$isFullHistory caller=$caller] Timed out while trying to communicate with the pump")
            return false
        }

        return true
    }

    fun getStatus(caller: String, optimize: Boolean = false, force: Boolean = false): Boolean {
        if ("ApexPumpPlugin" in caller) {
            // Otherwise the message "Updating pump status" will stuck.
            serviceScope.launch {
                delay(1000)
                status.updateStatus()
            }
        }

        if (abs(DateTime.now().millis - pump.dateTime.millis) < 25000 && !force) {
            aapsLogger.debug(LTag.PUMPCOMM, "Status is already fresh, skipping unnecessary update.")
            return true
        }

        val hasV2 = pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) == true
        aapsLogger.debug(LTag.PUMPCOMM, "getStatus - $caller | hasV2=$hasV2, firmwareVersion=${pump.firmwareVersion}")

        aapsLogger.debug(LTag.PUMPCOMM, "getStatus - $caller")

        status.addAction(ApexDriverStatus.Action.GettingStatus,
             if (hasV2) rh.gs(R.string.action_getting_status_v, 1)
             else rh.gs(R.string.action_getting_status)
        )
        val responseV1 = getValue(GetValue.Value.StatusV1, noOptimizations = !optimize)
        if (!hasV2 || responseV1 == null) status.removeAction(ApexDriverStatus.Action.GettingStatus)

        if (responseV1 == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[getStatus caller=$caller] V1 | Timed out while trying to communicate with the pump")
            return false
        }

        if (hasV2) {
            status.updateAction(ApexDriverStatus.Action.GettingStatus, rh.gs(R.string.action_getting_status_v, 2))
            val responseV2 = getValue(GetValue.Value.StatusV2, noOptimizations = true)
            status.removeAction(ApexDriverStatus.Action.GettingStatus)

            if (responseV2 == null) {
                aapsLogger.error(LTag.PUMPCOMM, "[getStatus caller=$caller] V2 | Timed out while trying to communicate with the pump")
                return false
            }
        }

        return true
    }

    fun getBasalProfiles(caller: String): Map<Int, List<Double>>? {
        val ret = mutableMapOf<Int, List<Double>>()
        aapsLogger.debug(LTag.PUMPCOMM, "getBasalProfiles - $caller")

        status.addAction(ApexDriverStatus.Action.GettingBasalProfiles, R.string.action_getting_basal)
        val response = getValue(GetValue.Value.BasalProfiles)
        status.removeAction(ApexDriverStatus.Action.GettingBasalProfiles)

        if (response == null) {
            aapsLogger.error(LTag.PUMPCOMM, "[getBasalProfiles caller=$caller] Timed out while trying to communicate with the pump")
            return null
        }

        for (i in response) {
            require(i is BasalProfile)
            ret[i.index] = i.rates.map { it * 0.025 }
        }

        return ret
    }

    //////// Public values

    val connectionStatus: ApexBluetooth.Status
        get() = apexBluetooth.status

    //////// Pump commands handlers

    @Synchronized
    private fun onEmulatedSuspend() {
        serviceScope.launch {
            delay(2500)
            status.updateConnectionState(ApexDriverStatus.ConnectionState.Disconnecting)
            while (commandQueue.size() != 0) {
                aapsLogger.debug(LTag.PUMP, "Waiting for queue to end")
                delay(250)
            }
            aapsLogger.debug(LTag.PUMP, "Disconnecting")
            disconnect()
        }
        SystemClock.sleep(100)
    }

    private fun onBolusProgress(dose: Double) {
        aapsLogger.debug(LTag.PUMPCOMM, "bolus progress $dose")
        pump.inProgressBolus?.let {
            it.currentDose = dose
            val isSMB = it.detailedBolusInfo.bolusType == BS.Type.SMB

            status.updateOrAddAction(
                if (isSMB)
                    ApexDriverStatus.Action.MicroBolusing
                else
                    ApexDriverStatus.Action.Bolusing,
                rh.gs(
                    if (isSMB)
                        R.string.action_bolusing_smb
                    else
                        R.string.action_bolusing,
                    it.currentDose,
                    it.requestedDose
                )
            )

            bolusProgressData.updateProgress(PumpInsulin(dose))
        }
    }

    private fun onBolusCompleted(dose: Double) {
        aapsLogger.debug(LTag.PUMPCOMM, "bolus completed")
        // Stop reasons use the native app's vocabulary (enum iJ: notStopped, done, manualCancel,
        // commandCancel, other) so Phase 3 can adopt it instead of today's cancelled/failed pair.
        trace("bolus.stop", "reason=done delivered=$dose requested=${pump.inProgressBolus?.requestedDose}")
        pump.inProgressBolus?.let {
            it.currentDose = dose
            it.lockHistory = false

            status.removeAction(
                if (it.detailedBolusInfo.bolusType == BS.Type.SMB)
                    ApexDriverStatus.Action.MicroBolusing
                else
                    ApexDriverStatus.Action.Bolusing
            )
            bolusProgressData.completeAndAutoClear()

            // Request new bolus history to fixup bolus ID.
            serviceScope.launch { getBoluses("ApexService-onBolusCompleted") }
        }
    }

    private fun onBolusFailed(cancelled: Boolean = false) {
        aapsLogger.debug(LTag.PUMPCOMM, "bolus failed (cancelled? $cancelled)")
        trace(
            "bolus.stop",
            "reason=${if (cancelled) "manualCancel" else "other"}" +
                " delivered=${pump.inProgressBolus?.currentDose} requested=${pump.inProgressBolus?.requestedDose}"
        )
        pump.inProgressBolus?.let {
            it.lockHistory = false

            status.removeAction(
                if (it.detailedBolusInfo.bolusType == BS.Type.SMB)
                    ApexDriverStatus.Action.MicroBolusing
                else
                    ApexDriverStatus.Action.Bolusing
            )

            if (cancelled) {
                it.cancelled = true
                bolusProgressData.updateProgress(
                    percent = bolusProgressData.state.value?.percent ?: 0,
                    status = TextRef.AndroidRes(R.string.status_bolus_cancelled),
                )
            }

            if (it.currentDose >= 0.025) {
                // Request new bolus history to fixup bolus ID and delivered amount.
                serviceScope.launch { getBoluses("ApexService-onBolusCompleted") }
            } else {
                aapsLogger.debug(LTag.PUMPCOMM, "bolus entirely failed!")
                synchronized(it) {
                    it.failed = true
                    it.notifyAll()
                }
                SystemClock.sleep(100)
                pump.inProgressBolus = null
            }
        }
    }

    private fun onAlarmsChanged(update: ApexPump.StatusUpdate) {
        val prev = update.previous?.alarms
        // Alarm was dismissed
        if (!prev.isNullOrEmpty() && update.current.alarms.isEmpty()) {
            notificationManager.dismiss(NotificationId.PUMP_ERROR)
            notificationManager.dismiss(NotificationId.PUMP_WARNING)
        }

        // New alarms
        if (prev.isNullOrEmpty() && update.current.alarms.isNotEmpty()) {
            var anyUrgent = false

            for (alarm in update.current.alarms) {
                aapsLogger.debug(LTag.PUMPCOMM, "Pump alarm: ${alarm.name} (raw=0x${alarm.raw.toString(16)})")
                val name = when (alarm) {
                    Alarm.NoDosage, Alarm.NoDelivery -> rh.gs(R.string.alarm_occlusion)
                    Alarm.NoReservoir -> rh.gs(R.string.alarm_reservoir_empty)
                    Alarm.DeadBattery -> rh.gs(R.string.alarm_battery_dead)
                    Alarm.LowBattery -> rh.gs(R.string.alarm_w_battery_low)
                    Alarm.LowReservoir -> rh.gs(R.string.alarm_w_reservoir_low)
                    Alarm.EncoderError, Alarm.FRAMError, Alarm.ClockError, Alarm.TimeError,
                    Alarm.TimeAnomalyError, Alarm.MotorAbnormal, Alarm.MotorPowerAbnormal,
                    Alarm.MotorError -> rh.gs(R.string.alarm_hardware_fault, alarm.name)
                    Alarm.Unknown -> rh.gs(R.string.alarm_unknown_error)
                    Alarm.CheckGlucose -> rh.gs(R.string.alarm_check_bg)
                    Alarm.ButtonError -> rh.gs(R.string.alarm_button_error)
                    Alarm.BatteryError -> rh.gs(R.string.alarm_battery_error)
                    Alarm.ResetError -> rh.gs(R.string.alarm_reset_error)
                    Alarm.CommunicationError -> rh.gs(R.string.alarm_communication_error)
                    Alarm.TDDLimitTriggered -> rh.gs(R.string.alarm_tdd_limit)
                    Alarm.BolusOrBasalDoseAbnormal -> rh.gs(R.string.alarm_dose_abnormal)
                    Alarm.ScreenError -> rh.gs(R.string.alarm_screen_error)
                    Alarm.PressureAbnormal -> rh.gs(R.string.alarm_pressure_abnormal)
                    Alarm.ConnectionAnomaly -> rh.gs(R.string.alarm_connection_anomaly)
                    else -> rh.gs(R.string.alarm_unknown_error_name, alarm.name)
                }
                val isUrgent = when (alarm) {
                    Alarm.LowBattery, Alarm.LowReservoir, Alarm.CheckGlucose,
                    Alarm.ButtonError, Alarm.TDDLimitTriggered,
                    Alarm.ScreenError, Alarm.ConnectionAnomaly -> false
                    else -> true
                }
                if (isUrgent) anyUrgent = true

                notificationManager.post(
                    if (isUrgent) NotificationId.PUMP_ERROR else NotificationId.PUMP_WARNING,
                    rh.gs(R.string.alarm_label, name),
                    level = if (isUrgent) NotificationLevel.URGENT else NotificationLevel.NORMAL
                )
                serviceScope.launch {
                    pumpSync.insertAnnouncement(
                        error = rh.gs(R.string.alarm_label, name),
                        pumpType = PumpType.APEX_TRUCARE_III,
                        pumpSerial = apexDeviceInfo.serialNumber,
                    )
                }
            }

            if (anyUrgent && pump.isBolusing) {
                // Pump sends early heartbeat while bolusing if there's an error while bolusing.
                aapsLogger.error(LTag.PUMP, "Bolus has failed!")
                serviceScope.launch { onBolusFailed() }
            }
        }
    }

    private fun onBasalChanged(update: ApexPump.StatusUpdate) {
        if (update.current.basal == null) {
            notificationManager.post(
                NotificationId.PUMP_SUSPENDED,
                rh.gs(R.string.notification_pump_is_suspended),
                level = if (pump.isBolusing) NotificationLevel.URGENT else NotificationLevel.NORMAL
            )
            serviceScope.launch {
                commandQueue.loadEvents()
            }
            return
        } else {
            notificationManager.dismiss(NotificationId.PUMP_SUSPENDED)
        }
    }

    private fun onSettingsChanged(update: ApexPump.StatusUpdate) {
        // Poll for preference changes (EventPreferenceChange not available in 4.0).
        val currentSerial = preferences.get(ApexStringKey.SerialNumber)
        if (currentSerial != lastKnownSerial) {
            lastKnownSerial = currentSerial
            onSerialChanged()
        }
        val currentFwVer = preferences.get(ApexStringKey.FirmwareVer)
        if (currentFwVer != lastKnownFwVer) {
            lastKnownFwVer = currentFwVer
            onFwVerChanged()
        }
        val currentMaxBolus = preferences.get(ApexDoubleKey.MaxBolus)
        if (currentMaxBolus != lastKnownMaxBolus) {
            lastKnownMaxBolus = currentMaxBolus
            if (pump.maxBolus != currentMaxBolus) updateSettings("ApexService-PreferencesListener-MaxBolus")
        }
        val currentMaxBasal = preferences.get(ApexDoubleKey.MaxBasal)
        if (currentMaxBasal != lastKnownMaxBasal) {
            lastKnownMaxBasal = currentMaxBasal
            if (pump.maxBasal != currentMaxBasal) updateSettings("ApexService-PreferencesListener-MaxBasal")
        }
        val currentAlarmType = preferences.get(ApexStringKey.AlarmSignalType)
        if (currentAlarmType != lastKnownAlarmType) {
            lastKnownAlarmType = currentAlarmType
            if (pump.lastV1?.alarmType?.name != currentAlarmType) updateSettings("ApexService-PreferencesListener-AlarmType")
        }
        val currentAlarmLength = preferences.get(ApexStringKey.AlarmSoundLength)
        if (currentAlarmLength != lastKnownAlarmLength) {
            lastKnownAlarmLength = currentAlarmLength
            if (pump.lastV2?.alarmLength?.name != currentAlarmLength) updateSettings("ApexService-PreferencesListener-AlarmSoundLength")
        }
        val currentBolusSpeed = preferences.get(ApexStringKey.BolusSpeed)
        if (currentBolusSpeed != lastKnownBolusSpeed) {
            lastKnownBolusSpeed = currentBolusSpeed
            updateSettings("ApexService-PreferencesListener-BolusSpeed")
        }
        val currentCalcBatteryType = preferences.get(ApexStringKey.CalcBatteryType)
        val currentBatteryLow = preferences.get(ApexDoubleKey.BatteryLowVoltage)
        val currentBatteryHigh = preferences.get(ApexDoubleKey.BatteryHighVoltage)
        val currentCalculateBattery = preferences.get(ApexBooleanKey.CalculateBatteryPercentage)
        if (currentCalcBatteryType != lastKnownCalcBatteryType ||
            currentBatteryLow != lastKnownBatteryLow ||
            currentBatteryHigh != lastKnownBatteryHigh ||
            currentCalculateBattery != lastKnownCalculateBattery
        ) {
            lastKnownCalcBatteryType = currentCalcBatteryType
            lastKnownBatteryLow = currentBatteryLow
            lastKnownBatteryHigh = currentBatteryHigh
            lastKnownCalculateBattery = currentCalculateBattery
            onBatteryStuffChanged()
        }

        if (pump.settingsAreUnadvised && preferences.get(ApexDoubleKey.MaxBasal) != 0.0 && preferences.get(ApexDoubleKey.MaxBolus) != 0.0) updateSettings("ApexService-onSettingsChanged")
        val currentPattern = update.current.currentBasalPattern
        if (currentPattern == USED_BASAL_PATTERN_INDEX) {
            // Pump confirmed the switch — reset pending state so we detect future changes
            pendingBasalPatternIndex = -1
        } else if (pendingBasalPatternIndex != USED_BASAL_PATTERN_INDEX) {
            // Not yet on the correct profile and we haven't sent the switch command yet
            pendingBasalPatternIndex = USED_BASAL_PATTERN_INDEX
            updateBasalPatternIndex(USED_BASAL_PATTERN_INDEX, "ApexService-onSettingsChanged")
        }
    }

    private fun onBatteryChanged(update: ApexPump.StatusUpdate) {
        val cur = update.current
        update.previous?.let { old ->
            // Don't compare accurate V2 voltage-based % against approximate V1 enum %.
            // V1 reports coarse steps (0/25/50/75/100%) while V2 may calculate 83%+,
            // causing spurious "battery replaced" events every heartbeat when battery is low.
            if (!cur.batteryLevel.approximate && old.batteryLevel.approximate) return@let
            // Percentage became higher - battery was changed.
            if (cur.batteryLevel.percentage - 26 > old.batteryLevel.percentage && preferences.get(ApexBooleanKey.LogBatteryChange)) {
                serviceScope.launch {
                    pumpSync.insertTherapyEventIfNewWithTimestamp(
                        timestamp = System.currentTimeMillis(),
                        pumpType = PumpType.APEX_TRUCARE_III,
                        pumpSerial = apexDeviceInfo.serialNumber,
                        type = TE.Type.PUMP_BATTERY_CHANGE,
                    )
                }
                aapsLogger.debug(LTag.PUMP, "Logged battery change")
            }
        }
    }

    /**
     * Reservoir-level-delta guess for firmware too old to support [getFillHistory]'s precise
     * cannula/reservoir distinction (only called for proto <4.11, see [onStatusV1]). Can't tell
     * "insulin was actually changed" from "cannula was reprimed while insulin was still in the
     * reservoir" - that's exactly what the fill-history object fixes where it's available.
     */
    private fun onReservoirChanged(update: ApexPump.StatusUpdate) {
        val cur = update.current
        update.previous?.let { old ->
            // Reservoir level became higher - insulin was changed.
            if (cur.reservoirLevel - 2 > old.reservoirLevel && preferences.get(ApexBooleanKey.LogInsulinChange)) {
                serviceScope.launch {
                    pumpSync.insertTherapyEventIfNewWithTimestamp(
                        timestamp = System.currentTimeMillis(),
                        pumpType = PumpType.APEX_TRUCARE_III,
                        pumpSerial = apexDeviceInfo.serialNumber,
                        type = TE.Type.INSULIN_CHANGE,
                    )
                }
                aapsLogger.debug(LTag.PUMP, "Logged insulin change")
            }
        }
    }

    private fun onSystemStateChanged(v1: StatusV1) {
        if (v1.isLocked == true) {
            notificationManager.post(
                NotificationId.PUMP_IS_LOCKED,
                rh.gs(R.string.pump_is_locked),
                level = NotificationLevel.URGENT
            )
        } else {
            notificationManager.dismiss(NotificationId.PUMP_IS_LOCKED)
        }
    }

    private fun onStatusV1(status: StatusV1) {
        val update = pump.updateFromV1(status)
        aapsLogger.debug(LTag.PUMPCOMM, "Got V1 | Status updates: ${update.changes.joinToString(", ") { it.name }}")

        preferences.put(ApexDoubleKey.MaxBasal, update.current.maxBasal)
        preferences.put(ApexDoubleKey.MaxBolus, update.current.maxBolus)
        status.alarmType?.let { preferences.put(ApexStringKey.AlarmSignalType, it.name) }
        apexPumpPlugin.updatePumpDescription()

        onAlarmsChanged(update)
        onBasalChanged(update)
        onSystemStateChanged(status)

        // We may retrieve the forgotten in V1 alarm length from V2. Also: pre-4.11 firmware
        // doesn't support getFillHistory()'s precise cannula/reservoir distinction, so it's
        // the only case that still needs the reservoir-level-delta guess.
        if (pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) == false) {
            onReservoirChanged(update)
            onSettingsChanged(update)
            onBatteryChanged(update)
        }

        rxBus.send(EventApexPumpDataChanged())
    }

    private fun onStatusV2(status: StatusV2) {
        val update = pump.updateFromV2(status)
        val payload = status.command.objectData.joinToString("") { "%02X".format(it) }
        aapsLogger.debug(LTag.PUMPCOMM, "Got V2 | Payload: $payload | Status updates: ${update.changes.joinToString(", ") { it.name }}")

        preferences.put(ApexStringKey.AlarmSoundLength, status.alarmLength!!.name)

        onSettingsChanged(update)
        onBatteryChanged(update)

        rxBus.send(EventApexPumpDataChanged())
    }

    private fun onHeartbeat() {
        aapsLogger.debug(LTag.PUMPCOMM, "Got heartbeat")
        if (connectionStatus == ApexBluetooth.Status.DISCONNECTED) {
            aapsLogger.error(LTag.PUMPCOMM, "BUG: Got heartbeat but pump is disconnected!")
            return
        }
        // Phase 3 Part 2 (step 2.8): a heartbeat landing mid-handshake runs getStatus through the
        // actor and competes with the handshake's own reads for the single consumer, stretching a
        // normally 2-3s handshake to as long as ~19s (reproduced live 2026-10-07, originally from
        // the 2026-08-01 field log). Behaviour change: skip it instead of racing the handshake.
        if (linkState.value is LinkState.Handshaking) return trace("heartbeat.ignored.handshaking")

        // Reset watchdog: if the next heartbeat doesn't arrive within 3× the expected interval,
        // the pump has gone silent (silent BLE drop without GATT callback). Force a reconnect so
        // we don't stay stuck in a "phantom connected" state indefinitely.
        linkWatchdogs.onHeartbeat()

        trace("heartbeat.recv")
        status.addAction(ApexDriverStatus.Action.Heartbeat, R.string.action_heartbeat)
        if (!getStatus("HeartbeatHandler")) {
            consecutiveHeartbeatTimeouts++
            aapsLogger.warn(LTag.PUMPCOMM, "HeartbeatHandler: getStatus failed (consecutive timeouts: $consecutiveHeartbeatTimeouts)")
            trace("heartbeat.getStatusFail", "consecutive=$consecutiveHeartbeatTimeouts")
            if (consecutiveHeartbeatTimeouts >= 3) {
                consecutiveHeartbeatTimeouts = 0
                aapsLogger.error(LTag.PUMPCOMM, "HeartbeatHandler: 3 consecutive getStatus failures — zombie connection, forcing reconnect")
                trace("watchdog.zombie.fire")
                disconnect(isReconnect = true, force = true)
            }
            return status.removeAction(ApexDriverStatus.Action.Heartbeat)
        }
        consecutiveHeartbeatTimeouts = 0
        if (!getBoluses("HeartbeatHandler")) return status.removeAction(ApexDriverStatus.Action.Heartbeat)
        // Cannula/reservoir-change detection only, not core comms health - a timeout here
        // shouldn't abort the heartbeat or count toward the zombie-connection watchdog the way
        // a getStatus/getBoluses failure does.
        getFillHistory("HeartbeatHandler")
        evaluateFillFreshness()

        // Watchdog: if the bolus delivery deadline has passed and inProgressBolus is still set,
        // onBolusEntry history match never fired (BLE drop, dose rounding, timestamp miss).
        // Force-clear the flag so the next bolus isn't permanently refused.
        pump.inProgressBolus?.let { bolus ->
            if (System.currentTimeMillis() > bolus.deadlineMs) {
                aapsLogger.error(LTag.PUMPCOMM, "inProgressBolus watchdog: deadline exceeded for ${bolus.requestedDose}U bolus (delivered ${bolus.currentDose}U), force-clearing flag")
                trace("watchdog.bolusDeadline.fire", "requested=${bolus.requestedDose} delivered=${bolus.currentDose} overdueMs=${System.currentTimeMillis() - bolus.deadlineMs}")
                // Release the driver state this bolus owns before dropping it. onBolusProgress()
                // and onBolusCompleted() both no-op once inProgressBolus is null, so anything left
                // behind here is never cleaned up: the "Bolusing x/y U" action would stay in the
                // status list forever and the pump would look permanently busy even after the
                // delivery finished (log 1784731474522: stuck at "3.600 / 4.900 U" to end of log).
                bolus.lockHistory = false
                status.removeAction(
                    if (bolus.detailedBolusInfo.bolusType == BS.Type.SMB)
                        ApexDriverStatus.Action.MicroBolusing
                    else
                        ApexDriverStatus.Action.Bolusing
                )
                // addBolusWithTempId() (see bolus()) already recorded the FULL requested dose as
                // soon as the pump ACKed "Accepted", per PumpSync's documented contract: "If
                // syncBolusWithTempId is not called afterwards record remains valid and is
                // calculated towards iob." onBolusEntry()'s match-and-correct path only runs when
                // the bolus actually shows up in the pump's own history — which by definition
                // never happens here (that's why we're in this watchdog instead of the normal
                // match path). Without this call the phantom full-dose record sits in Treatments
                // forever, counted toward IOB, even though the pump never delivered it (log
                // 1785609750993/1785610500350: a 0.10U SMB whose ack was lost stayed in Therapy
                // with no matching entry anywhere in the pump's own bolus history).
                serviceScope.launch {
                    val syncResult = pumpSync.syncBolusWithTempId(
                        timestamp = bolus.detailedBolusInfo.timestamp,
                        temporaryId = bolus.temporaryId,
                        amount = PumpInsulin(bolus.currentDose),
                        pumpId = null,
                        pumpType = PumpType.APEX_TRUCARE_III,
                        pumpSerial = apexDeviceInfo.serialNumber,
                        type = bolus.detailedBolusInfo.bolusType,
                    )
                    aapsLogger.debug(LTag.PUMP, "Watchdog-corrected unmatched bolus [${bolus.requestedDose}U -> ${bolus.currentDose}U] sync succeeded? $syncResult")
                }
                synchronized(bolus) {
                    bolus.failed = true
                    bolus.notifyAll()
                }
                SystemClock.sleep(100)
                pump.inProgressBolus = null
            }
        }

        // Same idea for a Bolus command whose ACK never arrived: once its worst-case delivery
        // window has passed with no follow-up bolus() call to observe it, there is nothing left
        // to disambiguate — drop it so it doesn't linger and shadow unrelated future diagnostics.
        pump.unconfirmedBolusSend?.let { pending ->
            if (System.currentTimeMillis() > pending.deadlineMs) {
                aapsLogger.warn(LTag.PUMPCOMM, "unconfirmedBolusSend watchdog: deadline exceeded for ${pending.requestedDose}U bolus sent ${DateTime(pending.sentAt)}, clearing")
                trace("watchdog.unconfirmedBolus.fire", "requested=${pending.requestedDose} ageMs=${System.currentTimeMillis() - pending.sentAt}")
                pump.unconfirmedBolusSend = null
            }
        }

        status.removeAction(ApexDriverStatus.Action.Heartbeat)

        pump.lastDataTimeFlow.value = System.currentTimeMillis()
        status.updateConnectionState(ApexDriverStatus.ConnectionState.Connected)
    }

    private fun evaluateFillFreshness() {
        val health = freshness.get(GetValue.Value.Fill)
        if (health == null || health.availability != ApexDataFreshness.Availability.Polled) {
            notificationManager.dismiss(NotificationId.APEX_DATA_STALE)
            fillStaleNotificationPosted = false
            return
        }
        val age = health.ageMs(System.currentTimeMillis())
        val stale = age != null && age >= ApexDataFreshness.FILL_STALE_NOTIFY_MS &&
            health.consecutiveFailures >= ApexDataFreshness.FILL_STALE_NOTIFY_MIN_FAILURES
        if (stale) {
            if (!fillStaleNotificationPosted) {
                notificationManager.post(
                    NotificationId.APEX_DATA_STALE,
                    rh.gs(R.string.notification_fill_history_stale, age!! / 3_600_000, health.consecutiveFailures),
                )
                fillStaleNotificationPosted = true
            }
        } else {
            notificationManager.dismiss(NotificationId.APEX_DATA_STALE)
            fillStaleNotificationPosted = false
        }
    }

    private fun onVersion(version: Version) {
        aapsLogger.debug(LTag.PUMPCOMM, "Got version - $version")
    }

    @Synchronized
    private fun onBolusEntry(entry: BolusEntry) {
        // Pure extended bolus: no duration stored, skip entirely.
        // Combo (dual) bolus (standardDose > 0 && extendedDose > 0): falls through and syncs
        // normally below, using entry.totalPerformed for the full delivered amount.
        if (entry.extendedDose > 0 && entry.standardDose == 0) return

        // Skip entries older than 5 hours when no delivery is in progress.
        // This limits how far back full-history imports (getBoluses isFullHistory=true) reach.
        val cutoff = System.currentTimeMillis() - 5 * 60 * 60 * 1000L
        if (pump.inProgressBolus == null && entry.dateTime.millis < cutoff) return

        aapsLogger.debug(LTag.PUMP, "Processing bolus [${entry.standardDose * 0.025}U -> ${entry.standardPerformed * 0.025}U] on ${entry.dateTime}")

        if (entry.dateTime > lastBolusDateTime) {
            lastBolusDateTime = entry.dateTime
            pump.lastBolus = entry
            rxBus.send(EventApexPumpDataChanged())
        }

        // Find the bolus in history and sync it.
        // Pump may round up boluses, use 0.11 for failsafe.
        pump.inProgressBolus?.let {
            val delta = abs(entry.dateTime.millis - it.temporaryId)
            // Pump saves all boluses like they were issued on the 59th second of minute.
            // Considering that in the condition.
            if (delta <= 1000 || (delta > 59000 && delta < 61000)) {
                aapsLogger.debug(LTag.PUMP, "Syncing current bolus [${entry.standardDose * 0.025}U -> ${entry.standardPerformed * 0.025}U]")
                // Identify by requested dose (standardDose == requestedDose), not by currentDose.
                // currentDose is the actually-delivered amount, which differs from standardDose when
                // the reservoir runs out mid-bolus — causing a false "Not this bolus" rejection.
                val deltaU = abs(entry.standardDose * 0.025 - it.requestedDose)
                if (!it.cancelled && deltaU > 0.11) {
                    aapsLogger.debug(LTag.PUMP, "Not this bolus: deltaU=$deltaU > 0.11")
                    return
                }

                // Detect partial delivery (reservoir depleted mid-bolus).
                val deliveredU = entry.standardPerformed * 0.025
                if (!it.cancelled && deliveredU < it.requestedDose - 0.11) {
                    aapsLogger.error(LTag.PUMP, "Partial bolus: requested ${it.requestedDose}U delivered ${deliveredU}U — reservoir depleted?")
                    notificationManager.post(
                        NotificationId.PUMP_ERROR,
                        rh.gs(R.string.error_partial_bolus, it.requestedDose, deliveredU),
                        level = NotificationLevel.URGENT
                    )
                    serviceScope.launch {
                        pumpSync.insertAnnouncement(
                            error = rh.gs(R.string.error_partial_bolus, it.requestedDose, deliveredU),
                            pumpType = PumpType.APEX_TRUCARE_III,
                            pumpSerial = apexDeviceInfo.serialNumber,
                        )
                    }
                }

                // Normalize pumpId: 2-second bucket (handles ±1s pump timestamp variation for
                // the SAME bolus across reads) plus standardDose to disambiguate two different
                // boluses that started in the same minute (same pump-recorded :59 timestamp).
                val bolusNormalizedPumpId = (entry.dateTime.millis / 2000) * 2000 + entry.standardDose
                serviceScope.launch {
                    val syncResult = pumpSync.syncBolusWithTempId(
                        timestamp = entry.dateTime.millis,
                        temporaryId = it.temporaryId,
                        amount = PumpInsulin(entry.standardPerformed * 0.025),
                        pumpId = bolusNormalizedPumpId,
                        pumpType = PumpType.APEX_TRUCARE_III,
                        pumpSerial = apexDeviceInfo.serialNumber,
                        type = it.detailedBolusInfo.bolusType,
                    )
                    aapsLogger.debug(LTag.PUMP, "Final bolus [${entry.standardDose * 0.025}U -> ${entry.standardPerformed * 0.025}U] sync succeeded? $syncResult")
                }
                synchronized(pump.inProgressBolus!!) {
                    pump.inProgressBolus!!.notifyAll()
                }
                SystemClock.sleep(100)
                pump.inProgressBolus = null

                getStatus("ApexService-updateAfterBolus")
                return
            }
        }

        // Otherwise, just sync the bolus with the DB.
        // pumpId = 2-second bucket + standardDose: disambiguates same-minute boluses while
        // tolerating ±1s pump timestamp variation for the same bolus across reads.
        val normalizedPumpId = (entry.dateTime.millis / 2000) * 2000 + entry.standardDose
        serviceScope.launch {
            pumpSync.syncBolusWithPumpId(
                timestamp = entry.dateTime.millis,
                pumpId = normalizedPumpId,
                // totalPerformed, not standardPerformed: a combo bolus triggered manually on
                // the pump logs its extended component in the same entry, and dropping it here
                // would silently undercount delivered insulin in IOB.
                amount = PumpInsulin(entry.totalPerformed * 0.025),
                pumpType = PumpType.APEX_TRUCARE_III,
                pumpSerial = apexDeviceInfo.serialNumber,
                type = null,
            )
            aapsLogger.debug(LTag.PUMP, "Synced bolus ${entry.totalPerformed * 0.025}U on ${entry.dateTime}")
        }
    }

    // !! Unreliable on 6.25 firmware, TODO: think about solution
    private fun onTDDEntry(entry: TDDEntry) {
        // Ignore unreliable TDDs on 6.25 and older FWs
        if (pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) != true) return

        serviceScope.launch {
            pumpSync.createOrUpdateTotalDailyDose(
                timestamp = entry.dateTime.millis,
                pumpId = entry.dateTime.millis,
                pumpType = PumpType.APEX_TRUCARE_III,
                pumpSerial = apexDeviceInfo.serialNumber,
                bolusAmount = entry.bolus * 0.025,
                basalAmount = entry.basal * 0.025 + entry.temporaryBasal * 0.025,
                totalAmount = entry.total * 0.025,
            )
            aapsLogger.debug(LTag.PUMP, "Synced TDD ${entry.total * 0.025}U on ${entry.dateTime}")

            reconcileCompletedDay(entry)
        }
    }

    /**
     * Observe-only check of [entry] (one calendar day, as the pump itself reports it) against
     * what AAPS's own treatment records say should have been delivered — see [ApexReconciliation].
     * Logs and traces a disagreement; does **not** alarm the user yet — see
     * [RECONCILIATION_TOLERANCE_UNITS]'s own doc for why that promotion is deliberately not here.
     *
     * Only ever runs on a day that has fully elapsed. [entry] for "today" is necessarily partial —
     * the pump's own counter stops at "now", not midnight — and comparing a partial pump figure
     * against a full-day AAPS expectation would disagree every single day until midnight, for no
     * reason other than the day not being over.
     */
    private suspend fun reconcileCompletedDay(entry: TDDEntry) {
        val dayStart = entry.dateTime.millis
        val dayEnd = dayStart + DAY_MS
        if (dayEnd > System.currentTimeMillis()) return

        val result = apexReconciliation.reconcile(
            from = dayStart,
            to = dayEnd,
            pumpReportedUnits = entry.total * 0.025,
            toleranceUnits = RECONCILIATION_TOLERANCE_UNITS,
        )
        when {
            result == null              ->
                aapsLogger.debug(LTag.PUMPCOMM, "Reconciliation skipped for ${entry.dateTime}: AAPS has no complete record of that day")

            result.withinTolerance      ->
                trace("reconcile.ok", "day=${entry.dateTime} diff=${"%.3f".format(result.differenceUnits)}")

            else                        -> {
                aapsLogger.warn(
                    LTag.PUMPCOMM,
                    "Insulin reconciliation mismatch for ${entry.dateTime}: pump reports ${result.pumpReportedUnits}U, " +
                        "AAPS expects ${result.expected.totalUnits}U (basal=${result.expected.basalUnits}U, bolus=${result.expected.bolusUnits}U, diff=${result.differenceUnits}U)"
                )
                trace(
                    "reconcile.mismatch",
                    "day=${entry.dateTime} diff=${"%.3f".format(result.differenceUnits)} pump=${result.pumpReportedUnits} expected=${result.expected.totalUnits}"
                )
            }
        }
    }

    /**
     * Precise cannula/reservoir-change logging for proto >=4.11 firmware (see [onStatusV1]'s
     * proto gate on the fallback [onReservoirChanged]). [entry.isReservoirLoad] is the pump's
     * own ground truth, unlike the older reservoir-level-delta guess it replaces here.
     * [app.aaps.core.interfaces.pump.PumpSync.insertTherapyEventIfNewWithTimestamp] dedupes by
     * timestamp, so re-processing the same ring-buffer entry on every poll is harmless.
     */
    private fun onFillEntry(entry: FillEntry) {
        val (type, prefKey) = if (entry.isReservoirLoad)
            TE.Type.INSULIN_CHANGE to ApexBooleanKey.LogInsulinChange
        else
            TE.Type.CANNULA_CHANGE to ApexBooleanKey.LogCannulaChange

        if (!preferences.get(prefKey)) return

        serviceScope.launch {
            val synced = pumpSync.insertTherapyEventIfNewWithTimestamp(
                timestamp = entry.dateTime.millis,
                pumpType = PumpType.APEX_TRUCARE_III,
                pumpSerial = apexDeviceInfo.serialNumber,
                type = type,
            )
            if (synced) {
                aapsLogger.debug(LTag.PUMP, "Synced ${type.name} [${entry.amount}U] on ${entry.dateTime}")
            } else {
                aapsLogger.debug(LTag.PUMP, "Ignored ${type.name} [${entry.amount}U] on ${entry.dateTime} - rejected (predates this pump's activation, or a duplicate)")
            }
        }
    }

    //////// BLE

    private fun onInitialConnection() {
        preferences.put(ApexDoubleKey.MaxBasal, 0.0)
        preferences.put(ApexDoubleKey.MaxBolus, 0.0)
        pumpSync.connectNewPump()
    }

    private val reconnectThrottle = ReconnectThrottle()

    fun startConnection() {
        trace("connect.start")
        if (apexDeviceInfo.serialNumber.isEmpty()) return trace("connect.abort.noSerial")
        // Central pacing for EVERY connect caller — the reconnect loop, ApexPumpPlugin.connect(),
        // the serial/fw-changed paths, the system-BT receiver. Without it the exponential backoff
        // only governed the loop while direct callers hammered the pump: the 2026-11-21 field
        // log shows ~870 FFC0 auth attempts at a ~8s cadence running beside a loop that had
        // correctly backed off to its 120s cap.
        val throttleWait = reconnectThrottle.gate(SystemClock.elapsedRealtime())
        if (throttleWait > 0L) return trace("connect.throttled", "wait=${throttleWait}ms")
        // If the configured serial differs from the last successful connection, the stored BT
        // address belongs to a different pump. Clear it to force a fresh BLE scan so we don't
        // loop forever trying the wrong device (e.g. after serial change while service was down).
        if (apexDeviceInfo.serialNumber != preferences.get(ApexStringKey.LastConnectedSerialNumber)) {
            preferences.put(ApexStringKey.BluetoothAddress, "")
        }
        linkEvent(LinkEvent.ConnectRequested)
        apexBluetooth.connect()
    }

    private var lastDisconnect = 0L
    fun disconnect(isReconnect: Boolean = false, force: Boolean = false) {
        trace("disconnect.request", "isReconnect=$isReconnect force=$force sinceLast=${SystemClock.uptimeMillis() - lastDisconnect}ms")
        if (!force && SystemClock.uptimeMillis() - lastDisconnect < 15000 && isReconnect) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Last disconnect was not long ago, skipping this one")
            return trace("disconnect.suppressed")
        }

        lastDisconnect = SystemClock.uptimeMillis()
        linkEvent(if (isReconnect) LinkEvent.ReconnectRequested else LinkEvent.ManualDisconnect)
        if (!isReconnect) {
            // A manual action forgives the pending backoff, and the disconnect callback of the
            // manually-closed link must not count as a reconnect failure (onDisconnect →
            // markAttemptFailed no-ops once the throttle has no attempt in flight).
            reconnectThrottle.reset()
        }
        if (linkState.value is LinkState.StoppedByUser) {
            // Cancel heartbeat watchdog so it doesn't auto-reconnect during intentional disconnect
            // (e.g. after EMULATED_PUMP_SUSPEND — pump is in sleep mode, reconnecting would fail)
            linkWatchdogs.reset()
        }
        apexBluetooth.disconnect()
        if (isReconnect)
            apexBluetooth.connect()
        SystemClock.sleep(50)
        trace("disconnect.done", "isReconnect=$isReconnect")
    }


    /**
     * A handshake step can fail because the underlying BLE link already dropped mid-handshake
     * (e.g. a GetValue timed out because the GATT died, not because the pump refused to answer).
     * When that's the case, [ApexBluetooth]'s own disconnect callback has already fired and
     * [spawnLoop] is already running a fresh reconnect attempt — calling
     * `disconnect(isReconnect=true, force=true)` again here would start a SECOND, independent
     * reconnect attempt racing the one already in flight. A real field trace caught exactly
     * this: a stale handshake thread's own disconnect() collided with the reconnect loop's
     * fresh attempt, producing back-to-back GATT status=147 ("already connected elsewhere")
     * failures and stretching one disconnect into a multi-minute outage. Checking
     * [ApexBluetooth.status] here is cheap and catches the case without needing a shared
     * per-attempt token.
     */
    private fun disconnectAfterHandshakeFailure(step: String) {
        linkEvent(LinkEvent.HandshakeFailed(step))
        if (apexBluetooth.status != ApexBluetooth.Status.CONNECTED) {
            trace("handshake.fail.stale", "step=$step - link already down, reconnect already in progress elsewhere")
            return
        }
        disconnect(isReconnect = true, force = true)
    }

    /**
     * Clear the pump's Bluetooth password, switching authorisation off — the pump drops its `B/P`
     * menu entry and stops demanding one.
     *
     * The ordering is the mirror image of [syncPumpPassword]'s claim path, for the same
     * lost-acknowledgement reason but pointing the other way. Here the stored password is cleared
     * only **after** the pump confirms, because the failure that hurts is forgetting a password the
     * pump still wants: that locks us out until the user reads `B/P` off the pump. Keeping the old
     * password after a write that did land is harmless by comparison — the pump ignores it, since
     * an unprotected pump accepts anything, and the next connection tidies it up.
     */
    private fun disablePumpPassword() {
        aapsLogger.info(LTag.PUMPCOMM, "Bluetooth password switched off in settings — clearing it on the pump")
        trace("password.disable.start")

        val response = executeWithResponse(SetBluetoothPassword.disable(apexDeviceInfo))

        when {
            response == null                              -> {
                aapsLogger.warn(LTag.PUMPCOMM, "Clearing the password timed out — keeping the stored one, will retry next connection")
                trace("password.disable.timeout")
            }

            response.code != CommandResponse.Code.Accepted -> {
                aapsLogger.error(LTag.PUMPCOMM, "Pump refused to clear its password: ${response.code.name}")
                trace("password.disable.refused", "code=${response.code.name}")
            }

            else                                          -> {
                preferences.put(ApexStringKey.BluetoothPassword, PasswordAuth.DEFAULT_PIN)
                preferences.put(ApexBooleanKey.BluetoothPasswordAutoSet, false)
                aapsLogger.info(LTag.PUMPCOMM, "Pump Bluetooth password cleared — the pump no longer asks for one")
                trace("password.disable.ok")
            }
        }
    }

    /**
     * Give a pump that is still on the factory password one of its own, the way the official
     * client does on its first connection: it authorises with `000000`, then writes a password it
     * picks itself, after which the pump shows it as `B/P` on its own status screen.
     *
     * Runs only when the stored password is still the default — a pump that already has one, set
     * either by us or by the official app, is left alone.
     *
     * **Ordering matters more than it looks, because of lost acknowledgements.** The new password
     * is persisted *before* the write goes out: if the pump accepts it but the acknowledgement
     * never arrives, the stored password still matches the pump and the next connection works. The
     * opposite case — the write never landed — is handled the other way round, by
     * `ApexBluetooth.onAuthVerdict`: a rejected password that we set ourselves is rolled back to
     * the default automatically, so the link heals itself on the following attempt. An outright
     * refusal from the pump is the one case we know did *not* take effect, and is rolled back here
     * and now.
     *
     * Failure is never fatal to the connection: the link this runs on is already authorised
     * ("acceptance lasts for the link"), so a pump that refuses the change simply keeps the
     * password it had.
     */
    private fun syncPumpPassword(version: Version) {
        if (!version.atleastProto(ProtocolVersion.PROTO_4_12)) return

        val stored = PasswordAuth.normalisePin(preferences.get(ApexStringKey.BluetoothPassword))
        val wantPassword = preferences.get(ApexBooleanKey.UseBluetoothPassword)

        if (!wantPassword) {
            // The user has turned authorisation off. Clear it on the pump if it still has one —
            // this also removes the B/P entry from the pump's own menu. Doing nothing when the
            // pump is already unprotected keeps this a no-op on every subsequent connection.
            if (stored == PasswordAuth.DEFAULT_PIN) return
            disablePumpPassword()
            return
        }

        if (stored != PasswordAuth.DEFAULT_PIN) return

        val newPin = PasswordAuth.generatePin()
        aapsLogger.info(LTag.PUMPCOMM, "Pump is on the default Bluetooth password — setting one of our own")
        trace("password.claim.start")

        // Persisted first, deliberately — see the note above about lost acknowledgements.
        preferences.put(ApexStringKey.BluetoothPassword, newPin)
        preferences.put(ApexBooleanKey.BluetoothPasswordAutoSet, true)
        preferences.put(ApexBooleanKey.BluetoothPasswordAlternateTried, false)

        val response = executeWithResponse(SetBluetoothPassword.set(apexDeviceInfo, newPin))

        when {
            response == null                              -> {
                // Unknown outcome. Keep the new password: if the pump did take it, we are correct,
                // and if it did not, the next connection is rejected and rolls itself back.
                aapsLogger.warn(LTag.PUMPCOMM, "Password change timed out — outcome unknown, keeping the new one pending the next connection")
                trace("password.claim.timeout")
            }

            response.code != CommandResponse.Code.Accepted -> {
                // A definite refusal: the pump kept its old password, so ours would lock us out.
                aapsLogger.error(LTag.PUMPCOMM, "Pump refused the password change: ${response.code.name} — rolling back")
                trace("password.claim.refused", "code=${response.code.name}")
                preferences.put(ApexStringKey.BluetoothPassword, PasswordAuth.DEFAULT_PIN)
                preferences.put(ApexBooleanKey.BluetoothPasswordAutoSet, false)
                preferences.put(ApexBooleanKey.BluetoothPasswordAlternateTried, false)
            }

            else                                          -> {
                aapsLogger.info(LTag.PUMPCOMM, "Pump Bluetooth password set — it is now shown as \"B/P\" on the pump")
                trace("password.claim.ok")
            }
        }
    }

    override fun onConnect() {
        try {
            trace("handshake.start")
            linkEvent(LinkEvent.HandshakeStarted)
            status.addAction(ApexDriverStatus.Action.Initializing, R.string.action_initializing)

            val prefFw = FirmwareVersion.valueOf(preferences.get(ApexStringKey.FirmwareVer))
            if (prefFw == FirmwareVersion.AUTO) {
                status.addAction(ApexDriverStatus.Action.GettingVersion, R.string.action_getting_version)
                val version = getValue(GetValue.Value.Version)?.firstOrNull()
                status.removeAction(ApexDriverStatus.Action.GettingVersion)

                if (version !is Version) {
                    aapsLogger.error(LTag.PUMPCOMM, "Failed to get version - disconnecting. Serial: ${apexDeviceInfo.serialNumber}")
                    trace("handshake.fail", "step=getVersion")
                    apexBluetooth.markConnectFailed()
                    return disconnectAfterHandshakeFailure("getVersion")
                }

                aapsLogger.debug(LTag.PUMPCOMM, version.toString())
                pump.firmwareVersion = version
            } else {
                pump.firmwareVersion = Version(prefFw.major, prefFw.minor, prefFw.protocolVersion)
                aapsLogger.debug(LTag.PUMPCOMM, "Manual version: ${prefFw.name}")
            }

            val version = pump.firmwareVersion!!
            if (!version.isSupported(FIRST_SUPPORTED_PROTO, LAST_SUPPORTED_PROTO)) {
                aapsLogger.error(LTag.PUMPCOMM, "Unsupported protocol v${version.protocolMajor}.${version.protocolMinor} for pump ${apexDeviceInfo.serialNumber}")
                notificationManager.post(
                    NotificationId.PUMP_ERROR,
                    rh.gs(R.string.notification_pump_unsupported),
                    level = NotificationLevel.URGENT
                )
                trace("handshake.fail", "step=unsupportedProto v${version.protocolMajor}.${version.protocolMinor}")
                return disconnect()
            }

            onVersion(version)

            syncPumpPassword(version)

            if (!syncDateTime("BLE-onConnect")) {
                // Pump may need time to wake from sleep after suspend — retry once
                aapsLogger.warn(LTag.PUMPCOMM, "SyncDateTime attempt 1 failed, retrying in 2s...")
                trace("handshake.retry", "step=syncDateTime attempt=1")
                SystemClock.sleep(2000)
                if (!syncDateTime("BLE-onConnect-retry")) {
                    aapsLogger.error(LTag.PUMPCOMM, "SyncDateTime failed for pump ${apexDeviceInfo.serialNumber}")
                    trace("handshake.fail", "step=syncDateTime")
                    return disconnectAfterHandshakeFailure("syncDateTime")
                }
            }

            if (apexDeviceInfo.serialNumber != preferences.get(ApexStringKey.LastConnectedSerialNumber)) {
                aapsLogger.debug(LTag.PUMPCOMM, "New pump detected: ${apexDeviceInfo.serialNumber}")
                onInitialConnection()
                preferences.put(ApexStringKey.LastConnectedSerialNumber, apexDeviceInfo.serialNumber)
            }

            // Do a fast reconnect on failed commands
            if (!retryReconnectInFlight || pump.inProgressBolus != null) {
                if (!getStatus("BLE-onConnect")) {
                    aapsLogger.error(LTag.PUMPCOMM, "GetStatus failed for pump ${apexDeviceInfo.serialNumber}")
                    trace("handshake.fail", "step=getStatus")
                    return disconnectAfterHandshakeFailure("getStatus")
                }

                if (!getBoluses("BLE-onConnect", isFullHistory = true)) {
                    aapsLogger.error(LTag.PUMPCOMM, "GetBoluses failed for pump ${apexDeviceInfo.serialNumber}")
                    trace("handshake.fail", "step=getBoluses")
                    return disconnectAfterHandshakeFailure("getBoluses")
                }
            } else trace("handshake.skipSync", "retryReconnectInFlight fast path")

            if (pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_10) == true) {
                if (!requestHeartbeat("BLE-onConnect")) {
                    aapsLogger.error(LTag.PUMPCOMM, "RequestHeartbeat failed for pump ${apexDeviceInfo.serialNumber}")
                    trace("handshake.fail", "step=requestHeartbeat")
                    return disconnectAfterHandshakeFailure("requestHeartbeat")
                }
            } else {
                trace("heartbeat.loop.spawn", "pump-driven heartbeat unsupported")
                spawnHeartbeatLoop()
            }

            linkWatchdogs.reset()
            notificationManager.dismiss(NotificationId.PUMP_UNREACHABLE)
            pump.lastDataTimeFlow.value = System.currentTimeMillis()
            status.updateConnectionState(ApexDriverStatus.ConnectionState.Connected)
            pump.isInitialized = true
            linkEvent(LinkEvent.HandshakeSucceeded)
            retryReconnectInFlight = false
            consecutiveHeartbeatTimeouts = 0
            reconnectThrottle.markConnected(SystemClock.elapsedRealtime())
            apexBluetooth.markConnectSuccess()
            trace("handshake.ready", "fw=${pump.firmwareVersion}")
            aapsLogger.debug(LTag.PUMPCOMM, "Connected to pump ${apexDeviceInfo.serialNumber} (FW ${pump.firmwareVersion})")
            // After every reconnect, ask AAPS to immediately verify and re-upload the basal
            // profile if needed. The pump may lose profile slot data on a BLE disconnect,
            // and without this the mismatch wouldn't be detected until the next loop cycle (~5 min).
            rxBus.send(EventProfileChangeRequested())
        } finally {
            status.removeAction(ApexDriverStatus.Action.Initializing)
        }
    }

    @Synchronized
    private fun spawnHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = serviceScope.launch {
            while (isActive) {
                val now = DateTime.now()
                val msTillNextMinute = now.withSecondOfMinute(5).plus(HEARTBEAT_PERIOD_MINUTES * 60000L).millis - now.millis
                delay(msTillNextMinute)

                if (!isActive || connectionStatus != ApexBluetooth.Status.CONNECTED) {
                    aapsLogger.debug(LTag.PUMPCOMM, "Heartbeat loop stopping (disconnected or cancelled)")
                    return@launch
                }

                aapsLogger.debug(LTag.PUMPCOMM, "Triggering fake heartbeat")
                onHeartbeat()
            }
        }
    }

    // Kick the reconnect loop when the screen turns on. Android sometimes drops
    // BLE silently while the screen is off without firing onConnectionStateChange,
    // leaving _status=DISCONNECTED but spawnLoop never re-started.
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_ON) return
            // Phase 3 Part 2 (step 2.4): no behaviour change. The old `!isDisconnectLoopRunning`
            // term isn't needed — spawnLoop() already no-ops when a loop is already running — and
            // StoppedByQueue is included so a queue-stop still gets kicked back on, same as today.
            if (apexBluetooth.status == ApexBluetooth.Status.DISCONNECTED &&
                (linkState.value is LinkState.Backoff || linkState.value is LinkState.StoppedByQueue)
            ) {
                aapsLogger.debug(LTag.PUMPCOMM, "SCREEN_ON: pump disconnected — kicking reconnect loop")
                spawnLoop()
            }
        }
    }

    // Phase 3 Part 2 (step 2.5): "running" means the job is still active; Job.isActive clears
    // itself on completion/cancellation, so there's no separate boolean to strand.
    private var reconnectJob: Job? = null

    /**
     * Phase 3 Part 2 (step 2.1): closes the 2026-08-06 gap where an OS radio toggle went unnoticed
     * for 5.5 minutes. On OFF, forces the same disconnect path the per-device ACL handler
     * ([EventBTChange] above) uses. On ON, only kicks the reconnect loop when the link was left in
     * [LinkState.Backoff] by the OFF handler — a loop already running or a user/queue stop is left
     * alone. *Behaviour change*: radio-off is detected immediately instead of by the 6-minute
     * heartbeat watchdog.
     */
    private val adapterStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF -> {
                    linkEvent(LinkEvent.AdapterTurnedOff)
                    aapsLogger.debug(LTag.PUMPCOMM, "Bluetooth adapter turned off, forcing disconnect")
                    apexBluetooth.disconnect()
                    onDisconnect()
                }

                BluetoothAdapter.STATE_ON  -> {
                    linkEvent(LinkEvent.AdapterTurnedOn)
                    if (linkState.value is LinkState.Backoff) spawnLoop()
                }

                else                       -> Unit // TURNING_* — ignored
            }
        }
    }

    // Phase 3 Part 2 (step 2.5): behaviour change — the loop now exits on AdapterOff instead of
    // retrying every 5s with the radio off. Step 2.1's STATE_ON handler restarts it from Backoff.
    private fun spawnLoop() {
        if (reconnectJob?.isActive == true) return trace("reconnectLoop.alreadyRunning")
        trace("reconnectLoop.enter")
        reconnectJob = serviceScope.launch {
            try {
                while (connectionStatus != ApexBluetooth.Status.CONNECTED &&
                    linkState.value.let { it is LinkState.Backoff || it is LinkState.Connecting || it is LinkState.Idle }
                ) {
                    if (connectionStatus == ApexBluetooth.Status.DISCONNECTED) {
                        // Pacing lives in the shared ReconnectThrottle now — startConnection()
                        // gates every caller, so this loop just honors the same wait instead of
                        // keeping its own backoff bookkeeping (the old loop-local quick-fail
                        // guard never throttled direct callers at all).
                        val wait = reconnectThrottle.peekWait(SystemClock.elapsedRealtime())
                        if (wait > 0L) {
                            delay(wait)
                        } else {
                            aapsLogger.debug(LTag.PUMPCOMM, "Starting connection loop")
                            if (!retryReconnectInFlight) startConnection()
                        }
                    }
                    delay(100)
                }

                if (linkState.value is LinkState.StoppedByUser) {
                    aapsLogger.debug(LTag.PUMPCOMM, "Manual disconnect detected!")
                    disconnect()
                }

                aapsLogger.debug(LTag.PUMPCOMM, "Exiting")
            } finally {
                trace("reconnectLoop.exit")
            }
        }
    }

    fun stopConnectionLoop() {
        aapsLogger.debug(LTag.PUMPCOMM, "stopConnectionLoop requested")
        linkEvent(LinkEvent.StopRequestedByQueue)
    }

    override fun onDisconnect() {
        aapsLogger.debug(LTag.PUMPCOMM, "onDisconnect")
        trace("disconnect.observed")
        // Every failure path converges here (auth reject, scan timeout, supervision timeout,
        // forced close); a manual close was already forgiven by disconnect()'s reset(), so this
        // counts only real failed attempts. A drop of an established session is not counted —
        // the throttle only tracks connection ATTEMPTS.
        reconnectThrottle.markAttemptFailed(SystemClock.elapsedRealtime())
        linkEvent(LinkEvent.GattDisconnected(manual = linkState.value is LinkState.StoppedByUser))
        pump.inProgressBolus?.lockHistory = false
        pump.inProgressBolus?.useFallbackDose = true
        pump.lastWrittenProfile = null
        pendingBasalPatternIndex = -1

        // No waiter wake-up here any more: the actor watches ApexBluetooth.connected itself and
        // fails whatever is in flight on a drop (see ApexCommandActor.watchDisconnect), which is
        // what the getValueResult/commandResponse notifyAll pair used to do from this method.

        lastConnectedFlow.value = System.currentTimeMillis()

        linkWatchdogs.onLinkLost()

        if (linkState.value !is LinkState.StoppedByUser) spawnLoop()
    }

    private fun createSpecialModeAlarm() {
        uiInteraction.runAlarm(
            rh.gs(R.string.bolus_error_pump_special_mode),
            rh.gs(R.string.pump_special_mode),
            AlarmSound.BOLUS_ERROR
        )
    }

    private fun createPendingConfirmationAlarm(requestedDose: Double) {
        uiInteraction.runAlarm(
            rh.gs(R.string.bolus_error_pending_confirmation, requestedDose),
            rh.gs(R.string.pump_pending_confirmation),
            AlarmSound.BOLUS_ERROR
        )
    }

    /**
     * Parses one inbound frame into its [PumpObject] type and model, or null if it should be
     * dropped (unknown/invalid/empty-slot). Used by the actor for both response matching and
     * unsolicited dispatch — this is the parsing half of the old onPumpCommand().
     */
    private fun parseInboundFrame(command: PumpCommand): Pair<PumpObject, PumpObjectModel>? {
        if (command.id == null) {
            aapsLogger.error(LTag.PUMPCOMM, "Invalid command with crc ${command.checksum}")
            return null
        }

        val type = PumpObject.findObject(command.id!!, command.objectData, aapsLogger)
        aapsLogger.debug(LTag.PUMPCOMM, "from PUMP: ${command.id!!.name}, ${type?.name}")
        if (type == null) return null

        if (type == PumpObject.CommandResponse) {
            val response = CommandResponse(command)
            if (response.code == CommandResponse.Code.Unknown) {
                // The native app has seven response codes; we know byte values for five. The missing
                // `declined` (enum sO, doc/APEX_NATIVE_APP_ENUMS.md) would arrive here indistinguishable
                // from corruption. Record the raw byte so field logs can identify it.
                apexTrace.unknownProtocolValue(
                    what = "CommandResponse.Code",
                    raw = "0x${(response.command.objectData[0].toInt() and 0xFF).toString(16)}",
                    context = "payload=${response.command.objectData.toHex()}"
                )
            }
            return type to response
        }

        val obj = when (type) {
            PumpObject.Heartbeat       -> Heartbeat()
            PumpObject.StatusV1        -> StatusV1(command, apexDeviceInfo)
            PumpObject.StatusV2        -> StatusV2(command)
            PumpObject.BasalProfile    -> BasalProfile(command)
            PumpObject.AlarmEntry      -> AlarmObject(command, apexDeviceInfo)
            PumpObject.TDDEntry        -> TDDEntry(command, apexDeviceInfo)
            PumpObject.BolusEntry      -> BolusEntry(command, apexDeviceInfo)
            PumpObject.FirmwareEntry   -> Version(command)
            PumpObject.FillEntry       -> FillEntry(command, apexDeviceInfo)
            else                       -> return null
        }

        val validationMsg = obj.validate()
        if (validationMsg != null) {
            if (validationMsg == "empty_slot") {
                aapsLogger.debug(LTag.PUMPCOMM, "Skipping empty ring buffer slot ($type)")
                return null
            }
            aapsLogger.error(LTag.PUMPCOMM, "Got invalid (reason: $validationMsg) object of type $type - ${command.objectData.toHex()}")
            if (config.isEngineeringMode()) {
                notificationManager.post(
                    NotificationId.APEX_SERVICE_MSG,
                    "Invalid object data ($type, $validationMsg) - please send log to developers!",
                    level = NotificationLevel.URGENT
                )
            }
            return null
        }
        return type to obj
    }

    /**
     * The pump answers an empty bolus history with a short fake BolusEntry (objectData[2..3] =
     * 0xFF) rather than sending nothing. It completes a pending read with an EMPTY LIST, not a
     * timeout — and must be detected before [parseInboundFrame], whose validate() would read past
     * the short packet's end.
     */
    private fun isEmptyBolusHistoryMarker(command: PumpCommand): Boolean {
        val id = command.id ?: return false
        val type = PumpObject.findObject(id, command.objectData, aapsLogger) ?: return false
        return type == PumpObject.BolusEntry &&
            command.objectData.size >= 4 &&
            command.objectData[2].toInt() and 0xFF == 0xFF &&
            command.objectData[3].toInt() and 0xFF == 0xFF
    }

    private fun processObject(obj: PumpObjectModel) {
        when (obj) {
            is StatusV1 -> onStatusV1(obj)
            is StatusV2 -> onStatusV2(obj)
            is Heartbeat -> onHeartbeat()
            is BolusEntry -> onBolusEntry(obj)
            is TDDEntry -> onTDDEntry(obj)
            is FillEntry -> onFillEntry(obj)
            else -> {}
        }
    }


    //////// Binder

    private val binder = LocalBinder()
    override fun onBind(intent: Intent?): IBinder {
        aapsLogger.debug(LTag.PUMP, "Binding service")
        return binder
    }

    inner class LocalBinder : Binder() {
        val serviceInstance: ApexService
            get() = this@ApexService
    }

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        aapsLogger.debug(LTag.PUMP, "Service started")
        return START_STICKY
    }
}
