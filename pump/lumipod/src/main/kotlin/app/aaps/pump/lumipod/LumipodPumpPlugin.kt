package app.aaps.pump.lumipod

import android.content.Context
import android.os.SystemClock
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.pump.defs.TimeChangeType
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.pump.PumpSync.TemporaryBasalType
import app.aaps.core.interfaces.pump.defs.fillFor
import app.aaps.core.interfaces.queue.Command
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.withClick
import app.aaps.core.ui.compose.icons.IcPluginEquil
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.pump.equil.EquilConst
import app.aaps.pump.equil.data.RunMode
import app.aaps.pump.equil.database.EquilTempBasalRecord
import app.aaps.pump.equil.driver.definition.BasalSchedule
import app.aaps.pump.equil.driver.definition.BluetoothConnectionState
import app.aaps.pump.equil.events.EventEquilAlarm
import app.aaps.pump.equil.events.EventEquilDataChanged
import app.aaps.pump.equil.keys.EquilBooleanKey
import app.aaps.pump.equil.keys.EquilBooleanPreferenceKey
import app.aaps.pump.equil.keys.EquilStringKey
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.command.BaseCmd
import app.aaps.pump.lumipod.keys.LumipodBooleanKey
import app.aaps.pump.lumipod.keys.LumipodIntKey
import app.aaps.pump.lumipod.keys.LumipodIntentKey
import app.aaps.pump.lumipod.keys.LumipodStringKey
import app.aaps.pump.lumipod.manager.LumipodAlarmAckQueue
import app.aaps.pump.lumipod.manager.LumipodAlarmEvent
import app.aaps.pump.lumipod.manager.LumipodAlarmTable
import app.aaps.pump.lumipod.manager.LumipodBolusGate
import app.aaps.pump.lumipod.manager.LumipodCommandOwner
import app.aaps.pump.lumipod.manager.LumipodCommandOwnerTimeoutException
import app.aaps.pump.lumipod.manager.LumipodHistoryWalk
import app.aaps.pump.lumipod.manager.LumipodIdentity
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.LumipodReservoirAlarm
import app.aaps.pump.lumipod.manager.LumipodReservoirFilter
import app.aaps.pump.lumipod.manager.LumipodStatusCodec
import app.aaps.pump.lumipod.manager.LumipodToneProbe
import app.aaps.pump.lumipod.manager.LumipodToneProbeRunner
import app.aaps.pump.lumipod.manager.command.CmdBasalSet
import app.aaps.pump.lumipod.manager.command.CmdBolusRatioSet
import app.aaps.pump.lumipod.manager.command.CmdEventConfirmSet
import app.aaps.pump.lumipod.manager.command.CmdHistoryGet
import app.aaps.pump.lumipod.manager.command.CmdLargeBasalSet
import app.aaps.pump.lumipod.manager.command.CmdLumipodSession
import app.aaps.pump.lumipod.manager.command.CmdRawGet
import app.aaps.pump.lumipod.manager.command.CmdRunningModeGet
import app.aaps.pump.lumipod.manager.command.CmdSmartModeGet
import app.aaps.pump.lumipod.manager.command.CmdSettingGet
import app.aaps.pump.lumipod.manager.command.CmdSettingSet
import app.aaps.pump.lumipod.manager.command.CmdTempBasalSet
import app.aaps.pump.lumipod.manager.command.CmdTimeSet
import app.aaps.core.interfaces.utils.DateUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.joda.time.DateTime
import org.joda.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey as MetroIntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.math.max

/**
 * Lumipod pump plugin — registers the driver in Config Builder and routes commands to the
 * shared [EquilManager]/BLE transport reused from `pump:equil`. Pairing and reconnecting are
 * the *same* protocol on this pump (confirmed via live capture 2026-08-07, see
 * [app.aaps.pump.lumipod.manager.LumipodSession] kdoc) — both go through
 * [app.aaps.pump.lumipod.manager.command.CmdLumipodSession], not a separate pairing
 * handshake. Delivery/history commands run afterward using the session key it establishes.
 */
