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
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.pump.PumpSync.TemporaryBasalType
import app.aaps.core.interfaces.pump.defs.determineCorrectBasalSize
import app.aaps.core.interfaces.pump.defs.fillFor
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.queue.Command
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventDismissNotification
import app.aaps.core.interfaces.rx.events.EventPreferenceChange
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.pump.equil.EquilConst
import app.aaps.pump.equil.data.RunMode
import app.aaps.pump.equil.database.EquilTempBasalRecord
import app.aaps.pump.equil.driver.definition.BasalSchedule
import app.aaps.pump.equil.driver.definition.BluetoothConnectionState
import app.aaps.pump.equil.events.EventEquilAlarm
import app.aaps.pump.equil.events.EventEquilDataChanged
import app.aaps.pump.equil.keys.EquilBooleanKey
import app.aaps.pump.equil.keys.EquilBooleanPreferenceKey
import app.aaps.pump.equil.keys.EquilIntPreferenceKey
import app.aaps.pump.equil.keys.EquilStringKey
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.command.BaseCmd
import app.aaps.pump.lumipod.keys.LumipodStringKey
import app.aaps.pump.lumipod.manager.command.CmdAlarmSet
import app.aaps.pump.lumipod.manager.command.CmdBasalSet
import app.aaps.pump.lumipod.manager.command.CmdCapacityGet
import app.aaps.pump.lumipod.manager.command.CmdDeviceInfoGet
import app.aaps.pump.lumipod.manager.command.CmdExtendedBolusSet
import app.aaps.pump.lumipod.manager.command.CmdHistoryGet
import app.aaps.pump.lumipod.manager.command.CmdLargeBasalSet
import app.aaps.pump.lumipod.manager.command.CmdLumipodSession
import app.aaps.pump.lumipod.manager.command.CmdRunningModeGet
import app.aaps.pump.lumipod.manager.command.CmdSettingSet
import app.aaps.pump.lumipod.manager.command.CmdTempBasalGet
import app.aaps.pump.lumipod.manager.command.CmdTempBasalSet
import app.aaps.pump.lumipod.manager.command.CmdTimeSet
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.LumipodPairing
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import org.joda.time.DateTime
import org.joda.time.Duration
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.math.max

/**
 * Lumipod pump plugin — registers the driver in Config Builder and routes commands to the
 * shared [EquilManager]/BLE transport reused from `pump:equil`. Pairing differs from Equil,
 * but post-pair delivery/history commands use the same payloads and framing with the Lumipod
 * session key negotiated by [app.aaps.pump.lumipod.manager.command.CmdPairLumipod].
 */
