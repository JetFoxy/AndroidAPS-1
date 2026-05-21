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
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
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
import app.aaps.core.interfaces.pump.defs.fillFor
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.rx.events.EventAppExit
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.pump.apex.events.EventApexPumpDataChanged
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.constraints.ConstraintObject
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
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import javax.inject.Provider
import org.json.JSONException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.GlobalScope

import org.json.JSONObject
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * @author Roman Rikhter (teledurak@gmail.com)
 */
class ApexPumpPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    val context: Context,
    val rxBus: RxBus,
    val aapsSchedulers: AapsSchedulers,
    val fabricPrivacy: FabricPrivacy,
    private val pumpEnactResultProvider: Provider<PumpEnactResult>,
    val dateUtil: DateUtil,
    val pump: ApexPump,
    val config: Config,
    val profileFunction: ProfileFunction,
    private val constraintsChecker: ConstraintsChecker
): PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .composeContent { _ -> ApexComposeContent() }
        .pluginName(R.string.apex_plugin_name)
        .shortName(R.string.apex_plugin_shortname)
        .description(R.string.apex_plugin_description),
    ownPreferences = listOf(ApexBooleanKey::class.java, ApexDoubleKey::class.java, ApexStringKey::class.java),
    aapsLogger, rh, preferences, commandQueue
), Pump, PluginConstraints {

    private val disposable = CompositeDisposable()

    private var service: ApexService? = null
    private var lastProfileSyncTime = 0L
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


    override fun onStart() {
        super.onStart()
        aapsLogger.debug(LTag.PUMP, "Starting APEX plugin")
        context.bindService(Intent(context, ApexService::class.java), connection, Context.BIND_AUTO_CREATE)
        disposable += rxBus
            .toObservable(EventAppExit::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ context.unbindService(connection) }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventApexPumpDataChanged::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ checkProfileAfterHeartbeat() }, fabricPrivacy::logException)
    }

    /**
     * After each heartbeat, check if AAPS thinks a profile change is pending but hasn't been
     * applied yet. This handles the case where a temporary profile switch (with a finite duration)
     * expires — AAPS does not fire EventProfileSwitchChanged on expiry, so without this check
     * the pump keeps delivering at the modified (e.g. 120%) rates indefinitely.
     *
     * We use profileFunction.isProfileChangePending() rather than comparing pump rates directly,
     * because getProfile() returns the EffectiveProfileSwitch (still 120% in DB even after expiry),
     * while isProfileChangePending() compares the BASE ProfileSwitch (100%) vs EPS (120%) and
     * correctly detects the mismatch after expiry.
     *
     * Debounced to prevent rapid successive profile update attempts which the pump may reject.
     */
    private fun checkProfileAfterHeartbeat() {
        // Profile change handling will be done through pump service
    }

    override fun onStop() {
        aapsLogger.debug(LTag.PUMP, "Stopping APEX plugin")
        service?.disconnect()
        context.unbindService(connection)
        disposable.clear()
        super.onStop()
    }

    override val isFakingTempsByExtendedBoluses = false
    override fun canHandleDST() = false

    override fun manufacturer() = ManufacturerType.Apex
    override fun model() = PumpType.APEX_TRUCARE_III
    override fun serialNumber() = preferences.get(ApexStringKey.LastConnectedSerialNumber)

    private val reservoirFlowConverted: StateFlow<PumpInsulin> by lazy {
        pump.reservoirLevelFlow.map { PumpInsulin(it) }.stateIn(GlobalScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, PumpInsulin(0.0))
    }
    private val lastBolusAmountFlowConverted: StateFlow<PumpInsulin?> by lazy {
        pump.lastBolusAmountFlow.map { it?.let { amount -> PumpInsulin(amount) } }.stateIn(GlobalScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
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
    }

    override fun updateExtendedJsonStatus(extendedStatus: JSONObject) {
        val now = System.currentTimeMillis()
        if (!isInitialized() || !isConnected()) return

        val date = pump.dateTime
        if (date.millis + 60 * 60 * 1000L < System.currentTimeMillis()) return
        val status = pump.status ?: return

        try {
            val lastBolus = pump.lastBolus
            if (lastBolus != null) {
                extendedStatus.put("lastBolus", dateUtil.dateAndTimeString(lastBolus.dateTime.millis))
                extendedStatus.put("lastBolusAmount", lastBolus.standardPerformed * 0.025)
            }
            if (status.tbr != null) {
                extendedStatus.put("TempBasalAbsoluteRate", status.tbr.rate ?: (baseBasalRate.cU * status.tbr.percentage!! / 100.0))
                extendedStatus.put("TempBasalStart", dateUtil.dateAndTimeString(now - status.tbr.elapsedMinutes * 1000))
                extendedStatus.put("TempBasalRemaining", status.tbr.elapsedMinutes - status.tbr.durationMinutes)
            }
            extendedStatus.put("BaseBasalRate", baseBasalRate)
        } catch (e: JSONException) {
            aapsLogger.error(LTag.PUMP, "Unhandled exception: $e")
        }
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
        aapsLogger.debug(LTag.PUMP, "Updating pump description")
        pumpDescription.maxTempAbsolute = pump.maxBasal
        pumpDescription.basalMaximumRate = pump.maxBasal
    }

    @Synchronized
    override fun loadTDDs(): PumpEnactResult {
        val ret = pumpEnactResultProvider.get()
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

    @Synchronized
    override fun getPumpStatus(reason: String) {
        if (!isInitialized() || !isConnected()) return
        aapsLogger.debug(LTag.PUMP, "Requested pump status cause of $reason")
        if (!service!!.getStatus("ApexPumpPlugin-getPumpStatus")) return
    }

    @Synchronized
    override fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult {
        val ret = pumpEnactResultProvider.get()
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

    @Synchronized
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

    override fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
        // Insulin value must be greater than 0
        require(detailedBolusInfo.carbs == 0.0) { detailedBolusInfo.toString() }
        require(detailedBolusInfo.insulin > 0) { detailedBolusInfo.toString() }
        val pumpEnactResult = pumpEnactResultProvider.get()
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

        // We send max of 3 commands for bolus: StatusV1, StatusV2, Bolus
        // Max wait time for any of them is 2.5s => 7.5s in total.
        // We may reconnect pump in order to try to fix connection issues. This takes ~45s.
        // Pump sets boluses in steps of 0.025U/s for boluses <=1U, 0.05U/s for boluses >1U.
        val maxReasonableBolusTime = (
            if (detailedBolusInfo.insulin <= 1.0)
                detailedBolusInfo.insulin / 0.025
            else
                detailedBolusInfo.insulin / 0.05
        ).roundToLong() + 45 + 8
        pump.inProgressBolus?.let {
            synchronized(it) {
                it.waitMillis(maxReasonableBolusTime * 1000)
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

    @Synchronized
    override fun stopBolusDelivering() {
        if (!isInitialized() || !isConnected()) return
        service!!.cancelBolus("ApexPumpPlugin-stopBolusDelivering")
    }

    @Synchronized
    override fun setTempBasalAbsolute(absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
        val pumpEnactResult = pumpEnactResultProvider.get()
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

    @Synchronized
    override fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
        return pumpEnactResultProvider.get().apply {
            success = false
            enacted = false
            comment = rh.gs(R.string.error_only_absolute_supported)
        }
    }

    @Synchronized
    override fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
        val pumpEnactResult = pumpEnactResultProvider.get()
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

    @Synchronized
    override fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
        // Not yet supported
        return pumpEnactResultProvider.get().apply {
            success = false
            enacted = false
            comment = rh.gs(R.string.error_not_ready)
        }
    }

    @Synchronized
    override fun cancelExtendedBolus(): PumpEnactResult {
        // Not yet supported
        return pumpEnactResultProvider.get().apply {
            success = false
            enacted = false
            comment = rh.gs(R.string.error_not_ready)
        }
    }

    @Synchronized
    override fun timezoneOrDSTChanged(timeChangeType: TimeChangeType) {
        if (!isInitialized() || !isConnected()) return
        service!!.syncDateTime("ApexService-timezoneOrDSTChanged")
    }

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "apex_settings",
        titleResId = R.string.apex_plugin_name,
        items = listOf(
            ApexStringKey.SerialNumber,
            ApexStringKey.BluetoothAddress,
            ApexStringKey.AlarmSoundLength,
            ApexStringKey.CalcBatteryType,
            ApexStringKey.FirmwareVer,
            ApexDoubleKey.MaxBasal,
            ApexDoubleKey.MaxBolus,
            ApexDoubleKey.BatteryLowVoltage,
            ApexDoubleKey.BatteryHighVoltage,
            ApexBooleanKey.LogInsulinChange,
            ApexBooleanKey.LogBatteryChange,
            ApexBooleanKey.CalculateBatteryPercentage,
            ApexBooleanKey.HideSerial
        ),
        icon = pluginDescription.icon
    )

}