// Pump plugin registration — @IntKey range 1000-1200
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@MetroIntKey(1170)
@SingleIn(AppScope::class)
class LumipodPumpPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    override val rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    private val rxBus: RxBus,
    private val context: Context,
    private val pumpSync: PumpSync,
    private val equilManager: EquilManager,
    private val lumipodCommandOwner: LumipodCommandOwner,
    private val lumipodOperationalState: LumipodOperationalState,
    private val reservoirFilter: LumipodReservoirFilter,
    private val pumpEnactResultProvider: () -> PumpEnactResult,
    private val constraintsChecker: ConstraintsChecker,
    private val dateUtil: DateUtil,
    notificationManager: NotificationManager
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .composeContent { _ -> app.aaps.pump.lumipod.compose.LumipodComposeContent() }
        .icon(IcPluginEquil)
        .pluginName(TextRef.AndroidRes(R.string.lumipod_name))
        .description(TextRef.AndroidRes(R.string.lumipod_pump_description)),
    ownPreferences = EquilBooleanKey.entries + EquilBooleanPreferenceKey.entries +
        EquilStringKey.entries + LumipodStringKey.entries +
        LumipodIntKey.entries + LumipodIntentKey.entries + LumipodBooleanKey.entries,
    aapsLogger, rh, preferences, commandQueue, notificationManager
), Pump {

    override val pumpDescription: PumpDescription = PumpDescription().fillFor(PumpType.EQUIL).apply {
        isExtendedBolusCapable = false
        extendedBolusStep = 0.0
        extendedBolusDurationStep = 0.0
        extendedBolusMaxDuration = 0.0
        extendedBolusMinAmount = 0.0
    }

    private var scope: CoroutineScope? = null

    // Guards CmdLumipodSession establishment against re-entrant connect()/getPumpStatus() calls.
    // Without this, a second call landing while a session is still mid-handshake calls
    // equilManager.connect() again, which re-enters EquilBLE.connect() and unconditionally nulls
    // EquilBLE.baseCmd if the link isn't yet marked connected -- wiping the in-flight session's
    // transport reference out from under it (silently dropped response frames, stalled session,
    // and the AEADBadTagException seen on the next command that reuses the now-corrupted state).
    private val sessionEstablishInProgress = AtomicBoolean(false)

    // PLAN O.2 (2026-08-30): this used to be the ONLY coordination between AAPS's CommandQueue
    // and the fill screen -- and it did not actually provide mutual exclusion: it was (and is)
    // consulted in exactly two places, disconnect() and getPumpStatus(), so nothing ever stopped
    // a bolus/TBR/basal-profile push from reaching equilManager.executeCmd while a fill was in
    // progress. Real mutual exclusion is now provided by [LumipodCommandOwner] -- every call that
    // touches the pump link, from either domain, is serialised on its single worker thread. This
    // flag survives PLAN O.2 only as the policy decision its two call sites already were: don't
    // bother tearing down the BLE link or firing an extra status poll while the fill screen is
    // open. Removing it would not reintroduce the O.2.0 race (the owner still prevents that); it
    // would just mean disconnect()/getPumpStatus() do a little unnecessary work during a fill.
    private val connectionHeldForFill = AtomicBoolean(false)
    @Volatile private var activeBolus: ActiveBolus? = null

    /**
     * P.E4 (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): the newest user-facing pump alarm
     * this session saw, kept so [clearPumpAlarm] can acknowledge the real event
     * (eventIndex/event/eventValue straight off its history record) instead of the reservoir-low
     * hardcode. Volatile: written from the alarm subscriber's scope, read from the preference
     * button's. Session-scoped on purpose — after a restart no alarm has been seen yet and the
     * fallback below still gives the button its old meaning.
     */
    private val activeAlarms = LumipodAlarmAckQueue()

    // The pump reliably redelivers round-3's response a second time ~150-300ms after the first
    // (confirmed live to sometimes take up to ~170ms to fully arrive chunk-by-chunk). If baseCmd
    // has already switched to the next command by the time that redelivery lands, it's mistaken
    // for that command's real response (LumipodOperationalState.isStaleResponse rejects it, but
    // only after the real response's arrival window has already passed). Staying on the completed
    // CmdLumipodSession a little longer lets its own `completed` guard absorb the duplicate before
    // anything else can claim baseCmd.
    private val sessionDrainDelayMs = 400L

    // The [Pump] interface exposes reservoir/battery as StateFlow (push), while
    // [LumipodReservoirFilter]/[LumipodStatusCodec] are plain pull-based readers keyed off the raw
    // EquilManager advertisement. These are updated from the EventEquilDataChanged collector below,
    // the single place every raw sample passes through (see that collector's kdoc).
    private val _reservoirLevel = MutableStateFlow(PumpInsulin(0.0))
    override val reservoirLevel: StateFlow<PumpInsulin> = _reservoirLevel.asStateFlow()
    private val _batteryLevel = MutableStateFlow<Int?>(null)
    override val batteryLevel: StateFlow<Int?> = _batteryLevel.asStateFlow()

    override val lastDataTime: StateFlow<Long> = equilManager.lastConnectionFlow

    // Not implemented (same as before this port) -- Lumipod's bolus path syncs directly through
    // [PumpSync.syncBolusWithPumpId] below rather than through EquilManager.bolus(), so
    // EquilManager's own lastBolusTimeFlow/lastBolusAmountFlow never move for this driver.
    override val lastBolusTime: StateFlow<Long?> = MutableStateFlow(null)
    override val lastBolusAmount: StateFlow<PumpInsulin?> = MutableStateFlow(null)

    override val baseBasalRate: PumpRate
        get() = PumpRate(if (isSuspended()) 0.0 else equilManager.equilState?.basalSchedule?.rateAt(toDuration(DateTime.now())) ?: 0.0)

    override suspend fun onStart() {
        super.onStart()
        equilManager.init()
        val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scope = newScope

        rxBus.toFlow(EventEquilDataChanged::class)
            .collectResilient(newScope, aapsLogger, LTag.PUMP) {
                // PLAN O.3.2: this fires on every EquilManager.decodeData -- i.e. once per BLE
                // advertisement, before anything else in this plugin reads currentInsulin -- so it
                // is the one place that sees every raw sample, not just whichever one happened to
                // be in equilState when some other code later looked. Feed it through the
                // plausibility filter here; every other read site below reads back
                // reservoirFilter.currentValue, never equilState.currentInsulin directly.
                //
                // LumipodStatusCodec.decodeReservoir needs BOTH raw bytes -- the reservoir's 9th bit
                // lives in equilState.battery, not currentInsulin -- so both must be read together,
                // from the same advertisement, before either is used.
                // battery is null until the first status arrives; without the raw byte the 9th
                // reservoir bit cannot be decoded, so leave both levels as they were.
                equilManager.equilState?.let { state ->
                    val rawBattery = state.battery ?: return@let
                    reservoirFilter.evaluate(LumipodStatusCodec.decodeReservoir(rawBattery, state.currentInsulin), connectionHeldForFill.get())
                    _reservoirLevel.value = PumpInsulin(reservoirFilter.currentValue?.toDouble() ?: 0.0)
                    _batteryLevel.value = LumipodStatusCodec.decodeBattery(rawBattery)
                }
                playAlarm()
            }
        rxBus.toFlow(EventEquilAlarm::class)
            .collectResilient(newScope, aapsLogger, LTag.PUMP) { eventEquilAlarm ->
                // doc/LUMIPOD_ALARM_TABLE_AUDIT_PLAN_2026-09-03.md: some (port, type, level) triples
                // in equil's shared alarm table don't mean the same thing on Lumipod hardware, and a
                // null triple (an alarm not raised from a history record) stays unclassifiable —
                // both filters below are deliberate no-ops for it. P.E2 of
                // doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md re-attached the record's raw
                // triple to this event, so the audit filters work on real data again.
                if (!LumipodAlarmTable.isKnownFalsePositive(eventEquilAlarm.port, eventEquilAlarm.type, eventEquilAlarm.level)) {
                    // P.E3: the official 2.4.2 app popups its ALERT_TYPE events no matter what it is
                    // doing at that moment. Occlusion typically builds up while basal runs — the old
                    // bolus-performing-only gate let the pod stop delivery with no notice, no sound
                    // and no status change. Records outside the ALERT set are ordinary notifications
                    // on the official app too; they surface in the logs (see CmdHistoryGet), not as
                    // popups.
                    if (LumipodAlarmTable.isUserFacingAlarm(eventEquilAlarm.port, eventEquilAlarm.type, eventEquilAlarm.level)) {
                        notificationManager.dismiss(NotificationId.EQUIL_ALARM)
                        // An old record replayed late by the P.E1 history walk must not blare
                        // (sound=false, exactly like equil's own subscriber).
                        notificationManager.post(
                            NotificationId.EQUIL_ALARM, eventEquilAlarm.tips,
                            sound = if (eventEquilAlarm.sound) AlarmSound.ALARM else null
                        )
                        activeAlarms.remember(eventEquilAlarm)
                    }
                    commandQueue.performing()?.let {
                        if (it.commandType == Command.CommandType.BOLUS) {
                            stopBolusDelivering()
                        }
                    }
                }
            }
        preferences.observe(LumipodIntKey.BolusSpeed).drop(1).collectResilient(newScope, aapsLogger, LTag.PUMP) {
            // PLAN M.5: never read BolusSpeed raw -- clamp guards a stale/out-of-range persisted
            // value instead of feeding it straight into the wire payload.
            val rateTenths = LumipodIntKey.clampedBolusRateTenths(preferences)
            commandQueue.customCommand(CmdBolusRatioSet(rateTenths, aapsLogger, preferences, equilManager, lumipodOperationalState))
        }
        preferences.observe(LumipodIntKey.LowInsulinThreshold).drop(1).collectResilient(newScope, aapsLogger, LTag.PUMP) {
            updateLowInsulinThreshold()
        }
        // 2026-09-11: fires on either half of the auto-off pair changing -- the switch
        // (LumipodBooleanKey.AutoOffEnabled) decides 0-vs-nonzero, the hours preference only
        // supplies the nonzero value. See updateAutoOffTime()'s own comment for why.
        preferences.observe(LumipodIntKey.AutoOffTimeHours).drop(1).collectResilient(newScope, aapsLogger, LTag.PUMP) {
            updateAutoOffTime()
        }
        preferences.observe(LumipodBooleanKey.AutoOffEnabled).drop(1).collectResilient(newScope, aapsLogger, LTag.PUMP) {
            updateAutoOffTime()
        }
        preferences.observe(DoubleKey.SafetyMaxBolus).drop(1).collectResilient(newScope, aapsLogger, LTag.PUMP) { resendPumpSettings() }
        preferences.observe(DoubleKey.ApsMaxBasal).drop(1).collectResilient(newScope, aapsLogger, LTag.PUMP) { resendPumpSettings() }
    }

    override suspend fun onStop() {
        super.onStop()
        scope?.cancel()
        scope = null
    }

    private suspend fun updateLowInsulinThreshold() {
        val command = CmdSettingGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
        val result = commandQueue.customCommand(command)
        // 2026-09-16 field report: changing this preference produced the local AAPS warning but the
        // pump's own alarm never followed, and nothing here could say why -- a failed GET/SET round
        // trip returned silently, indistinguishable from a successful one except by testing on
        // hardware. Both halves now log loudly on failure so the next report has a cause instead of
        // a guess.
        if (!result.success) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod updateLowInsulinThreshold: settings read failed, threshold not written to pump (${result.comment})")
            return
        }
        val settings = command.settings
        if (settings == null) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod updateLowInsulinThreshold: settings read succeeded but returned no payload, threshold not written to pump")
            return
        }
        // PLAN P.1: the threshold lives at byte 8, not byte 4. This used to write settings[4]/[5],
        // which is the low half of `autoCloseTime` (43200 = 12 h) -- so the preference never
        // reached the pump at all (no AAPS-side attempt could ever provoke the low-reservoir alarm)
        // and every change clobbered a confirmed-writable timer with `units * RATE_SCALE`. The
        // offset, the 50 U clamp and the echo-back of every other byte now live in one tested place
        // next to the payload layout that defines them.
        val threshold = preferences.get(LumipodIntKey.LowInsulinThreshold)
        val updated = CmdSettingSet.withLowInsulinThreshold(settings, threshold)
        val setResult = commandQueue.customCommand(CmdSettingSet(updated, aapsLogger, preferences, equilManager, lumipodOperationalState))
        if (!setResult.success) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod updateLowInsulinThreshold: write to pump failed, threshold=$threshold (${setResult.comment})")
        } else {
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod updateLowInsulinThreshold: pump threshold set to $threshold U")
        }
    }

    // 2026-09-11: exposes the pump's own delivery auto-suspend safety timer (see
    // LumipodIntKey.AutoOffTimeHours' kdoc) so it can be raised, lowered or otherwise deliberately
    // set from AAPS instead of only being whatever the official app last configured -- nothing
    // else ever resets or rewrites it, so it silently keeps whatever value pairing left behind.
    // Fires on either half of the pair changing: the switch (LumipodBooleanKey.AutoOffEnabled)
    // decides 0-vs-nonzero, the hours preference only supplies the nonzero value. Reading the
    // switch here rather than trusting CmdSettingSet.withAutoOffTime's own hours<=0 handling alone
    // is deliberate -- it is what lets turning the switch off write a real 0 without the user
    // having to separately drive the hours picker down to some sentinel first.
    private suspend fun updateAutoOffTime() {
        val command = CmdSettingGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
        val result = commandQueue.customCommand(command)
        // 2026-09-16: same silent-failure gap as updateLowInsulinThreshold() -- see that function's
        // comment for why this now logs instead of returning quietly.
        if (!result.success) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod updateAutoOffTime: settings read failed, auto-off not written to pump (${result.comment})")
            return
        }
        val settings = command.settings
        if (settings == null) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod updateAutoOffTime: settings read succeeded but returned no payload, auto-off not written to pump")
            return
        }
        val hours = if (preferences.get(LumipodBooleanKey.AutoOffEnabled)) preferences.get(LumipodIntKey.AutoOffTimeHours) else 0
        val updated = CmdSettingSet.withAutoOffTime(settings, hours)
        val setResult = commandQueue.customCommand(CmdSettingSet(updated, aapsLogger, preferences, equilManager, lumipodOperationalState))
        if (!setResult.success) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod updateAutoOffTime: write to pump failed, hours=$hours (${setResult.comment})")
        } else {
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod updateAutoOffTime: pump auto-off set to $hours h")
        }
    }

    /**
     * PLAN P.7: user-triggered acknowledgement of the pump's own alarm latch (the orange LED),
     * wired to the "Clear pump alarm" preference button below. **Never call this automatically**
     * — not from [playAlarm], a status poll, or connect handling. The lit LED is the user's own
     * signal that something is wrong; clearing it without the user asking would be a safety
     * regression, not a convenience. See [CmdEventConfirmSet]'s kdoc for the wire-level safety
     * argument (why this must go out on `PORT_CONFIG`, never `PORT_CONTROL`).
     *
     * P.E4 (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): the record layout is a fact now,
     * not a hypothesis — [CmdHistoryGet] reads port/type/level straight from bytes `[20..22]` and
     * the eventValue from `[23]`, matching the official 2.4.2 app's PumpEventType exactly (P.7's
     * "uncomposable" record 1705 was a logging artifact of the old toString, resolved in the
     * plan). HW 2026-11-25 showed a single last-seen alarm is not enough: the pod can latch more
     * than one event, and a tap waits behind dosing commands while new records arrive, so the
     * button acked reservoir-low while the occlusion stayed latched. [activeAlarms] now keeps every
     * unacknowledged alert and this function acks each one; an event the pump refuses stays queued.
     * Before any alarm has arrived, the old fallback stands (most recent reservoir-low against the
     * current historyIndex, eventValue 0) so the button keeps a sensible no-alarm-seen meaning.
     * Ack responses are verified (`ackStatus == ACK_OK`), unlike the first hardware trial.
     */
    private suspend fun clearPumpAlarm() {
        val targets = activeAlarms.snapshot()
        if (targets.isEmpty()) {
            val eventIndex = equilManager.equilState?.historyIndex ?: run {
                notificationManager.post(NotificationId.EQUIL_ALARM, rh.gs(app.aaps.pump.equil.R.string.equil_error))
                return
            }
            acknowledgeAlarm(LumipodAlarmAckQueue.Target(eventIndex, LumipodAlarmEvent.WARNING_PUMP_RESERVOIR_LOW, 0))
            return
        }
        // HW 2026-11-25: a single last-seen alarm was not enough — the pod can latch more than one
        // event, and a tap waits in the command queue while new records arrive. Ack every
        // unacknowledged alert; an event the pump refuses (ackStatus != OK) stays queued for retry.
        aapsLogger.info(LTag.PUMPCOMM, "Clear pump alarm: ${targets.size} active event(s)")
        for (target in targets) {
            acknowledgeAlarm(target)
        }
    }

    private suspend fun acknowledgeAlarm(target: LumipodAlarmAckQueue.Target) {
        val command = CmdEventConfirmSet(
            eventIndex = target.eventIndex,
            event = target.event,
            eventValue = target.eventValue,
            aapsLogger = aapsLogger,
            preferences = preferences,
            equilManager = equilManager,
            operationalState = lumipodOperationalState
        )
        val result = commandQueue.customCommand(command)
        val name = LumipodAlarmEvent.nameOf(target.event) ?: "0x${target.event.toString(16)}"
        aapsLogger.info(
            LTag.PUMPCOMM,
            "Clear pump alarm $name eventIndex=${target.eventIndex} event=${target.event} " +
                "eventValue=${target.eventValue} success=${result.success} ackStatus=${command.ackStatus}"
        )
        if (result.success && command.ackStatus == ACK_OK) {
            activeAlarms.acknowledge(target)
        }
    }

    /**
     * P.T2 (doc/LUMIPOD_TONE_GET_PROBE_PLAN_2026-11-25.md): read-only probe for an undocumented
     * pump-side tone/vibration field. Only GET commands are built; no state is written to the pod.
     * Runs in pluginScope so it never awaits a customCommand from the queue worker itself.
     */
    private suspend fun toneProbeControlMatchesReference(): Boolean {
        val reference = CmdSmartModeGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
        val referenceResult = commandQueue.customCommand(reference)
        val raw = CmdRawGet("0303", 0x07, aapsLogger, preferences, equilManager, lumipodOperationalState)
        val rawResult = commandQueue.customCommand(raw)
        val rawValue = raw.lastPlaintext?.getOrNull(6)?.toInt()?.and(0xff)
        if (!referenceResult.success || !rawResult.success || reference.value == null || rawValue == null) {
            aapsLogger.warn(LTag.PUMPCOMM, "P.T tone probe control inconclusive; aborting sweep")
            return false
        }
        if (reference.value != rawValue) {
            aapsLogger.warn(LTag.PUMPCOMM, "P.T tone probe control mismatch: reference=${reference.value} raw=$rawValue; aborting sweep")
            return false
        }
        return true
    }

    private fun startToneProbe() {
        pluginScope.launch {
            if (commandQueue.performing() != null) {
                aapsLogger.warn(LTag.PUMPCOMM, "P.T tone probe skipped: pump queue is busy")
                return@launch
            }
            if (!toneProbeControlMatchesReference()) return@launch
            aapsLogger.info(LTag.PUMPCOMM, "P.T tone probe started (read-only, up to 194 GETs)")
            val results = LumipodToneProbeRunner.run(
                send = { probe ->
                    val command = CmdRawGet(probe.port, probe.subtype, aapsLogger, preferences, equilManager, lumipodOperationalState)
                    val result = commandQueue.customCommand(command)
                    val plaintext = command.lastPlaintext
                    val error = when {
                        plaintext != null && result.success -> null
                        result.comment.contains("BAD_DECRYPT") -> "BAD_DECRYPT"
                        result.comment.contains("STALE_FRAME") -> "STALE_FRAME"
                        else -> "no reply"
                    }
                    LumipodToneProbe.Result(probe, plaintext, error)
                },
                log = { aapsLogger.debug(LTag.PUMPCOMM, it) },
                pause = { delay(150) }
            )
            val candidates = LumipodToneProbe.soundLikeCandidates(results)
            aapsLogger.info(LTag.PUMPCOMM, "P.T tone probe finished: ${results.size} probes, candidates=$candidates")
        }
    }

    override fun isInitialized(): Boolean = true

    // PLAN O.2: the one and only place `equilManager.executeCmd`/`connect`/`closeBleAuto` may be
    // called from in this class -- every call site below routes through one of these three
    // instead of calling `equilManager` directly, so it is serialised against the fill screen's
    // traffic on [LumipodCommandOwner]'s single worker. Each wraps exactly one leaf `equilManager`
    // call; none of them nest a second [LumipodCommandOwner.runBlocking] call inside the action,
    // which is what keeps this deadlock-free (see [LumipodCommandOwner] kdoc).
    private fun executeViaOwner(command: BaseCmd): PumpEnactResult =
        try {
            lumipodCommandOwner.runBlocking(
                pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.lumipod_command_owner_unavailable))
            ) { equilManager.executeCmd(command) }
        } catch (e: LumipodCommandOwnerTimeoutException) {
            // This command may still be running on the owner's worker and may still reach the pump
            // -- NOT the same as a clean failure (see LumipodCommandOwner kdoc, "bounded wait").
            // success/enacted stay false because we cannot claim success either; the comment is the
            // only place PumpEnactResult lets us say this is UNKNOWN rather than "did not happen".
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod executeViaOwner: ${e.message} -- outcome UNKNOWN, do not resend blindly")
            pumpEnactResultProvider().success(false).enacted(false)
                .comment(rh.gs(R.string.lumipod_command_unknown_stalled))
        }

    private fun connectViaOwner() {
        try {
            lumipodCommandOwner.runBlocking(Unit) { equilManager.connect() }
        } catch (e: LumipodCommandOwnerTimeoutException) {
            // connect() does not actuate the pump, so -- unlike executeViaOwner above -- it is safe
            // to treat this the same as the pre-existing "owner unavailable" default (Unit, no
            // result to falsify); still logged loudly since it signals the same underlying stall.
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod connectViaOwner: ${e.message}")
        }
    }

    private fun disconnectViaOwner() {
        try {
            lumipodCommandOwner.runBlocking(Unit) { equilManager.closeBleAuto() }
        } catch (e: LumipodCommandOwnerTimeoutException) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod disconnectViaOwner: ${e.message}")
        }
    }

    override fun isConnected(): Boolean {
        if (!isPaired()) return true
        return equilManager.equilState?.bluetoothConnectionState == BluetoothConnectionState.CONNECTED
    }

    override fun isConnecting(): Boolean {
        if (!isPaired()) return false
        return equilManager.equilState?.bluetoothConnectionState == BluetoothConnectionState.CONNECTING
    }

    override fun isBusy(): Boolean = false
    override fun isHandshakeInProgress(): Boolean = false

    override fun connect(reason: String) {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod connect: $reason")
        // Operational keys are valid only for the BLE connection that established them.
        if (lumipodOperationalState.isActive && equilManager.equilState?.bluetoothConnectionState != BluetoothConnectionState.CONNECTED) {
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod: link dropped, invalidating stale session")
            lumipodOperationalState.clear()
        }
        if (!isPaired() || lumipodOperationalState.isActive) {
            connectViaOwner()
            return
        }
        val identity = LumipodIdentity.saved(preferences)
        if (identity == null) {
            // A session needs the identity this install paired with. Without one it could only be
            // rejected -- and it must never be replaced by a guess, which could bind a freed pump.
            aapsLogger.warn(LTag.PUMPCOMM, "Lumipod connect: no pairing identity stored, not opening a session")
            return
        }
        if (!sessionEstablishInProgress.compareAndSet(false, true)) {
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod connect: session establishment already in progress, skipping")
            return
        }
        try {
            connectViaOwner()
            val sessionCmd = CmdLumipodSession(identity, aapsLogger, preferences, equilManager, lumipodOperationalState)
            executeViaOwner(sessionCmd)
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod session: ${lumipodOperationalState.isActive}")
            if (lumipodOperationalState.isActive) SystemClock.sleep(sessionDrainDelayMs)
        } finally {
            sessionEstablishInProgress.set(false)
        }
    }

    override fun disconnect(reason: String) {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod disconnect: $reason")
        if (connectionHeldForFill.get()) {
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod disconnect suppressed (fill in progress): $reason")
            return
        }
        disconnectViaOwner()
    }

    fun holdConnectionForFill(hold: Boolean) {
        connectionHeldForFill.set(hold)
    }

    /**
     * Release the pump and forget it locally.
     *
     * The pump keeps rejecting every identity but the one it first bound to until it is told to let
     * go. The official app's "cancel pump control" does that with the session handshake whose round 2
     * carries 32 zero bytes instead of the echoed nonce (see [LumipodSession.buildRound2UnbindRequest]);
     * the pump echoes it back as its acknowledgement. Only after that acknowledgement is the stored
     * identity dropped, so a pump that could not be reached stays recoverable with the same identity.
     * The local pairing data (address, serial, credentials) is cleared either way.
     *
     * @return true when the pump acknowledged the unbind.
     */
    fun forceDisconnectAndUnpair(): Boolean {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod forceDisconnectAndUnpair")
        connectionHeldForFill.set(false)
        var released = false
        try {
            val identity = LumipodIdentity.saved(preferences)
            if (isPaired() && identity != null) {
                lumipodOperationalState.clear()
                connectViaOwner()
                val unbind = CmdLumipodSession(identity, aapsLogger, preferences, equilManager, lumipodOperationalState, unbind = true)
                val result = executeViaOwner(unbind)
                released = result.success
                aapsLogger.warn(LTag.PUMPCOMM, "Lumipod pump unbind: success=${result.success} (${result.comment})")
            } else {
                aapsLogger.warn(LTag.PUMPCOMM, "Lumipod pump unbind skipped: paired=${isPaired()} identityStored=${identity != null}")
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod pump unbind failed: ${e.message}")
        }
        lumipodOperationalState.clear()
        disconnectViaOwner()
        equilManager.equilState?.address = ""
        equilManager.equilState?.serialNumber = ""
        preferences.remove(LumipodStringKey.Device)
        preferences.remove(LumipodStringKey.Password)
        if (released) LumipodIdentity.clear(preferences)
        return released
    }

    /**
     * Full recovery — mirrors official app exitLogin + recoverSystem:
     * 1. Force-unpair + clear BLE + clear credentials
     * 2. Reset all EquilState fields (run mode, insulin, battery, basal)
     * 3. Mark as DISCONNECTED
     */
    fun forceRecover() {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod forceRecover: full state reset")
        forceDisconnectAndUnpair()
        equilManager.equilState?.runMode = null
        equilManager.equilState?.currentInsulin = 0
        equilManager.equilState?.battery = 0
        equilManager.equilState?.basalSchedule = null
        equilManager.setBluetoothConnectionState(BluetoothConnectionState.DISCONNECTED)
        // A new pod's first real advertisement must never be compared against a previous pod's
        // stale accepted reservoir value (PLAN O.3.2).
        reservoirFilter.reset()
        _reservoirLevel.value = PumpInsulin(0.0)
        _batteryLevel.value = null
    }

    override fun stopConnecting() {}

    private fun isPaired(): Boolean = !equilManager.equilState?.address.isNullOrEmpty()

    override fun isSuspended(): Boolean {
        val runMode = equilManager.equilState?.runMode
        // P.S2: an open delivery-stopping fault (occlusion, motor error, empties, ...) suspends the
        // pump even while runMode still reads RUN — lumipod's runMode is unreliable anyway (PLAN
        // M.4), so this persisted, evidence-cleared state is the one honest signal. The loop
        // suspends itself (SUSPENDED_BY_PUMP) on this and resumes when delivery is proven back.
        return if (isPaired()) runMode == RunMode.SUSPEND || runMode == RunMode.STOP || equilManager.isDeliveryStopped() else true
    }

    override suspend fun getPumpStatus(reason: String) {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod getPumpStatus: $reason")
        if (connectionHeldForFill.get()) {
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod getPumpStatus skipped: fill in progress")
            return
        }
        if (!isPaired()) return
        val identity = LumipodIdentity.saved(preferences)
        if (identity == null) {
            aapsLogger.warn(LTag.PUMPCOMM, "Lumipod getPumpStatus: no pairing identity stored, not opening a session")
            return
        }
        if (!lumipodOperationalState.isActive && sessionEstablishInProgress.compareAndSet(false, true)) {
            try {
                val sessionCmd = CmdLumipodSession(identity, aapsLogger, preferences, equilManager, lumipodOperationalState)
                val sessionResult = executeViaOwner(sessionCmd)
                aapsLogger.debug(LTag.PUMPCOMM, "Lumipod session establishment: ${sessionResult.success}")
                if (lumipodOperationalState.isActive) SystemClock.sleep(sessionDrainDelayMs)
            } finally {
                sessionEstablishInProgress.set(false)
            }
        }
        // CmdRunningModeGet runs last, matching the official app's ordering. Be aware this does
        // NOT make the mode readable: PLAN M.1 predicted that exchanging other commands first
        // would unlock the real 4-byte reply, and PLAN M.4 disproved it — with
        // CmdHistoryGet running before it, `02 00` still returned the static 20-byte descriptor
        // twice. A btsnoop comparison showed our request is byte-for-byte structurally identical
        // to the official app's, so the pump picks its reply from its own state and no ordering,
        // repetition or port change can affect it. The run mode therefore comes from the
        // acknowledged CmdModelSet instead (PLAN M.4.1); this call is kept only so that a pump
        // which ever does answer properly can still correct the value.
        //
        // Both customCommand calls below are fire-and-forget (queue-worker deadlock guard — don't
        // unwrap the .launch. See CommandQueue kdoc): getPumpStatus can itself be invoked from the
        // queue worker's own polling, so awaiting another customCommand here directly would
        // deadlock against the same worker that must process it.
        pluginScope.launch {
            // P.E1 (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): walk the backlog like equil
            // does (EquilManager.loadEquilHistory), oldest first, at most
            // LumipodHistoryWalk.MAX_PER_POLL records per status poll. The old single read fired one
            // CmdHistoryGet at the pod-state index, which freezes while connected, so events recorded
            // after the connect-time advert harvest — an occlusion, most importantly — were read only
            // by luck. The pointer itself advances in CmdHistoryGet on each successful decode.
            //
            // Concurrency note: CommandQueue.customCommand dedups same-class commands and each call
            // awaits its command's completion, so these reads go out strictly one at a time and at
            // most ONE history read is ever ahead of a bolus. Two overlapping polls can rarely
            // double-issue or bounce one enqueue (a command's completion lands before
            // resetPerforming) — the record is then skipped or duplicated for that poll only and the
            // next poll replans from the last-read pointer. Do not "optimize" this loop into a
            // batched or awaited enqueue: both re-open the bolus-blocking window this walk was
            // designed not to have.
            //
            // A failed read stops the walk (equil's `else break`): the pointer advances only on a
            // successful decode, so continuing past a failure would let a later success jump it
            // over the record that failed — that record, possibly the occlusion itself, would
            // never be read again. Stopping leaves the pointer where it is; the next poll replans
            // and retries from there.
            for (walkIndex in LumipodHistoryWalk.indicesToRead(equilManager.getStartHistoryIndex(), equilManager.getHistoryIndex())) {
                val result = commandQueue.customCommand(CmdHistoryGet(walkIndex, aapsLogger, preferences, dateUtil, rh, rxBus, equilManager, lumipodOperationalState))
                if (!result.success) break
            }
            // PLAN N.1: CmdDeviceInfoGet intentionally NOT queued here. It accounted for all 135
            // BAD_DECRYPT errors in the N.0 baseline window and failed 100% of the time (3 retries
            // each, every status poll): it's the only operational command that extends BaseCmd
            // instead of LumipodOperationalCmd and encrypts with the pairing password instead of
            // the session key, a leftover from before the session protocol was understood. The
            // official app never sends a device-info command, nothing in this driver consumes the
            // result (queued with a null callback), and the serial number already comes from
            // equilState.serialNumber, set at pairing. Do not re-add it without a working reference
            // for what a correct request looks like — see doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md § PLAN N.1.
            commandQueue.customCommand(CmdRunningModeGet(aapsLogger, preferences, equilManager, lumipodOperationalState))
            // P.SM4: warn only. Auto-disabling here would change delivery behavior on a pod the
            // operator may already be running in smart mode; the plan limits that action to pairing.
            val smartGet = CmdSmartModeGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
            val smartResult = commandQueue.customCommand(smartGet)
            val smartState = smartGet.value
            if (smartResult.success && smartState != null && smartState != 0) {
                aapsLogger.warn(LTag.PUMPCOMM, "Lumipod smart mode is ON — pod may act autonomously; disable at pairing or in the official app")
            }
        }
    }

    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setNewBasalProfile")
        val mode = equilManager.equilState?.runMode
        // runMode is null until something sets it, and the only thing that ever does is the
        // fill wizard's one-time CmdModelSet(RUN) at initial pod setup (LumipodFillFragment) --
        // CmdRunningModeGet's reply is a confirmed dead end (see the PLAN M.4 note in
        // getPumpStatus()) and never supplies a real value. Re-pairing an already-running pod
        // (app reinstall, forceRecover, phone swap) correctly skips the fill wizard, so runMode
        // is stuck at null forever with no other path to recover it -- treating that as "pump
        // confirmed not running" permanently blocked every basal-profile push after any such
        // re-pair. Unknown must be permissive here, same call isSuspended() already makes.
        if (mode == null || mode === RunMode.RUN || mode === RunMode.SUSPEND) {
            val basalSchedule = BasalSchedule.mapProfileToBasalSchedule(profile)
            val maxBasal = max(preferences.get(DoubleKey.ApsMaxBasal), profile.getMaxDailyBasal())
            val settingResult = updateBasalAndBolusLimits(constraintsChecker.getMaxBolusAllowed().value(), maxBasal)
            if (!settingResult.success) return settingResult
            SystemClock.sleep(EquilConst.EQUIL_BLE_NEXT_CMD)
            val result = executeViaOwner(CmdBasalSet(basalSchedule, profile, aapsLogger, preferences, equilManager, lumipodOperationalState))
            if (result.success) equilManager.setBasalSchedule(basalSchedule)
            return result
        }
        return pumpEnactResultProvider().enacted(false).success(false)
            .comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
    }

    // PLAN P.4: read-modify-write of BASAL_RATE_LIMIT/BOLUS_AMOUNT_LIMIT, replacing a constructor
    // that synthesised the whole 20-byte settings blob from hardcoded constants -- silently
    // resetting the low-insulin alarm threshold (PLAN P.1) and AUTO_OFF_TIME on every profile
    // switch and every max-bolus/max-basal change. If the read fails or comes back unparsed, this
    // returns failure without writing anything; there is deliberately no blind-write fallback.
    private fun updateBasalAndBolusLimits(maxBolus: Double, maxBasal: Double): PumpEnactResult {
        val getCommand = CmdSettingGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
        val getResult = executeViaOwner(getCommand)
        val settings = getCommand.settings
        if (!getResult.success || settings == null) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod updateBasalAndBolusLimits: settings read failed, refusing blind write")
            return pumpEnactResultProvider().success(false).enacted(false)
                .comment(rh.gs(R.string.lumipod_settings_read_failed))
        }
        val updated = CmdSettingSet.withBasalAndBolusLimits(settings, maxBolus, maxBasal)
        // Same 500 ms gap this driver puts between every other adjacent pair of operational
        // commands (see the CmdBasalSet call below). P.4 turned one blind write into a read then a
        // write, so this pair is new and needs the pacing the old single command never did.
        SystemClock.sleep(EquilConst.EQUIL_BLE_NEXT_CMD)
        return executeViaOwner(CmdSettingSet(updated, aapsLogger, preferences, equilManager, lumipodOperationalState))
    }

    override fun isThisProfileSet(profile: PumpProfile): Boolean =
        if (!isPaired()) true else equilManager.equilState?.basalSchedule == BasalSchedule.mapProfileToBasalSchedule(profile)

    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult = deliverBolus(detailedBolusInfo)

    override fun stopBolusDelivering() {
        executeViaOwner(CmdLargeBasalSet(0.0, aapsLogger, preferences, equilManager, lumipodOperationalState))
        activeBolus?.let { bolus ->
            val elapsedSeconds = (System.currentTimeMillis() - bolus.startedAt) / 1000.0
            val delivered = calculateDeliveredBolus(bolus.requested, bolus.durationSeconds, elapsedSeconds)
            // pumpSync is suspend in this AAPS version; stopBolusDelivering() is not, so this must
            // be fire-and-forget rather than awaited.
            pluginScope.launch {
                pumpSync.syncBolusWithPumpId(
                    System.currentTimeMillis(), PumpInsulin(delivered), bolus.bolusType, bolus.pumpId, PumpType.EQUIL, serialNumber()
                )
            }
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod bolus cancelled: delivered=$delivered elapsed=$elapsedSeconds")
            activeBolus = null
        }
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod stopBolusDelivering")
    }

    override suspend fun setTempBasalAbsolute(
        absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: TemporaryBasalType
    ): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setTempBasalAbsolute $absoluteRate $durationInMinutes")
        if (durationInMinutes <= 0 || durationInMinutes % BASAL_STEP_DURATION.standardMinutes != 0L) {
            return pumpEnactResultProvider().success(false)
                .comment(rh.gs(app.aaps.pump.equil.R.string.equil_error_set_temp_basal_failed_validation, BASAL_STEP_DURATION.standardMinutes))
        }
        // See setNewBasalProfile() above: runMode is null until the fill wizard's one-time
        // CmdModelSet(RUN), which a re-pair of an already-running pod never runs -- null means
        // "never learned", not "confirmed stopped", so it must not be refused here either.
        val runMode = equilManager.equilState?.runMode
        if (runMode != null && runMode !== RunMode.RUN) {
            return pumpEnactResultProvider().enacted(false).success(false)
                .comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
        }
        // 2026-09-11 field finding: getTempBasalPump() used to run before every single TBR set,
        // spending one whole extra BLE round trip (plus its own EQUIL_BLE_NEXT_CMD pacing) purely
        // to answer "is there an active TBR to cancel first" -- a question already answered
        // locally. Every successful cancelTempBasal()/setTempBasal() call below updates
        // equilManager's cached tempBasal record (see setTempBasal()'s equilManager.setTempBasal()
        // calls), and AAPS's own closed loop is the only thing that ever changes TBRs on this pump,
        // so the cache is a reliable stand-in for a live read. With the pump enforcing its own
        // ~10-14s hard per-connection cap (root-caused via BLE HCI capture: pump-initiated
        // disconnect, reason 0x13, independent of traffic), that extra round trip was consistently
        // eating enough of the budget to push the real SET write's acknowledgement past the cap --
        // observed in the field as a sustained near-100% ambiguous-outcome rate on TBR/bolus sets.
        // Dropping the read cuts the common case from 3 round trips (get+cancel+set) to 2
        // (cancel+set), or to 1 (set) when no TBR is locally active at all.
        val activeTbr = equilManager.getTempBasal()?.let { record ->
            val start = DateTime(record.startTime)
            val end = start.plus(record.duration.toLong())
            val now = DateTime.now()
            (now.isAfter(start) || now.isEqual(start)) && now.isBefore(end)
        } ?: false
        var result = if (activeTbr) cancelTempBasal(true)
        else pumpEnactResultProvider().success(true).enacted(false)
        if (result.success) {
            SystemClock.sleep(EquilConst.EQUIL_BLE_NEXT_CMD)
            result = setTempBasal(absoluteRate, durationInMinutes, false)
            if (result.success) {
                result.isTempCancel = false
                result.duration = durationInMinutes
                result.isPercent = false
                result.absolute = absoluteRate
            }
        }
        return result
    }

    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
        val result = setTempBasal(0.0, 0, true)
        if (result.success) result.isTempCancel = true
        return result
    }

    override suspend fun setTempBasalPercent(
        percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: TemporaryBasalType
    ): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setTempBasalPercent $percent $durationInMinutes")
        return pumpEnactResultProvider().success(false).enacted(false)
            .comment(rh.gs(R.string.lumipod_percent_tbr_not_supported))
    }

    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult =
        pumpEnactResultProvider().enacted(false).success(false)
            .comment(rh.gs(R.string.lumipod_extended_bolus_not_supported))

    override suspend fun cancelExtendedBolus(): PumpEnactResult =
        pumpEnactResultProvider().enacted(false).success(false)
            .comment(rh.gs(R.string.lumipod_extended_bolus_not_supported))

    override suspend fun loadTDDs(): PumpEnactResult = notImplemented("loadTDDs")
    override fun isBatteryChangeLoggingEnabled(): Boolean = false
    override val isFakingTempsByExtendedBoluses: Boolean = false
    override fun canHandleDST(): Boolean = false

    override suspend fun timezoneOrDSTChanged(timeChangeType: TimeChangeType) {
        aapsLogger.debug(LTag.PUMP, "Lumipod DST/timezone changed")
        commandQueue.customCommand(CmdTimeSet(aapsLogger, preferences, equilManager, lumipodOperationalState))
    }

    override fun manufacturer(): ManufacturerType = ManufacturerType.Equil
    override fun model(): PumpType = PumpType.EQUIL
    override fun serialNumber(): String = equilManager.equilState?.serialNumber ?: ""

    override fun executeCustomCommand(customCommand: CustomCommand): PumpEnactResult? {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod executeCustomCommand $customCommand")
        return if (customCommand is BaseCmd) executeViaOwner(customCommand) else null
    }

    private suspend fun setTempBasal(insulin: Double, duration: Int, cancel: Boolean): PumpEnactResult {
        val command = CmdTempBasalSet(insulin, duration, aapsLogger, preferences, equilManager, lumipodOperationalState)
        command.cancel = cancel
        val result = executeViaOwner(command)
        if (result.success) {
            val currentTime = System.currentTimeMillis()
            if (cancel) {
                equilManager.setTempBasal(null)
                pumpSync.syncStopTemporaryBasalWithPumpId(currentTime, currentTime, PumpType.EQUIL, serialNumber())
            } else {
                equilManager.setTempBasal(EquilTempBasalRecord(duration * 60 * 1000, insulin, currentTime))
                pumpSync.syncTemporaryBasalWithPumpId(
                    currentTime, PumpRate(insulin), duration.toLong() * 60 * 1000, true,
                    TemporaryBasalType.NORMAL, currentTime, PumpType.EQUIL, serialNumber()
                )
            }
            result.enacted(true)
        }
        return result
    }

    private suspend fun deliverBolus(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
        // HW 2026-11-25: a 15 U bolus reached an empty, still-priming pod twice because the stale
        // accepted reservoir (290 U) masked the real 0 and PRIMING was never checked. The gate
        // keeps the old "unknown runMode is permissive" rule, but refuses PRIMING outright and
        // only trusts a reservoir reading that is still fresh ([LumipodReservoirFilter.freshValue]).
        when (LumipodBolusGate.check(
            insulin = detailedBolusInfo.insulin,
            runMode = equilManager.equilState?.runMode,
            activationProgress = equilManager.equilState?.activationProgress,
            reservoirUnits = reservoirFilter.freshValue(),
            fillInProgress = connectionHeldForFill.get()
        )) {
            LumipodBolusGate.Rejection.INVALID_AMOUNT            ->
                return pumpEnactResultProvider().success(false).enacted(false)
                    .bolusDelivered(0.0).comment(rh.gs(R.string.lumipod_invalid_input))
            LumipodBolusGate.Rejection.PRIMING                   ->
                return pumpEnactResultProvider().success(false).enacted(false)
                    .bolusDelivered(0.0).comment(rh.gs(R.string.lumipod_pump_priming))
            LumipodBolusGate.Rejection.NOT_RUNNING               ->
                return pumpEnactResultProvider().enacted(false).success(false)
                    .bolusDelivered(0.0).comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
            LumipodBolusGate.Rejection.INSUFFICIENT_RESERVOIR    ->
                return pumpEnactResultProvider().success(false).enacted(false).bolusDelivered(0.0)
                    .comment(rh.gs(app.aaps.pump.equil.R.string.equil_not_enough_insulin))
            LumipodBolusGate.Rejection.NONE                      -> Unit
        }
        // PLAN M.3: the stored preference is U/min x 10 (an IntPreferenceKey can't hold a fraction).
        // PLAN M.5: read through the clamp, not preferences.get() directly -- a stale/out-of-range
        // stored value (e.g. the pre-M.3 speed index) must fall back to the default, not be divided
        // by 10 blindly. K.3.5's cancelled-bolus accounting shares this same rateUPerMin value below.
        val rateUPerMin = LumipodIntKey.clampedBolusRateTenths(preferences) / 10.0
        val result = executeViaOwner(CmdLargeBasalSet(detailedBolusInfo.insulin, aapsLogger, preferences, equilManager, lumipodOperationalState, rateUPerMin))
        result.bolusDelivered = if (result.success) detailedBolusInfo.insulin else 0.0
        if (!result.success) {
            // 2026-09-09 field finding: the pump enforces its own ~9-10s "no traffic on this link"
            // disconnect timer, independent of our software timeOut, and it can fire on ANY
            // connection cycle -- including one whose last write was this bolus. When that happens,
            // EquilBLE.onConnectionStateChanged(false) fails this command via a plain BLE
            // disconnect, not a protocol-level rejection: the payload may have fully reached the
            // pump before the link died, so `success=false` here does NOT mean "0 U delivered", it
            // means "we don't know". Reporting a bare failure with no comment (the previous
            // behaviour) left the operator with no reason not to just retry -- which is exactly how
            // a real double dose happens if the first attempt actually went through. Every other
            // early-return above this point (insulin==0, wrong run mode, insufficient reservoir) is
            // a *clean* rejection where the pump was never asked to do anything, and keeps its own
            // specific comment instead.
            result.comment(rh.gs(R.string.lumipod_bolus_unknown_lost_link))
        }
        if (result.success) {
            activeBolus = ActiveBolus(
                requested = detailedBolusInfo.insulin,
                // Same computation CmdLargeBasalSet used to build the wire payload (PLAN M.3), so a
                // cancelled bolus (K.3.5) is never accounted against a different duration than the
                // one actually sent to the pump.
                durationSeconds = CmdLargeBasalSet.computeDurationSeconds(detailedBolusInfo.insulin, rateUPerMin),
                startedAt = System.currentTimeMillis(),
                bolusType = detailedBolusInfo.bolusType,
                pumpId = detailedBolusInfo.timestamp
            )
            pumpSync.syncBolusWithPumpId(
                System.currentTimeMillis(), PumpInsulin(result.bolusDelivered), detailedBolusInfo.bolusType,
                detailedBolusInfo.timestamp, PumpType.EQUIL, serialNumber()
            )
        }
        return result
    }

    private data class ActiveBolus(
        val requested: Double,
        val durationSeconds: Int,
        val startedAt: Long,
        val bolusType: app.aaps.core.data.model.BS.Type,
        val pumpId: Long
    )

    private fun notImplemented(method: String): PumpEnactResult {
        aapsLogger.error(LTag.PUMPCOMM, "Lumipod $method: not implemented in phase 5")
        return pumpEnactResultProvider().success(false).enacted(false)
            .comment(rh.gs(R.string.lumipod_tdd_not_implemented))
    }

    private fun playAlarm() {
        // See LumipodStatusCodec's kdoc: equilState.battery is not a flat 8-bit percentage on this
        // pump -- its top bit is the reservoir's 9th bit. Confirmed by disassembly of the official
        // app's native parser plus two independent live data points (2026-09-03 field report,
        // 2026-08-30 memory), not a guess.
        val battery = LumipodStatusCodec.decodeBattery(equilManager.equilState?.battery ?: 100)
        // PLAN O.3.2: filtered reading, not raw -- a noisy 0/154 flicker on the raw advertisement
        // must not fire (or dismiss) a low-insulin alarm. "No reading yet" falls back to 100 (like
        // battery above), not 0: an unknown reservoir must not itself read as "empty" and trigger
        // the URGENT branch below -- that would be the exact defect this filter exists to close.
        val insulin = reservoirFilter.currentValue ?: 100
        val alarmBattery = preferences.get(EquilBooleanPreferenceKey.EquilAlarmBattery)
        val alarmInsulin = preferences.get(EquilBooleanPreferenceKey.EquilAlarmInsulin)
        if (battery <= 10 && alarmBattery) {
            val alarmBattery10 = preferences.get(EquilBooleanKey.AlarmBattery10)
            if (!alarmBattery10) {
                notificationManager.post(
                    NotificationId.EQUIL_LOW_BATTERY,
                    rh.gs(app.aaps.pump.equil.R.string.equil_low_battery_level, battery),
                    sound = AlarmSound.ALARM
                )
                preferences.put(EquilBooleanKey.AlarmBattery10, true)
            } else if (battery < 5) {
                notificationManager.post(
                    NotificationId.EQUIL_LOW_BATTERY,
                    rh.gs(app.aaps.pump.equil.R.string.equil_low_battery_level, battery),
                    NotificationLevel.IMPORTANT,
                    sound = AlarmSound.ALARM
                )
            }
        }
        // PLAN P.2: the reservoir alarm is derived locally from the filtered reading and the user's
        // own threshold, replacing three hardcoded bands (6..10 / 3..5 / <=2) that never consulted
        // LumipodIntKey.LowInsulinThreshold -- a 30 U reservoir against a 35 U threshold fell in no
        // band at all. It is derived rather than taken from the pump because `(4,1,1)` is absent from
        // equil's error table, so decodeData raises nothing for it (P.2 item 1); AAPS already holds
        // both numbers it needs.
        val threshold = preferences.get(LumipodIntKey.LowInsulinThreshold)
        val level = LumipodReservoirAlarm.level(insulin, threshold)

        // PLAN P.2 verification: nothing else in AAPS records why this decision came out the way it
        // did -- preference changes are not logged, and the notification only shows up in the store
        // if it actually fired -- so the first field test of P.2 could only be argued from absence.
        // Every input to the branch below is logged here on purpose.
        aapsLogger.debug(
            LTag.PUMP,
            "Lumipod playAlarm: insulin=$insulin (filtered=${reservoirFilter.currentValue}) threshold=$threshold level=$level " +
                "runMode=${equilManager.equilState?.runMode} alarmInsulin=$alarmInsulin " +
                "latchLow=${preferences.get(EquilBooleanKey.AlarmInsulin10)} latchCritical=${preferences.get(EquilBooleanKey.AlarmInsulin5)}"
        )

        // PLAN P.2 item 3: the latches used to be set and never cleared -- nothing in this driver
        // called EquilPumpPlugin.resetData() -- so each band fired ONCE for the lifetime of the
        // install and was silent forever after. Clearing them on the way back up (after a fill) is
        // what makes the warning repeatable. Done outside the alarmInsulin gate on purpose: turning
        // the preference off must not leave a latch stuck for when it is turned back on.
        if (level == LumipodReservoirAlarm.Level.NONE) {
            val wasWarning = preferences.get(EquilBooleanKey.AlarmInsulin10) || preferences.get(EquilBooleanKey.AlarmInsulin5)
            if (preferences.get(EquilBooleanKey.AlarmInsulin10)) preferences.put(EquilBooleanKey.AlarmInsulin10, false)
            if (preferences.get(EquilBooleanKey.AlarmInsulin5)) preferences.put(EquilBooleanKey.AlarmInsulin5, false)
            // Clearing the latch is not enough: NotificationStore.add() dedupes by id and returns
            // false without replaying the sound while an entry with the same id is still in the
            // store. A stale "reservoir low" left standing therefore makes the NEXT warning silent
            // and visually identical to the one already on screen -- which reads exactly like the
            // latch never resetting. Dismiss it on the way back up.
            if (wasWarning) notificationManager.dismiss(NotificationId.EQUIL_ALARM_INSULIN)
        }

        if (equilManager.equilState?.runMode === RunMode.RUN && alarmInsulin) {
            when (level) {
                LumipodReservoirAlarm.Level.NONE     -> Unit
                // Latched: one warning per descent past the threshold, not one per status poll.
                LumipodReservoirAlarm.Level.LOW      ->
                    if (!preferences.get(EquilBooleanKey.AlarmInsulin10)) {
                        notificationManager.dismiss(NotificationId.EQUIL_ALARM_INSULIN)
                        notificationManager.post(
                            NotificationId.EQUIL_ALARM_INSULIN,
                            rh.gs(app.aaps.pump.equil.R.string.equil_low_insulin_level, rh.gs(app.aaps.core.interfaces.InterfacesStrings.format_insulin_units, insulin.toDouble())),
                            sound = AlarmSound.ALARM
                        )
                        preferences.put(EquilBooleanKey.AlarmInsulin10, true)
                    }
                // Deliberately NOT latched -- a nearly empty reservoir should keep saying so, which is
                // how the previous `<= 2 U` branch behaved too.
                LumipodReservoirAlarm.Level.CRITICAL -> {
                    notificationManager.dismiss(NotificationId.EQUIL_ALARM_INSULIN)
                    notificationManager.post(
                        NotificationId.EQUIL_ALARM_INSULIN,
                        rh.gs(app.aaps.pump.equil.R.string.equil_low_insulin_level, rh.gs(app.aaps.core.interfaces.InterfacesStrings.format_insulin_units, insulin.toDouble())),
                        NotificationLevel.URGENT,
                        sound = AlarmSound.ALARM
                    )
                }
            }
        }
    }

    private suspend fun resendPumpSettings() {
        val profile = pumpSync.expectedPumpState().profile ?: return
        val maxBasal = max(preferences.get(DoubleKey.ApsMaxBasal), profile.getMaxDailyBasal())
        val maxBolus = constraintsChecker.getMaxBolusAllowed().value()
        // PLAN P.4: read-modify-write, same reasoning as updateBasalAndBolusLimits() above -- this
        // path used to blind-write the whole settings blob on every max-bolus/max-basal change,
        // clobbering the low-insulin threshold and AUTO_OFF_TIME. If the read fails, refuse to
        // write rather than fall back to a synthesised blob.
        val getCommand = CmdSettingGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
        val getResult = commandQueue.customCommand(getCommand)
        val settings = getCommand.settings
        if (!getResult.success || settings == null) {
            aapsLogger.error(LTag.PUMPCOMM, "Lumipod resendPumpSettings: settings read failed, refusing blind write")
            return
        }
        val updated = CmdSettingSet.withBasalAndBolusLimits(settings, maxBolus, maxBasal)
        commandQueue.customCommand(CmdSettingSet(updated, aapsLogger, preferences, equilManager, lumipodOperationalState))
    }

    /**
     * The plugin declares a preference screen so the Lumipod settings page isn't empty while the
     * driver already *reads* several preferences the user has no other way to change. Lumipod
     * reuses equil's alarm-toggle key enums (equil already registers them), plus its own
     * [LumipodIntKey]/[LumipodIntentKey].
     */
    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "lumipod_settings",
        titleResId = R.string.lumipod_name,
        items = listOf(
            EquilBooleanPreferenceKey.EquilAlarmBattery,
            EquilBooleanPreferenceKey.EquilAlarmInsulin,
            LumipodIntKey.BolusSpeed,
            LumipodIntKey.LowInsulinThreshold,
            // 2026-09-11: mirrors the official app's own switch (PumpSettingFragment's
            // settingAutoClose.aSwitch) -- defaults OFF so opening this screen, or upgrading, never
            // turns on a pump-side safety suspend nobody asked for. LumipodIntKey.AutoOffTimeHours'
            // dependency on this key hides the hours row when it is off, matching the official
            // app's own settingAutoClose2 visibility toggle. See LumipodBooleanKey.AutoOffEnabled's
            // kdoc for why 0-vs-nonzero on the wire *is* this switch, not a separate flag.
            LumipodBooleanKey.AutoOffEnabled,
            LumipodIntKey.AutoOffTimeHours,
            // PLAN P.7: an action button, not a stored setting, and must NEVER fire on its own (see
            // clearPumpAlarm() kdoc). A user tap is the only thing that may trigger it.
            LumipodIntentKey.ClearPumpAlarm.withClick { pluginScope.launch { clearPumpAlarm() } },
            LumipodIntentKey.ToneProbe.withClick { startToneProbe() }
        ),
        icon = pluginDescription.icon
    )

    companion object {

        private const val ACK_OK = 0x01

        private val BASAL_STEP_DURATION: Duration = Duration.standardMinutes(30)
        fun toDuration(dateTime: DateTime): Duration = Duration(dateTime.toLocalTime().millisOfDay.toLong())

        /**
         * Insulin actually delivered when a bolus is cancelled part-way.
         *
         * Verified on hardware 2026-08-11: a 2.0 U bolus carries a 40 s delivery window and, cancelled
         * after 13 s, the official app reported 0.65 U — exactly `2.0 * 13/40`. See doc K.3.5.
         */
        fun calculateDeliveredBolus(requested: Double, durationSeconds: Int, elapsedSeconds: Double): Double =
            if (durationSeconds <= 0) 0.0
            else requested * (elapsedSeconds / durationSeconds).coerceIn(0.0, 1.0)
    }
}