@Singleton
class LumipodPumpPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    private val aapsSchedulers: AapsSchedulers,
    private val rxBus: RxBus,
    private val context: Context,
    private val fabricPrivacy: FabricPrivacy,
    private val equilManager: EquilManager,
    private val pumpEnactResultProvider: Provider<PumpEnactResult>,
    private val constraintsChecker: ConstraintsChecker,
    private val dateUtil: DateUtil,
    private val pumpSync: PumpSync
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .fragmentClass(LumipodFragment::class.java.name)
        .pluginIcon(app.aaps.core.ui.R.drawable.ic_equil_128)
        .pluginName(R.string.lumipod_name)
        .shortName(R.string.lumipod_name_short)
        .preferencesId(PluginDescription.PREFERENCE_SCREEN)
        .description(R.string.lumipod_pump_description),
    ownPreferences = listOf(EquilStringKey::class.java, LumipodStringKey::class.java),
    aapsLogger, rh, preferences, commandQueue
), Pump {

    override val pumpDescription: PumpDescription = PumpDescription().fillFor(PumpType.EQUIL)

    private val disposable = CompositeDisposable()

    override fun onStart() {
        super.onStart()
        equilManager.init()
        disposable += rxBus
            .toObservable(EventEquilDataChanged::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ playAlarm() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventEquilAlarm::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ eventEquilAlarm ->
                commandQueue.performing()?.let {
                    if (it.commandType == Command.CommandType.BOLUS) {
                        equilManager.showNotification(
                            Notification.EQUIL_ALARM,
                            eventEquilAlarm.tips,
                            Notification.URGENT, app.aaps.core.ui.R.raw.alarm
                        )
                        stopBolusDelivering()
                    }
                }
            }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventPreferenceChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ event ->
                if (event.isChanged(EquilIntPreferenceKey.EquilTone.key)) {
                    val mode = preferences.get(EquilIntPreferenceKey.EquilTone)
                    commandQueue.customCommand(
                        CmdAlarmSet(mode, aapsLogger, preferences, equilManager),
                        object : Callback() {
                            override fun run() {
                                if (result.success) ToastUtils.infoToast(context, rh.gs(app.aaps.pump.equil.R.string.equil_pump_updated))
                                else ToastUtils.infoToast(context, rh.gs(app.aaps.pump.equil.R.string.equil_error))
                            }
                        })
                } else if (event.isChanged(DoubleKey.SafetyMaxBolus.key) || event.isChanged(DoubleKey.ApsMaxBasal.key)) {
                    resendPumpSettings()
                }
            }, fabricPrivacy::logException)
    }

    override fun onStop() {
        super.onStop()
        disposable.clear()
    }

    override fun isInitialized(): Boolean = true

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
        equilManager.connect()
        if (isPaired() && !LumipodOperationalState.isActive) {
            val sessionCmd = CmdLumipodSession(computeLumipodIdentity(), aapsLogger, preferences, equilManager)
            equilManager.executeCmd(sessionCmd)
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod session: ${LumipodOperationalState.isActive}")
        }
    }

    override fun disconnect(reason: String) {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod disconnect: $reason")
        equilManager.closeBleAuto()
    }

    override fun stopConnecting() {}

    private fun isPaired(): Boolean = !equilManager.equilState?.address.isNullOrEmpty()

    override fun isSuspended(): Boolean {
        val runMode = equilManager.equilState?.runMode
        return if (isPaired()) runMode == RunMode.SUSPEND || runMode == RunMode.STOP else true
    }

    override fun getPumpStatus(reason: String) {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod getPumpStatus: $reason")
        if (isPaired()) {
            if (!LumipodOperationalState.isActive) {
                val sessionCmd = CmdLumipodSession(computeLumipodIdentity(), aapsLogger, preferences, equilManager)
                val sessionResult = equilManager.executeCmd(sessionCmd)
                aapsLogger.debug(LTag.PUMPCOMM, "Lumipod session establishment: ${sessionResult.success}")
            }
            commandQueue.customCommand(CmdRunningModeGet(aapsLogger, preferences, equilManager), null)
            equilManager.getHistoryIndex()?.let { index ->
                commandQueue.customCommand(CmdHistoryGet(index, aapsLogger, preferences, dateUtil, equilManager), null)
            }
            commandQueue.customCommand(CmdDeviceInfoGet(aapsLogger, preferences, equilManager), null)
            commandQueue.customCommand(CmdCapacityGet(aapsLogger, preferences, equilManager), null)
        }
    }

    override fun setNewBasalProfile(profile: Profile): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setNewBasalProfile")
        val mode = equilManager.equilState?.runMode
        if (mode === RunMode.RUN || mode === RunMode.SUSPEND) {
            val basalSchedule = BasalSchedule.mapProfileToBasalSchedule(profile)
            val maxBasal = max(preferences.get(DoubleKey.ApsMaxBasal), profile.getMaxDailyBasal())
            val settingResult = equilManager.executeCmd(
                CmdSettingSet(constraintsChecker.getMaxBolusAllowed().value(), maxBasal, aapsLogger, preferences, equilManager)
            )
            if (!settingResult.success) return settingResult
            SystemClock.sleep(EquilConst.EQUIL_BLE_NEXT_CMD)
            val result = equilManager.executeCmd(CmdBasalSet(basalSchedule, profile, aapsLogger, preferences, equilManager))
            if (result.success) equilManager.setBasalSchedule(basalSchedule)
            return result
        }
        return pumpEnactResultProvider.get().enacted(false).success(false)
            .comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
    }

    override fun isThisProfileSet(profile: Profile): Boolean =
        if (!isPaired()) true else equilManager.equilState?.basalSchedule == BasalSchedule.mapProfileToBasalSchedule(profile)

    override val lastDataTime: Long get() = equilManager.equilState?.lastDataTime ?: 0L
    override val lastBolusTime: Long? get() = null
    override val lastBolusAmount: Double? get() = null
    override val baseBasalRate: Double get() = if (isSuspended()) 0.0 else equilManager.equilState?.basalSchedule?.rateAt(toDuration(DateTime.now())) ?: 0.0
    override val reservoirLevel: Double get() = equilManager.equilState?.currentInsulin?.toDouble() ?: 0.0
    override val batteryLevel: Int? get() = equilManager.equilState?.battery

    override fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult = deliverBolus(detailedBolusInfo)

    override fun stopBolusDelivering() {
        equilManager.executeCmd(CmdLargeBasalSet(0.0, aapsLogger, preferences, equilManager))
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod stopBolusDelivering")
    }

    override fun setTempBasalAbsolute(
        absoluteRate: Double,
        durationInMinutes: Int,
        profile: Profile,
        enforceNew: Boolean,
        tbrType: TemporaryBasalType
    ): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setTempBasalAbsolute $absoluteRate $durationInMinutes")
        if (durationInMinutes <= 0 || durationInMinutes % BASAL_STEP_DURATION.standardMinutes != 0L) {
            return pumpEnactResultProvider.get().success(false)
                .comment(rh.gs(app.aaps.pump.equil.R.string.equil_error_set_temp_basal_failed_validation, BASAL_STEP_DURATION.standardMinutes))
        }
        if (equilManager.equilState?.runMode !== RunMode.RUN) {
            return pumpEnactResultProvider.get().enacted(false).success(false)
                .comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
        }
        var result = getTempBasalPump()
        if (result.success) {
            if (result.enacted) result = cancelTempBasal(true)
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
        }
        return result
    }

    override fun setTempBasalPercent(
        percent: Int,
        durationInMinutes: Int,
        profile: Profile,
        enforceNew: Boolean,
        tbrType: TemporaryBasalType
    ): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setTempBasalPercent $percent $durationInMinutes")
        return if (percent == 0) {
            setTempBasalAbsolute(0.0, durationInMinutes, profile, enforceNew, tbrType)
        } else {
            var absoluteValue = profile.getBasal() * (percent / 100.0)
            absoluteValue = pumpDescription.pumpType.determineCorrectBasalSize(absoluteValue)
            setTempBasalAbsolute(absoluteValue, durationInMinutes, profile, enforceNew, tbrType)
        }
    }

    override fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
        val result = setTempBasal(0.0, 0, true)
        if (result.success) result.isTempCancel = true
        return result
    }

    override fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setExtendedBolus $insulin $durationInMinutes")
        if (equilManager.equilState?.runMode !== RunMode.RUN) {
            return pumpEnactResultProvider.get().enacted(false).success(false)
                .comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
        }
        return setExtendedBolusLumipod(insulin, durationInMinutes, false)
    }

    override fun cancelExtendedBolus(): PumpEnactResult = setExtendedBolusLumipod(0.0, 0, true)
    override fun loadTDDs(): PumpEnactResult = notImplemented("loadTDDs")
    override fun isBatteryChangeLoggingEnabled(): Boolean = false
    override val isFakingTempsByExtendedBoluses: Boolean = false
    override fun canHandleDST(): Boolean = false

    override fun timezoneOrDSTChanged(timeChangeType: TimeChangeType) {
        aapsLogger.debug(LTag.PUMP, "Lumipod DST/timezone changed")
        commandQueue.customCommand(CmdTimeSet(aapsLogger, preferences, equilManager), null)
    }

    override fun manufacturer(): ManufacturerType = ManufacturerType.Equil
    override fun model(): PumpType = PumpType.EQUIL
    override fun serialNumber(): String = equilManager.equilState?.serialNumber ?: ""

    override fun executeCustomCommand(customCommand: CustomCommand): PumpEnactResult? {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod executeCustomCommand $customCommand")
        return if (customCommand is BaseCmd) equilManager.executeCmd(customCommand) else null
    }

    private fun getTempBasalPump(): PumpEnactResult {
        val command = CmdTempBasalGet(aapsLogger, preferences, equilManager)
        val result = equilManager.executeCmd(command)
        if (result.success) result.enacted(command.time != 0)
        return result
    }

    private fun setTempBasal(insulin: Double, duration: Int, cancel: Boolean): PumpEnactResult {
        val command = CmdTempBasalSet(insulin, duration, aapsLogger, preferences, equilManager)
        command.cancel = cancel
        val result = equilManager.executeCmd(command)
        if (result.success) {
            val currentTime = System.currentTimeMillis()
            if (cancel) {
                equilManager.setTempBasal(null)
                pumpSync.syncStopTemporaryBasalWithPumpId(currentTime, currentTime, PumpType.EQUIL, serialNumber())
            } else {
                equilManager.setTempBasal(EquilTempBasalRecord(duration * 60 * 1000, insulin, currentTime))
                pumpSync.syncTemporaryBasalWithPumpId(
                    currentTime, insulin, duration.toLong() * 60 * 1000, true,
                    TemporaryBasalType.NORMAL, currentTime, PumpType.EQUIL, serialNumber()
                )
            }
            result.enacted(true)
        }
        return result
    }

    private fun setExtendedBolusLumipod(insulin: Double, durationInMinutes: Int, cancel: Boolean): PumpEnactResult {
        val command = CmdExtendedBolusSet(insulin, durationInMinutes, cancel, aapsLogger, preferences, equilManager)
        val result = equilManager.executeCmd(command)
        if (result.success) {
            val currentTime = System.currentTimeMillis()
            if (cancel) {
                pumpSync.syncStopExtendedBolusWithPumpId(currentTime, currentTime, PumpType.EQUIL, serialNumber())
            } else {
                pumpSync.syncExtendedBolusWithPumpId(
                    currentTime, insulin, durationInMinutes.toLong() * 60 * 1000, true,
                    currentTime, PumpType.EQUIL, serialNumber()
                )
            }
            result.enacted(true)
        }
        return result
    }

    private fun deliverBolus(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
        if (detailedBolusInfo.insulin == 0.0) {
            return pumpEnactResultProvider.get().success(false).enacted(false)
                .bolusDelivered(0.0).comment("Invalid input")
        }
        if (equilManager.equilState?.runMode !== RunMode.RUN) {
            return pumpEnactResultProvider.get().enacted(false).success(false)
                .bolusDelivered(0.0).comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
        }
        val lastInsulin = equilManager.equilState?.currentInsulin ?: 0
        if (detailedBolusInfo.insulin > lastInsulin) {
            return pumpEnactResultProvider.get().success(false).enacted(false).bolusDelivered(0.0)
                .comment(app.aaps.pump.equil.R.string.equil_not_enough_insulin)
        }
        val result = equilManager.executeCmd(CmdLargeBasalSet(detailedBolusInfo.insulin, aapsLogger, preferences, equilManager))
        result.bolusDelivered = if (result.success) detailedBolusInfo.insulin else 0.0
        if (result.success) {
            pumpSync.syncBolusWithPumpId(
                System.currentTimeMillis(), result.bolusDelivered, detailedBolusInfo.bolusType,
                detailedBolusInfo.timestamp, PumpType.EQUIL, serialNumber()
            )
        }
        return result
    }

    private fun notImplemented(method: String): PumpEnactResult {
        aapsLogger.error(LTag.PUMPCOMM, "Lumipod $method: not implemented in phase 5")
        return pumpEnactResultProvider.get().success(false).enacted(false)
            .comment(rh.gs(R.string.lumipod_delivery_not_implemented))
    }

    // ponytail: use captured identity from official app for hardware testing;
    // production should generate a random hostId, save identity during pairing.
    private fun computeLumipodIdentity(): ByteArray {
        val saved = preferences.get(LumipodStringKey.Identity)
        if (saved.isNotEmpty()) return saved.toByteArray(Charsets.US_ASCII)
        val officialIdentity = "2a2b54d18fe257a8345b61455e5f8373"
        return officialIdentity.toByteArray(Charsets.US_ASCII)
    }

    private fun playAlarm() {
        val battery = equilManager.equilState?.battery ?: 100
        val insulin = equilManager.equilState?.currentInsulin ?: 0
        val alarmBattery = preferences.get(EquilBooleanPreferenceKey.EquilAlarmBattery)
        val alarmInsulin = preferences.get(EquilBooleanPreferenceKey.EquilAlarmInsulin)
        if (battery <= 10 && alarmBattery) {
            val alarmBattery10 = preferences.get(EquilBooleanKey.AlarmBattery10)
            if (!alarmBattery10) {
                equilManager.showNotification(
                    Notification.FAILED_UPDATE_PROFILE,
                    rh.gs(app.aaps.pump.equil.R.string.equil_low_battery) + battery + "%",
                    Notification.NORMAL, app.aaps.core.ui.R.raw.alarm
                )
                preferences.put(EquilBooleanKey.AlarmBattery10, true)
            } else if (battery < 5) {
                equilManager.showNotification(
                    Notification.FAILED_UPDATE_PROFILE,
                    rh.gs(app.aaps.pump.equil.R.string.equil_low_battery) + battery + "%",
                    Notification.URGENT, app.aaps.core.ui.R.raw.alarm
                )
            }
        }
        if (equilManager.equilState?.runMode === RunMode.RUN && alarmInsulin) {
            when (insulin) {
                in 6..10 -> {
                    if (!preferences.get(EquilBooleanKey.AlarmInsulin10)) {
                        rxBus.send(EventDismissNotification(Notification.EQUIL_ALARM_INSULIN))
                        equilManager.showNotification(
                            Notification.EQUIL_ALARM_INSULIN,
                            rh.gs(app.aaps.pump.equil.R.string.equil_low_insulin) + insulin + "U",
                            Notification.NORMAL, app.aaps.core.ui.R.raw.alarm
                        )
                        preferences.put(EquilBooleanKey.AlarmInsulin10, true)
                    }
                }
                in 3..5 -> {
                    if (!preferences.get(EquilBooleanKey.AlarmInsulin5)) {
                        rxBus.send(EventDismissNotification(Notification.EQUIL_ALARM_INSULIN))
                        equilManager.showNotification(
                            Notification.EQUIL_ALARM_INSULIN,
                            rh.gs(app.aaps.pump.equil.R.string.equil_low_insulin) + insulin + "U",
                            Notification.NORMAL, app.aaps.core.ui.R.raw.alarm
                        )
                        preferences.put(EquilBooleanKey.AlarmInsulin5, true)
                    }
                }
                in Int.MIN_VALUE..2 -> {
                    rxBus.send(EventDismissNotification(Notification.EQUIL_ALARM_INSULIN))
                    equilManager.showNotification(
                        Notification.EQUIL_ALARM_INSULIN,
                        rh.gs(app.aaps.pump.equil.R.string.equil_low_insulin) + insulin + "U",
                        Notification.URGENT, app.aaps.core.ui.R.raw.alarm
                    )
                }
            }
        }
    }

    private fun resendPumpSettings() {
        val profile = pumpSync.expectedPumpState().profile ?: return
        val maxBasal = max(preferences.get(DoubleKey.ApsMaxBasal), profile.getMaxDailyBasal())
        commandQueue.customCommand(
            CmdSettingSet(constraintsChecker.getMaxBolusAllowed().value(), maxBasal, aapsLogger, preferences, equilManager),
            object : Callback() {
                override fun run() {
                    if (result.success) ToastUtils.infoToast(context, rh.gs(app.aaps.pump.equil.R.string.equil_pump_updated))
                    else ToastUtils.infoToast(context, rh.gs(app.aaps.pump.equil.R.string.equil_error))
                }
            })
    }

    companion object {

        private val BASAL_STEP_DURATION: Duration = Duration.standardMinutes(30)
        fun toDuration(dateTime: DateTime): Duration = Duration(dateTime.toLocalTime().millisOfDay.toLong())
    }
}
