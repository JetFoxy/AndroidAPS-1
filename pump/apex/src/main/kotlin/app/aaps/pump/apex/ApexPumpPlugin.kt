package app.aaps.pump.apex

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.DoseStepSize
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.pump.defs.TimeChangeType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.constraints.PumpPluginConstraints
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.pump.defs.fillFor
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.rx.events.EventAppExit
import app.aaps.core.interfaces.di.ApplicationScope
import app.aaps.core.interfaces.rx.events.EventProfileChangeRequested
import app.aaps.pump.apex.events.EventApexPumpDataChanged
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.ui.compose.icons.IcPluginApex
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.core.utils.waitMillis
import app.aaps.pump.apex.connectivity.ApexBluetooth
import app.aaps.pump.apex.connectivity.FirmwareVersion
import app.aaps.pump.apex.connectivity.ProtocolVersion
import app.aaps.pump.apex.connectivity.commands.pump.AlarmLength
import app.aaps.pump.apex.misc.BatteryType
import app.aaps.pump.apex.compose.ApexComposeContent
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import app.aaps.pump.apex.utils.keys.ApexDoubleKey
import app.aaps.pump.apex.utils.keys.ApexStringKey
import app.aaps.pump.apex.utils.toApexReadableProfile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import dev.zacsweers.metro.IntKey as MetroIntKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.keys.interfaces.TextRef

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * @author Roman Rikhter (teledurak@gmail.com)
 */
