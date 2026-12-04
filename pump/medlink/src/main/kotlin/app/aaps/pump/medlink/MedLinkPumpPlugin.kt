package app.aaps.pump.medlink

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.defs.fillFor
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.interfaces.rx.events.EventAppExit
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.medlink.data.MedLinkPump
import app.aaps.pump.medlink.keys.MedLinkStringKey
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey as MetroIntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow

// Pump plugin registration — @IntKey range 1000-1200
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@MetroIntKey(1160)
@SingleIn(AppScope::class)
class MedLinkPumpPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    override val rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    private val context: Context,
    private val rxBus: RxBus,
    private val pumpSync: PumpSync,
    private val dateUtil: DateUtil,
    private val pump: MedLinkPump,
    private val pumpEnactResultProvider: () -> PumpEnactResult,
    notificationManager: NotificationManager,
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .composeContent { _ -> app.aaps.pump.medlink.compose.MedLinkComposeContent() }
        .pluginName(TextRef.AndroidRes(R.string.medlink_plugin_name))
        .description(TextRef.AndroidRes(R.string.medlink_plugin_description)),
    ownPreferences = MedLinkStringKey.entries,
    aapsLogger, rh, preferences, commandQueue, notificationManager
), Pump {

    private var scope: CoroutineScope? = null
    private var service: MedLinkService? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as MedLinkService.LocalBinder).getService()
            aapsLogger.debug(LTag.PUMP, "MedLinkService connected")
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            aapsLogger.debug(LTag.PUMP, "MedLinkService disconnected")
        }
    }

    override suspend fun onStart() {
        super.onStart()
        context.bindService(Intent(context, MedLinkService::class.java), serviceConnection, Context.BIND_AUTO_CREATE)
        // UNDISPATCHED because RxBus has no replay, so a scheduled collector could miss an event
        // sent before it starts.
        val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scope = newScope
        rxBus.toFlow(EventAppExit::class)
            .collectResilient(newScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) { context.unbindService(serviceConnection) }
    }

    override suspend fun onStop() {
        context.unbindService(serviceConnection)
        scope?.cancel()
        scope = null
        super.onStop()
    }

    // --- Pump identification ---

    override fun manufacturer() = ManufacturerType.Medtronic
    override fun model() = PumpType.MEDLINK_MEDTRONIC_554_754_VEO
    override fun serialNumber() = "754-MedLink"
    override val pumpDescription = PumpDescription().fillFor(model())

    // --- Connection state ---

    override fun isConnected() = service?.isConnected == true
    override fun isConnecting() = service != null && service?.isConnected == false
    override fun isHandshakeInProgress() = false
    override fun isBusy() = false
    override fun isInitialized() = pump.isInitialized && service != null
    override fun isSuspended() = !pump.isRunning
    override fun canHandleDST() = false
    override val isFakingTempsByExtendedBoluses = false

    // --- Pump data ---

    override val lastDataTime: StateFlow<Long> = pump.lastDataTime
    override val lastBolusTime: StateFlow<Long?> = pump.lastBolusTime
    override val lastBolusAmount: StateFlow<PumpInsulin?> = pump.lastBolusAmount
    override val baseBasalRate: PumpRate get() = PumpRate(pump.currentBasalRate)
    override val reservoirLevel: StateFlow<PumpInsulin> = pump.reservoirLevel
    override val batteryLevel: StateFlow<Int?> = pump.batteryLevel

    // --- Commands ---

    override fun connect(reason: String) { aapsLogger.debug(LTag.PUMP, "connect: $reason") }
    override fun disconnect(reason: String) { aapsLogger.debug(LTag.PUMP, "disconnect: $reason") }
    override fun stopConnecting() {}
    override fun finishHandshaking() {}

    override suspend fun getPumpStatus(reason: String) {
        aapsLogger.debug(LTag.PUMP, "getPumpStatus: $reason")
        service?.requestStatus()
    }

    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult =
        pumpEnactResultProvider().apply {
            success = false
            enacted = false
            comment = rh.gs(R.string.medlink_basal_profile_not_supported)
        }

    override fun isThisProfileSet(profile: PumpProfile) = true

    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
        val result = pumpEnactResultProvider()
        if (!isConnected()) return result.apply { success = false; comment = rh.gs(R.string.medlink_not_connected) }
        val units = detailedBolusInfo.insulin
        if (units <= 0) return result.apply { success = false; comment = rh.gs(R.string.medlink_invalid_bolus) }

        aapsLogger.info(LTag.PUMP, "Delivering bolus $units U")
        val delivered = service?.deliverBolus(units) == true
        if (delivered) {
            val now = System.currentTimeMillis()
            pump.updateLastBolus(now, units)
            pumpSync.syncBolusWithPumpId(
                timestamp = now,
                amount = PumpInsulin(units),
                type = detailedBolusInfo.bolusType,
                pumpId = now,
                pumpType = model(),
                pumpSerial = serialNumber()
            )
        }
        return result.apply {
            success = delivered
            bolusDelivered = if (delivered) units else 0.0
            enacted = delivered
        }
    }

    override fun stopBolusDelivering() { service?.stopPump() }

    override suspend fun setTempBasalAbsolute(
        absoluteRate: Double, durationInMinutes: Int,
        enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType
    ): PumpEnactResult {
        val currentRate = pump.currentBasalRate
        val percent = if (currentRate > 0) ((absoluteRate / currentRate) * 100).toInt() else 100
        return setTempBasalPercent(percent, durationInMinutes, enforceNew, tbrType)
    }

    override suspend fun setTempBasalPercent(
        percent: Int, durationInMinutes: Int,
        enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType
    ): PumpEnactResult {
        val result = pumpEnactResultProvider()
        if (!isConnected()) return result.apply { success = false; comment = rh.gs(R.string.medlink_not_connected) }

        // Virtual TBR: tracked in AAPS, not in pump hardware
        pumpSync.syncTemporaryBasalWithPumpId(
            timestamp = System.currentTimeMillis(),
            rate = PumpRate(percent.toDouble()),
            duration = durationInMinutes * 60 * 1000L,
            isAbsolute = false,
            type = tbrType,
            pumpId = System.currentTimeMillis(),
            pumpType = model(),
            pumpSerial = serialNumber()
        )
        pump.tbrPercent = percent
        pump.tbrDurationMinutes = durationInMinutes
        pump.tbrRemainingMinutes = durationInMinutes
        return result.apply {
            success = true
            enacted = true
            this.percent = percent
            duration = durationInMinutes
            isPercent = true
            isTempCancel = false
        }
    }

    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
        pump.tbrPercent = 0
        pump.tbrDurationMinutes = 0
        pump.tbrRemainingMinutes = 0
        pumpSync.syncStopTemporaryBasalWithPumpId(
            timestamp = System.currentTimeMillis(),
            endPumpId = System.currentTimeMillis(),
            pumpType = model(),
            pumpSerial = serialNumber()
        )
        return pumpEnactResultProvider().apply { success = true; enacted = true; isTempCancel = true }
    }

    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult =
        pumpEnactResultProvider().apply { success = false; enacted = false; comment = rh.gs(R.string.medlink_extended_bolus_not_supported) }

    override suspend fun cancelExtendedBolus(): PumpEnactResult =
        pumpEnactResultProvider().apply { success = true; enacted = false }

    override suspend fun loadTDDs(): PumpEnactResult =
        pumpEnactResultProvider().apply { success = false; comment = rh.gs(R.string.medlink_not_supported) }
}
