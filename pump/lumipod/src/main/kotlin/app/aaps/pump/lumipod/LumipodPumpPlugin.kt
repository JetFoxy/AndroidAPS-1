package app.aaps.pump.lumipod

import android.content.Context
import android.os.SystemClock
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.pump.defs.TimeChangeType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.pump.BlePreCheck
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
import app.aaps.core.interfaces.pump.mapState
import app.aaps.core.interfaces.queue.Command
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.icons.IcPluginEquil
import app.aaps.pump.equil.EquilConst
import app.aaps.pump.equil.data.RunMode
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
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.command.CmdBasalSet
import app.aaps.pump.lumipod.manager.command.CmdLargeBasalSet
import app.aaps.pump.lumipod.manager.command.CmdLumipodSession
import app.aaps.pump.lumipod.manager.command.CmdRunningModeGet
import app.aaps.pump.lumipod.manager.command.CmdSettingSet
import app.aaps.pump.lumipod.manager.command.CmdTempBasalGet
import app.aaps.pump.lumipod.manager.command.CmdTempBasalSet
import app.aaps.pump.lumipod.manager.command.CmdTimeSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.joda.time.DateTime
import org.joda.time.Duration
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.math.max

@Singleton
class LumipodPumpPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    private val rxBus: RxBus,
    private val context: Context,
    private val pumpSync: PumpSync,
    private val equilManager: EquilManager,
    private val pumpEnactResultProvider: Provider<PumpEnactResult>,
    private val constraintsChecker: ConstraintsChecker,
    private val ch: ConcentrationHelper,
    private val notificationManager: NotificationManager,
    private val protectionCheck: ProtectionCheck,
    private val blePreCheck: BlePreCheck,
    private val config: Config
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .icon(IcPluginEquil)
        .pluginName(R.string.lumipod_name)
        .shortName(R.string.lumipod_name_short)
        .description(R.string.lumipod_pump_description),
    ownPreferences = listOf(
        EquilBooleanKey::class.java, EquilBooleanPreferenceKey::class.java,
        EquilIntPreferenceKey::class.java, EquilStringKey::class.java,
        LumipodStringKey::class.java
    ),
    aapsLogger, rh, preferences, commandQueue
), Pump {

    override val pumpDescription: PumpDescription = PumpDescription().fillFor(PumpType.EQUIL)

    private var scope: CoroutineScope? = null

    override suspend fun onStart() {
        super.onStart()
        equilManager.init()
        val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scope = newScope
        rxBus.toFlow(EventEquilDataChanged::class.java)
            .collectResilient(newScope, aapsLogger, LTag.PUMP) { playAlarm() }
        rxBus.toFlow(EventEquilAlarm::class.java)
            .collectResilient(newScope, aapsLogger, LTag.PUMP) { eventEquilError ->
                commandQueue.performing()?.let {
                    if (it.commandType == Command.CommandType.BOLUS) {
                        notificationManager.dismiss(NotificationId.EQUIL_ALARM)
                        notificationManager.post(NotificationId.EQUIL_ALARM, eventEquilError.tips, soundRes = app.aaps.core.ui.R.raw.alarm)
                        stopBolusDelivering()
                    }
                }
            }
    }

    override suspend fun onStop() {
        super.onStop()
        scope?.cancel()
        scope = null
    }

    override fun isConfigured(): Boolean = true
    override fun isInitialized(): Boolean = true

    override fun isConnected(): Boolean {
        if (!isPaired()) return true
        if (equilManager.equilState?.address.isNullOrEmpty()) return true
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
        }
    }

    override fun disconnect(reason: String) {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod disconnect: $reason")
        equilManager.closeBleAuto()
    }

    /**
     * Force-disconnect the pump and clear all local pairing state without sending
     * any BLE commands — safe to call even when the pump is unresponsive.
     *
     * Mirrors the official app's [PumpManager.pumpUnPair] (disconnect → unregister →
     * destory → pumpModel=null). Our implementation skips the native controller
     * lifecycle (we reuse EquilBleTransport) and just clears:
     * - Operational session state
     * - BLE connection (auto-close)
     * - Address and serial from equilState
     * - Lumipod credentials from preferences
     *
     * After this call the pump must be re-paired from scratch — same as the
     * official app's full-recovery exitLogin path.
     */
    fun forceDisconnectAndUnpair() {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod forceDisconnectAndUnpair")
        LumipodOperationalState.clear()
        equilManager.closeBleAuto()
        equilManager.equilState?.address = ""
        equilManager.equilState?.serialNumber = ""
        preferences.remove(LumipodStringKey.Device)
        preferences.remove(LumipodStringKey.Password)
        preferences.remove(LumipodStringKey.Identity)
    }

    /**
     * Full recovery — factory-reset the pump driver state without server unregistration.
     * Call when the pump is unresponsive and repeated reconnect attempts fail.
     *
     * Mirrors the official app's [AppPumpManager.exitLogin] minus the server API call
     * and ObjectBox wipe (AAPS uses its own DB, not MicroTech's ObjectBox).
     *
     * The call sequence:
     * 1. Force-disconnect BLE + clear pairing state
     * 2. Reset Equil state (run mode, insulin, history)
     * 3. The user must re-pair from the AAPS UI
     */
    fun forceRecover() {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod forceRecover: full state reset")
        forceDisconnectAndUnpair()
        equilManager.equilState?.runMode = null
        equilManager.equilState?.currentInsulin = 0
        equilManager.equilState?.battery = 0
        equilManager.equilState?.basalSchedule = null
        equilManager.setBluetoothConnectionState(BluetoothConnectionState.DISCONNECTED)
    }

    override fun stopConnecting() {}
    override fun isSuspended(): Boolean {
        val runMode = equilManager.equilState?.runMode
        return if (isPaired()) runMode == RunMode.SUSPEND || runMode == RunMode.STOP else true
    }

    private fun isPaired(): Boolean = !equilManager.equilState?.address.isNullOrEmpty()

    override suspend fun getPumpStatus(reason: String) {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod getPumpStatus: $reason")
        if (isPaired())
            pluginScope.launch { commandQueue.customCommand(CmdRunningModeGet(aapsLogger, preferences, equilManager)) }
    }

    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setNewBasalProfile")
        val mode = equilManager.equilState?.runMode
        if (mode === RunMode.RUN || mode === RunMode.SUSPEND) {
            val basalSchedule = BasalSchedule.mapProfileToBasalSchedule(profile)
            val maxBolus = ch.toPump(constraintsChecker.getMaxBolusAllowed().value()).cU
            val maxBasal = ch.toPumpRate(max(preferences.get(DoubleKey.ApsMaxBasal), profile.getMaxDailyBasal())).cU
            val settingResult = equilManager.executeCmd(CmdSettingSet(maxBolus, maxBasal, aapsLogger, preferences, equilManager))
            if (!settingResult.success) return settingResult
            SystemClock.sleep(EquilConst.EQUIL_BLE_NEXT_CMD)
            val result = equilManager.executeCmd(CmdBasalSet(basalSchedule, profile, aapsLogger, preferences, equilManager))
            if (result.success) equilManager.equilState?.basalSchedule = basalSchedule
            return result
        }
        return pumpEnactResultProvider.get().enacted(false).success(false).comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
    }

    override fun isThisProfileSet(profile: PumpProfile): Boolean =
        if (!isPaired()) true else equilManager.equilState?.basalSchedule == BasalSchedule.mapProfileToBasalSchedule(profile)

    override val lastDataTime: kotlinx.coroutines.flow.StateFlow<Long> = equilManager.lastConnectionFlow
    override val lastBolusTime: kotlinx.coroutines.flow.StateFlow<Long?> = equilManager.lastBolusTimeFlow
    override val lastBolusAmount: kotlinx.coroutines.flow.StateFlow<PumpInsulin?> = equilManager.lastBolusAmountFlow.mapState { it?.let(::PumpInsulin) }
    override val baseBasalRate: PumpRate get() = PumpRate(if (isSuspended()) 0.0 else equilManager.equilState?.basalSchedule?.rateAt(toDuration(DateTime.now())) ?: 0.0)
    override val reservoirLevel: kotlinx.coroutines.flow.StateFlow<PumpInsulin> = equilManager.reservoirFlow.mapState(::PumpInsulin)
    override val batteryLevel: kotlinx.coroutines.flow.StateFlow<Int?> = equilManager.batteryFlow

    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
        if (detailedBolusInfo.insulin == 0.0)
            return pumpEnactResultProvider.get().success(false).enacted(false).bolusDelivered(0.0).comment("Invalid input")
        if (equilManager.equilState?.runMode !== RunMode.RUN)
            return pumpEnactResultProvider.get().enacted(false).success(false).bolusDelivered(0.0)
                .comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
        val lastInsulin = equilManager.equilState?.currentInsulin ?: 0
        if (detailedBolusInfo.insulin > lastInsulin)
            return pumpEnactResultProvider.get().success(false).enacted(false).bolusDelivered(0.0)
                .comment(app.aaps.pump.equil.R.string.equil_not_enough_insulin)
        val result = equilManager.executeCmd(CmdLargeBasalSet(detailedBolusInfo.insulin, aapsLogger, preferences, equilManager))
        result.bolusDelivered = if (result.success) detailedBolusInfo.insulin else 0.0
        return result
    }

    override fun stopBolusDelivering() {
        equilManager.executeCmd(CmdLargeBasalSet(0.0, aapsLogger, preferences, equilManager))
    }

    override suspend fun setTempBasalAbsolute(
        absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: TemporaryBasalType
    ): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setTempBasalAbsolute $absoluteRate $durationInMinutes")
        if (durationInMinutes <= 0 || durationInMinutes % BASAL_STEP_DURATION.standardMinutes != 0L)
            return pumpEnactResultProvider.get().success(false)
                .comment(rh.gs(app.aaps.pump.equil.R.string.equil_error_set_temp_basal_failed_validation, BASAL_STEP_DURATION.standardMinutes))
        if (equilManager.equilState?.runMode !== RunMode.RUN)
            return pumpEnactResultProvider.get().enacted(false).success(false)
                .comment(rh.gs(app.aaps.pump.equil.R.string.equil_pump_not_run))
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

    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod cancelTempBasal")
        return setTempBasal(0.0, 0, true)
    }

    override suspend fun setTempBasalPercent(
        percent: Int,
        durationInMinutes: Int,
        enforceNew: Boolean,
        tbrType: TemporaryBasalType
    ): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setTempBasalPercent $percent $durationInMinutes")
        return pumpEnactResultProvider.get().success(false).enacted(false)
            .comment("Percent temp basal not supported")
    }

    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod setExtendedBolus $insulin $durationInMinutes")
        return pumpEnactResultProvider.get().success(false).enacted(false)
            .comment("Extended bolus not supported")
    }

    override suspend fun cancelExtendedBolus(): PumpEnactResult {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod cancelExtendedBolus")
        return pumpEnactResultProvider.get().success(false).enacted(false)
    }

    override suspend fun loadTDDs(): PumpEnactResult = pumpEnactResultProvider.get().success(false).enacted(false)
    override fun isBatteryChangeLoggingEnabled(): Boolean = false

    private fun getTempBasalPump(): PumpEnactResult {
        val command = CmdTempBasalGet(aapsLogger, preferences, equilManager)
        val result = equilManager.executeCmd(command)
        if (result.success) result.enacted(command.time != 0)
        return result
    }

    private fun setTempBasal(insulin: Double, durationMin: Int, cancel: Boolean): PumpEnactResult {
        val command = CmdTempBasalSet(insulin, durationMin, aapsLogger, preferences, equilManager)
        val result = equilManager.executeCmd(command)
        if (result.success) {
            result.enacted(true)
            result.isTempCancel = cancel
        }
        return result
    }

    override fun manufacturer(): ManufacturerType = ManufacturerType.Equil
    override fun model(): PumpType = PumpType.EQUIL
    override fun serialNumber(): String = equilManager.equilState?.serialNumber ?: ""

    override fun executeCustomCommand(customCommand: CustomCommand): PumpEnactResult? {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod executeCustomCommand $customCommand")
        return if (customCommand is BaseCmd) equilManager.executeCmd(customCommand) else null
    }

    override suspend fun timezoneOrDSTChanged(timeChangeType: TimeChangeType) {
        aapsLogger.debug(LTag.PUMP, "Lumipod DST/timezone changed")
        commandQueue.customCommand(CmdTimeSet(aapsLogger, preferences, equilManager))
    }

    override val isFakingTempsByExtendedBoluses: Boolean = false
    override fun canHandleDST(): Boolean = false

    private fun computeLumipodIdentity(): ByteArray {
        val saved = preferences.get(LumipodStringKey.Identity)
        if (saved.isNotEmpty()) return saved.toByteArray()
        return "2a2b54d18fe257a8345b61455e5f8373".toByteArray()
    }

    private fun playAlarm() {
        val insulin = equilManager.equilState?.currentInsulin ?: 0
        if (equilManager.equilState?.runMode === RunMode.RUN) {
            when (insulin) {
                in Int.MIN_VALUE..2 -> notificationManager.post(
                    NotificationId.EQUIL_ALARM_INSULIN,
                    rh.gs(app.aaps.pump.equil.R.string.equil_low_insulin) + insulin + "U",
                    level = NotificationLevel.URGENT,
                    soundRes = app.aaps.core.ui.R.raw.alarm
                )
            }
        }
    }

    companion object {
        private val BASAL_STEP_DURATION: Duration = Duration.standardMinutes(30)
        fun toDuration(dateTime: DateTime): Duration = Duration(dateTime.toLocalTime().millisOfDay.toLong())
    }
}
