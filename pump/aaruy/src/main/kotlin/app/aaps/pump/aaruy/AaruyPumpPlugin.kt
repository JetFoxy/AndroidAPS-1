package app.aaps.pump.aaruy

import android.content.Context
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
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
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.aaruy.ble.AaruyBleManager
import app.aaps.pump.aaruy.ble.AaruyBleTransportImpl
import app.aaps.pump.aaruy.compose.AaruyComposeContent
import app.aaps.pump.aaruy.keys.AaruyStringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * AARUY pump driver.
 *
 * Dosing paths are implemented from the reverse-engineered protocol but are **unverified on hardware**.
 * The plugin is listed so it can be selected and verified once a live pump is available; do not run it
 * on a person before that verification.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@IntKey(1200)
@SingleIn(AppScope::class)
@Inject
class AaruyPumpPlugin(
    aapsLogger: AAPSLogger,
    override val rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    private val context: Context,
    private val dateUtil: DateUtil,
    private val pumpSync: PumpSync,
    notificationManager: NotificationManager,
    private val pumpEnactResultProvider: () -> PumpEnactResult
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .pluginName(TextRef.AndroidRes(R.string.aaruy))
        .description(TextRef.AndroidRes(R.string.aaruy_pump_description))
        .composeContent { plugin -> AaruyComposeContent(plugin as AaruyPumpPlugin) },
    ownPreferences = AaruyStringKey.entries,
    aapsLogger, rh, preferences, commandQueue, notificationManager
), Pump {

    private var scope: CoroutineScope? = null
    private var manager: AaruyBleManager? = null
    private var pump: AaruyPump? = null

    private val emptyLastDataTime = MutableStateFlow(0L)
    override val lastDataTime: StateFlow<Long> get() = pump?.lastDataTime ?: emptyLastDataTime
    private val _lastBolusTime = MutableStateFlow<Long?>(null)
    override val lastBolusTime: StateFlow<Long?> = _lastBolusTime
    private val _lastBolusAmount = MutableStateFlow<PumpInsulin?>(null)
    override val lastBolusAmount: StateFlow<PumpInsulin?> = _lastBolusAmount
    private val emptyReservoir = MutableStateFlow(PumpInsulin(0.0))
    override val reservoirLevel: StateFlow<PumpInsulin> get() = pump?.reservoirLevel ?: emptyReservoir
    private val _batteryLevel = MutableStateFlow<Int?>(null)
    override val batteryLevel: StateFlow<Int?> = _batteryLevel

    override val pumpDescription = PumpDescription().also { it.fillFor(PumpType.AARUY) }

    // --- UI access ---

    private val falseFlow = MutableStateFlow(false)
    val isConnectedFlow: StateFlow<Boolean> get() = manager?.connected ?: falseFlow
    val isReadyFlow: StateFlow<Boolean> get() = manager?.ready ?: falseFlow

    fun deviceAddress(): String = preferences.get(AaruyStringKey.Device)
    fun setDeviceAddress(mac: String) = preferences.put(AaruyStringKey.Device, mac)
    fun connectNow() = connect("aaruy-ui")
    fun disconnectNow() = disconnect("aaruy-ui")

    override suspend fun onStart() {
        super.onStart()
        val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scope = newScope
        val transport = AaruyBleTransportImpl(context, aapsLogger)
        val m = AaruyBleManager(aapsLogger, transport, newScope)
        val p = AaruyPump(aapsLogger, m.frames, m::read, m::write, newScope, dateUtil::now)
        manager = m
        pump = p
        newScope.launch {
            m.ready.collect { ready -> if (ready) { p.syncTime(); p.requestStatus() } }
        }
    }

    override suspend fun onStop() {
        manager?.disconnect()
        scope?.cancel()
        scope = null
        manager = null
        pump = null
        super.onStop()
    }

    // --- state ---

    override fun isConfigured(): Boolean = preferences.get(AaruyStringKey.Device).isNotEmpty()
    override fun isInitialized(): Boolean = isConfigured() && (pump?.lastDataTime?.value ?: 0L) > 0
    override fun isSuspended(): Boolean = false
    override fun isBusy(): Boolean = false
    override fun isConnected(): Boolean = manager?.connected?.value == true
    override fun isConnecting(): Boolean = false
    override fun isHandshakeInProgress(): Boolean = manager?.let { it.connected.value && !it.ready.value } == true

    override fun connect(reason: String) {
        aapsLogger.debug(LTag.PUMP, "AARUY connect - reason: $reason")
        val mac = preferences.get(AaruyStringKey.Device)
        if (mac.isNotEmpty()) manager?.connect(mac)
    }

    override fun disconnect(reason: String) {
        manager?.disconnect()
    }

    override fun stopConnecting() {}

    override suspend fun getPumpStatus(reason: String) {
        if (manager?.ready?.value == true) pump?.requestStatus()
    }

    // --- therapy ---
    //
    // Payloads come from the reverse-engineered protocol; the pump's acknowledgement is NOT verified
    // (see AaruyPump). Every path here must be confirmed on real hardware before use.

    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult = notImplemented()
    override fun isThisProfileSet(profile: PumpProfile): Boolean = runBlocking { pumpSync.expectedPumpState() }.profile?.isEqual(profile) == true

    override val baseBasalRate: PumpRate
        get() = PumpRate(runBlocking { pumpSync.expectedPumpState() }.profile?.getBasal() ?: 0.0)

    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
        if (detailedBolusInfo.insulin <= 0.0) {
            return pumpEnactResultProvider().success(false).enacted(false).bolusDelivered(0.0).comment(rh.gs(R.string.aaruy_command_failed))
        }
        val result = pump?.bolus(total = detailedBolusInfo.insulin, immediate = detailedBolusInfo.insulin, delayMinutes = 0)
            ?: return notImplemented()
        if (result != AaruyCommandResult.SUCCESS) {
            return pumpEnactResultProvider().success(false).enacted(false).bolusDelivered(0.0).comment(rh.gs(R.string.aaruy_command_failed))
        }
        _lastBolusTime.value = dateUtil.now()
        _lastBolusAmount.value = PumpInsulin(detailedBolusInfo.insulin)
        return pumpEnactResultProvider().success(true).enacted(true).bolusDelivered(detailedBolusInfo.insulin)
    }

    override fun stopBolusDelivering() {
        scope?.launch { pump?.cancelBolus() }
    }

    override suspend fun setTempBasalAbsolute(absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
        if (durationInMinutes <= 0) return pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.aaruy_command_failed))
        val result = pump?.setTempBasal(absoluteRate, durationInMinutes) ?: return notImplemented()
        return if (result == AaruyCommandResult.SUCCESS) {
            pumpEnactResultProvider().success(true).enacted(true).isTempCancel(false).absolute(absoluteRate).duration(durationInMinutes)
        } else {
            pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.aaruy_command_failed))
        }
    }

    override suspend fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult =
        pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.aaruy_command_failed))

    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
        val result = pump?.cancelTempBasal() ?: return notImplemented()
        return if (result == AaruyCommandResult.SUCCESS) {
            pumpEnactResultProvider().success(true).enacted(true).isTempCancel(true)
        } else {
            pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.aaruy_command_failed))
        }
    }

    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
        val result = pump?.extendedBolus(insulin, durationInMinutes) ?: return notImplemented()
        return if (result == AaruyCommandResult.SUCCESS) {
            pumpEnactResultProvider().success(true).enacted(true).isTempCancel(false).duration(durationInMinutes)
        } else {
            pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.aaruy_command_failed))
        }
    }

    override suspend fun cancelExtendedBolus(): PumpEnactResult {
        val result = pump?.cancelBolus() ?: return notImplemented()
        return if (result == AaruyCommandResult.SUCCESS) {
            pumpEnactResultProvider().success(true).enacted(true).isTempCancel(true)
        } else {
            pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.aaruy_command_failed))
        }
    }

    override suspend fun loadTDDs(): PumpEnactResult = notImplemented()

    override fun manufacturer() = pumpDescription.pumpType.manufacturer()
    override fun model(): PumpType = pumpDescription.pumpType
    override fun serialNumber(): String = pump?.serial?.value?.takeIf { it.isNotEmpty() } ?: preferences.get(AaruyStringKey.Serial)

    override val isFakingTempsByExtendedBoluses: Boolean = false

    override fun canHandleDST(): Boolean = false

    private fun notImplemented(): PumpEnactResult =
        pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.aaruy_not_implemented))
}