// Pump plugin registration — @IntKey range 1000-1200
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@MetroIntKey(1140)
@SingleIn(AppScope::class)
class ApexPumpPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    override val rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    val context: Context,
    val rxBus: RxBus,
    val fabricPrivacy: FabricPrivacy,
    private val pumpEnactResultProvider: () -> PumpEnactResult,
    val dateUtil: DateUtil,
    val pump: ApexPump,
    val config: Config,
    private val constraintsChecker: ConstraintsChecker,
    private val profileFunction: ProfileFunction,
    @ApplicationScope private val appScope: CoroutineScope,
    notificationManager: NotificationManager
): PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .composeContent { _ -> ApexComposeContent() }
        .icon(IcPluginApex)
        .pluginName(TextRef.AndroidRes(R.string.apex_plugin_name))
        .description(TextRef.AndroidRes(R.string.apex_plugin_description)),
    ownPreferences = ApexBooleanKey.entries + ApexDoubleKey.entries + ApexStringKey.entries,
    aapsLogger, rh, preferences, commandQueue, notificationManager
), Pump, PluginConstraints, PumpPluginConstraints {

    private val eventJobs = mutableListOf<Job>()
    private var lastProfileCheckMs = 0L
    private var service: ApexService? = null
    private val connection: ServiceConnection = object : ServiceConnection {
        override fun onServiceDisconnected(name: ComponentName) {
            aapsLogger.debug(LTag.PUMP, "Service is disconnected")
            service = null
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            aapsLogger.debug(LTag.PUMP, "Service is connected")
            val mLocalBinder = service as ApexService.LocalBinder
            this@ApexPumpPlugin.service = mLocalBinder.serviceInstance.also {
                it.startConnection()
            }
        }
    }


    override suspend fun onStart() {
        super.onStart()
        updatePumpDescription()
        aapsLogger.debug(LTag.PUMP, "Starting APEX plugin")
        context.bindService(Intent(context, ApexService::class.java), connection, Context.BIND_AUTO_CREATE)
        eventJobs += rxBus.toFlow(EventAppExit::class)
            .collectResilient(appScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) {
                context.unbindService(connection)
            }
        eventJobs += rxBus.toFlow(EventApexPumpDataChanged::class)
            .collectResilient(appScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) {
                checkProfileAfterHeartbeat()
            }
    }

    override suspend fun onStop() {
        aapsLogger.debug(LTag.PUMP, "Stopping APEX plugin")
        service?.disconnect()
        context.unbindService(connection)
        eventJobs.forEach { it.cancel() }
        eventJobs.clear()
        super.onStop()
    }

    private fun checkProfileAfterHeartbeat() {
        val now = System.currentTimeMillis()
        if (now - lastProfileCheckMs < 5000) return
        lastProfileCheckMs = now
        appScope.launch(Dispatchers.IO) {
            if (profileFunction.isProfileChangePending()) {
                aapsLogger.debug(LTag.PUMP, "Profile mismatch detected after heartbeat, triggering resync")
                rxBus.send(EventProfileChangeRequested())
            }
        }
    }

    override fun applyBasalConstraints(absoluteRate: Constraint<Double>, profile: Profile): Constraint<Double> {
        if (pump.maxBasal > 0) {
            absoluteRate.setIfSmaller(
                pump.maxBasal,
                rh.gs(app.aaps.core.ui.R.string.limitingbasalratio, pump.maxBasal, rh.gs(app.aaps.core.ui.R.string.pumplimit)),
                this
            )
        }
        return absoluteRate
    }

    override fun applyBolusConstraints(insulin: PumpInsulin): PumpInsulin =
        if (pump.maxBolus > 0) PumpInsulin(insulin.cU.coerceAtMost(pump.maxBolus)) else insulin

    override fun applyExtendedBolusConstraints(insulin: PumpInsulin): PumpInsulin = applyBolusConstraints(insulin)

    override val isFakingTempsByExtendedBoluses = false
    override fun canHandleDST() = false

    override fun manufacturer() = ManufacturerType.Apex
    override fun model() = PumpType.APEX_TRUCARE_III
    override fun serialNumber() = preferences.get(ApexStringKey.LastConnectedSerialNumber)

    private val reservoirFlowConverted: StateFlow<PumpInsulin> by lazy {
        pump.reservoirLevelFlow.map { PumpInsulin(it) }.stateIn(appScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, PumpInsulin(0.0))
    }
    private val lastBolusAmountFlowConverted: StateFlow<PumpInsulin?> by lazy {
        pump.lastBolusAmountFlow.map { it?.let { amount -> PumpInsulin(amount) } }.stateIn(appScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    }

    override val baseBasalRate: PumpRate
        get() = PumpRate(pump.basalRateFlow.value)
    override val reservoirLevel: StateFlow<PumpInsulin>
        get() = reservoirFlowConverted
    override val batteryLevel: StateFlow<Int?>
        get() = pump.batteryLevelFlow
    override val pumpDescription = PumpDescription().fillFor(model())

    override fun isBusy() = false //service?.isBusy ?: false
    override fun isSuspended() = pump.isSuspended
    override fun isInitialized() = pump.isInitialized && service != null
    override fun isConnecting() = when (service?.connectionStatus) {
        ApexBluetooth.Status.CONNECTING -> true
        ApexBluetooth.Status.CONNECTED -> service?.isReadyForExecutingCommands == false
        else -> false
    }
    override fun isHandshakeInProgress() = false
    override fun isConnected() = service?.connectionStatus == ApexBluetooth.Status.CONNECTED && service?.isReadyForExecutingCommands == true
    override fun isBatteryChangeLoggingEnabled() = preferences.get(ApexBooleanKey.LogBatteryChange)
    override val lastDataTime: StateFlow<Long> get() = pump.lastDataTimeFlow
    override val lastBolusTime: StateFlow<Long?> get() = pump.lastBolusTimeFlow
    override val lastBolusAmount: StateFlow<PumpInsulin?> get() = lastBolusAmountFlowConverted

    // We should be always connected to the pump.
    override fun connect(reason: String) {
        aapsLogger.debug(LTag.PUMP, "Triggered connect: $reason")
        if (service?.apexBluetooth?.status == ApexBluetooth.Status.DISCONNECTED) {
            service?.startConnection()
        }
    }
    override fun disconnect(reason: String) {
        aapsLogger.debug(LTag.PUMP, "Triggered disconnect: $reason")
    }
    override fun stopConnecting() {
        aapsLogger.debug(LTag.PUMP, "Triggered stopConnecting")
        service?.stopConnectionLoop()
    }

    override fun extendedStatus(): JsonObject = buildJsonObject {
        val now = System.currentTimeMillis()
        if (!isInitialized() || !isConnected()) return@buildJsonObject

        val date = pump.dateTime
        if (date.millis + 60 * 60 * 1000L < now) return@buildJsonObject
        val status = pump.status ?: return@buildJsonObject

        val lastBolus = pump.lastBolus
        if (lastBolus != null) {
            put("lastBolus", dateUtil.dateAndTimeString(lastBolus.dateTime.millis))
            put("lastBolusAmount", lastBolus.standardPerformed * 0.025)
        }
        if (status.tbr != null) {
            put("TempBasalAbsoluteRate", status.tbr.rate ?: (baseBasalRate.cU * status.tbr.percentage!! / 100.0))
            put("TempBasalStart", dateUtil.dateAndTimeString(now - status.tbr.elapsedMinutes * 1000))
            put("TempBasalRemaining", status.tbr.elapsedMinutes - status.tbr.durationMinutes)
        }
        put("BaseBasalRate", baseBasalRate.cU)
    }

    override fun pumpSpecificShortStatus(veryShort: Boolean): String {
        if (!isInitialized() || !isConnected()) return rh.gs(app.aaps.pump.common.R.string.pump_status_not_initialized)
        val status = pump.status!!

        val ret = "${rh.gs(R.string.status_conn_status)}: ${service!!.connectionStatus.toLocalString(rh)}\n" +
            "${rh.gs(R.string.status_pump_status)}: ${status.getPumpStatus(rh)}\n" +
            "${rh.gs(R.string.status_last_bolus)}: ${pump.lastBolus?.toShortLocalString(rh) ?: "-"}\n" +
            "${rh.gs(R.string.status_tbr)}: ${status.getTBR(rh)}\n" +
            "${rh.gs(R.string.status_basal)}: ${status.getBasal(rh)}\n" +
            "${rh.gs(R.string.status_reservoir)}: ${status.getReservoirLevel(rh)}\n" +
            "${rh.gs(R.string.status_battery)}: ${status.getBatteryLevel(rh)}"

        aapsLogger.debug(LTag.PUMP, "Short status: $ret")
        return ret
    }

    fun updatePumpDescription() {
        val maxBasal = pump.maxBasal.takeIf { it > 0.0 }
            ?: preferences.get(ApexDoubleKey.MaxBasal).takeIf { it > 0.0 }
            ?: ApexDoubleKey.MaxBasal.max
        aapsLogger.debug(LTag.PUMP, "Updating pump description, maxBasal=$maxBasal")
        pumpDescription.maxTempAbsolute = maxBasal
        pumpDescription.basalMaximumRate = maxBasal
    }

    override suspend fun loadTDDs(): PumpEnactResult {
        val ret = pumpEnactResultProvider()
        if (!isInitialized() || !isConnected()) {
            return ret.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_not_ready)
            }
        }

        val status = service!!.getTDDs("ApexPumpPlugin-loadTDDs")
        return ret.apply {
            success = status
            enacted = status
        }
    }

    override suspend fun getPumpStatus(reason: String) {
        if (!isInitialized() || !isConnected()) return
        aapsLogger.debug(LTag.PUMP, "Requested pump status cause of $reason")
        if (!service!!.getStatus("ApexPumpPlugin-getPumpStatus")) return
    }

    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult {
        val ret = pumpEnactResultProvider()
        if (!isInitialized() || !isConnected()) {
            return ret.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_not_ready)
            }
        }

        pump.lastWrittenProfile = null // Clear cache before attempting write

        val profileDoses = profile.toApexReadableProfile()
        var result = service!!.updateCurrentBasalPattern(profileDoses, "ApexPumpPlugin-setNewBasalProfile")
        if (!result) {
            return ret.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_failed_to_update_basal_profile)
            }
        }

        result = service!!.updateBasalPatternIndex(ApexService.USED_BASAL_PATTERN_INDEX, "ApexPumpPlugin-setNewBasalProfile")
        if (!result) {
            return ret.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_failed_to_switch_basal_profile_index)
            }
        }

        pump.lastWrittenProfile = profileDoses // Cache successful write to avoid re-reading stale pump data
        return ret.apply {
            success = true
            enacted = true
        }
    }

    override fun isThisProfileSet(profile: PumpProfile): Boolean {
        if (!isInitialized() || !isConnected()) return true

        // Check cached last-written profile to avoid reading stale data from pump immediately after write
        val lastWritten = pump.lastWrittenProfile
        if (lastWritten != null) {
            val profileDoses = profile.toApexReadableProfile()
            val matches = profileDoses.indices.all { i ->
                abs(profileDoses[i] - lastWritten[i]) <= DoseStepSize.Apex.getStepSizeForAmount(profileDoses[i]) / 2
            }
            if (matches) {
                aapsLogger.debug(LTag.PUMP, "isThisProfileSet: profile matches cached write, skipping BLE read")
                return true
            }
            // Profile changed since last write — clear cache and do a fresh read
            pump.lastWrittenProfile = null
        }

        val pumpBasalProfiles = service!!.getBasalProfiles("ApexPumpPlugin-isThisProfileSet") ?: return true
        val pumpBasalProfile = pumpBasalProfiles[ApexService.USED_BASAL_PATTERN_INDEX]
        for (i in 0..<48) {
            val profileBasal = profile.getBasalTimeFromMidnight(i * 30 * 60)
            val pumpBasal = pumpBasalProfile!![i]
            val precision = DoseStepSize.Apex.getStepSizeForAmount(profileBasal) / 2
            if (abs(pumpBasal - profileBasal) > precision) {
                aapsLogger.info(LTag.PUMP, "Profiles are not same: req $profileBasal != pump $pumpBasal, block $i, time ${i * 30 * 60}")
                return false
            }
        }
        return true
    }

    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
        // Insulin value must be greater than 0
        require(detailedBolusInfo.carbs == 0.0) { detailedBolusInfo.toString() }
        require(detailedBolusInfo.insulin > 0) { detailedBolusInfo.toString() }
        val pumpEnactResult = pumpEnactResultProvider()
        detailedBolusInfo.insulin = constraintsChecker
            .applyBolusConstraints(ConstraintObject(detailedBolusInfo.insulin, aapsLogger))
            .value()

        if (!isInitialized() || !isConnected()) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_not_ready)
            }
        }

        if (isSuspended()) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_pump_suspended)
            }
        }

        val result = service!!.bolus(detailedBolusInfo, "ApexPumpPlugin-deliverTreatment")
        if (!result) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_bolus_start_failed)
            }
        }

        // Wait for the same deadline ApexService.bolus() already computed and stamped onto
        // inProgressBolus (its own watchdog force-fails the bolus against this same deadlineMs).
        // Do not recompute an independent timeout here: a second, separately-maintained formula
        // previously used /0.05 instead of /0.025 for insulin >1U, halving the wait budget and
        // making deliverTreatment() return "success" while the pump was still only ~40% through
        // delivery (bolus-notification-hang bug, beta-3.4.2.3-apex, see log 1784109378384).
        pump.inProgressBolus?.let {
            synchronized(it) {
                it.waitMillis(it.deadlineMs - System.currentTimeMillis())
            }
        }

        val bolus = pump.inProgressBolus
        val successful = bolus != null && !bolus.failed
        return pumpEnactResult.apply {
            success = successful
            if (successful) {
                enacted = bolus.currentDose > 0.024
                bolusDelivered = bolus.currentDose
            }
        }
    }

    override fun stopBolusDelivering() {
        if (!isInitialized() || !isConnected()) return
        service!!.cancelBolus("ApexPumpPlugin-stopBolusDelivering")
    }

    override suspend fun setTempBasalAbsolute(absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
        val pumpEnactResult = pumpEnactResultProvider()
        val rate = absoluteRate
        val duration = durationInMinutes - durationInMinutes % 15

        if (!isInitialized() || !isConnected()) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_not_ready)
            }
        }

        if (isSuspended()) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_pump_suspended)
            }
        }

        val status = pump.status!!
        if (enforceNew && status.tbr != null) {
            val result = service!!.cancelTemporaryBasal("ApexPumpPlugin-setTempBasal")
            if (!result) {
                return pumpEnactResult.apply {
                    success = false
                    enacted = false
                    comment = rh.gs(R.string.error_tbr_cancel_failed)
                }
            }
        }

        val result = service!!.temporaryBasal(rate, duration, tbrType, "ApexPumpPlugin-setTempBasal")
        if (!result) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_tbr_set_failed)
            }
        }

        return pumpEnactResult.apply {
            success = true
            enacted = true
        }
    }

    override suspend fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
        return pumpEnactResultProvider().apply {
            success = false
            enacted = false
            comment = rh.gs(R.string.error_only_absolute_supported)
        }
    }

    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
        val pumpEnactResult = pumpEnactResultProvider()
        if (!isInitialized() || !isConnected()) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_not_ready)
            }
        }

        if (isSuspended()) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_pump_suspended)
            }
        }

        val status = service!!.cancelTemporaryBasal("ApexPumpPlugin-cancelTempBasal")
        if (!status) {
            return pumpEnactResult.apply {
                success = false
                enacted = false
                comment = rh.gs(R.string.error_tbr_cancel_failed)
            }
        }

        return pumpEnactResult.apply {
            success = true
            enacted = true
        }
    }

    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
        // Not yet supported
        return pumpEnactResultProvider().apply {
            success = false
            enacted = false
            comment = rh.gs(R.string.error_not_ready)
        }
    }

    override suspend fun cancelExtendedBolus(): PumpEnactResult {
        // Not yet supported
        return pumpEnactResultProvider().apply {
            success = false
            enacted = false
            comment = rh.gs(R.string.error_not_ready)
        }
    }

    override suspend fun timezoneOrDSTChanged(timeChangeType: TimeChangeType) {
        if (!isInitialized() || !isConnected()) return
        service!!.syncDateTime("ApexService-timezoneOrDSTChanged")
    }

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "apex_settings",
        titleResId = R.string.apex_plugin_name,
        items = listOf(
            ApexStringKey.SerialNumber,
            ApexBooleanKey.UseBluetoothPassword,
            ApexStringKey.BluetoothPassword,
            ApexStringKey.FirmwareVer,
            ApexStringKey.AlarmSignalType,
            ApexStringKey.AlarmSoundLength,
            ApexStringKey.BolusSpeed,
            ApexDoubleKey.MaxBasal,
            ApexDoubleKey.MaxBolus,
            ApexBooleanKey.LogInsulinChange,
            ApexBooleanKey.LogCannulaChange,
            ApexBooleanKey.LogBatteryChange,
            ApexBooleanKey.CalculateBatteryPercentage,
            ApexBooleanKey.HideSerial,
            ApexBooleanKey.FetchFillHistory
        ),
        icon = pluginDescription.icon
    )

}
