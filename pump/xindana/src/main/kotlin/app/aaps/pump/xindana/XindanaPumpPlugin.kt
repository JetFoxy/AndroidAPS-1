package app.aaps.pump.xindana

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.pump.defs.fillFor
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpPluginBase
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
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.pump.xindana.utils.keys.XindanaStringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey as MetroIntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.interfaces.pump.PumpProfile

// Pump plugin registration — @IntKey range 1000-1200
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@MetroIntKey(1150)
@SingleIn(AppScope::class)
class XindanaPumpPlugin @Inject constructor(
	aapsLogger: AAPSLogger,
	override val rh: ResourceHelper,
	preferences: Preferences,
	commandQueue: CommandQueue,
	val context: Context,
	val rxBus: RxBus,
	val dateUtil: DateUtil,
	val config: Config,
	val profileFunction: ProfileFunction,
	private val pumpEnactResultProvider: () -> PumpEnactResult,
	notificationManager: NotificationManager
) : PumpPluginBase(
	pluginDescription = PluginDescription()
		.mainType(PluginType.PUMP)
		.composeContent { _ -> app.aaps.pump.xindana.compose.XindanaComposeContent() }
		.pluginName(TextRef.AndroidRes(R.string.xindana_plugin_name))
		.description(TextRef.AndroidRes(R.string.xindana_plugin_description)),
	ownPreferences = XindanaStringKey.entries,
	aapsLogger, rh, preferences, commandQueue, notificationManager
), Pump, PluginConstraints {

	private var scope: CoroutineScope? = null
	private var service: XindanaService? = null
	private val pump = XindanaPump()

	private val serviceConnection = object : ServiceConnection {
		override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
			val localBinder = binder as? XindanaService.LocalBinder
			service = localBinder?.getService()
			aapsLogger.debug(LTag.PUMP, "XindanaService connected")
		}

		override fun onServiceDisconnected(name: ComponentName?) {
			service = null
			aapsLogger.debug(LTag.PUMP, "XindanaService disconnected")
		}
	}

	override suspend fun onStart() {
		super.onStart()
		aapsLogger.debug(LTag.PUMP, "XindanaPumpPlugin started")

		val intent = Intent(context, XindanaService::class.java)
		context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
		context.startService(intent)

		// UNDISPATCHED because RxBus has no replay, so a scheduled collector could miss an event
		// sent before it starts.
		val newScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
		scope = newScope
		rxBus.toFlow(EventAppExit::class)
			.collectResilient(newScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) { disconnect("App exit") }
	}

	override suspend fun onStop() {
		aapsLogger.debug(LTag.PUMP, "XindanaPumpPlugin stopped")
		try {
			context.unbindService(serviceConnection)
		} catch (e: Exception) {
			aapsLogger.debug(LTag.PUMP, "Error unbinding service: ${e.message}")
		}
		service = null
		scope?.cancel()
		scope = null
		super.onStop()
	}

	override fun connect(reason: String) {
		aapsLogger.debug(LTag.PUMP, "Connect: $reason")
		service?.connect()
	}

	override fun disconnect(reason: String) {
		aapsLogger.debug(LTag.PUMP, "Disconnect: $reason")
		service?.disconnect()
	}

	override fun stopConnecting() {
		aapsLogger.debug(LTag.PUMP, "Stop connecting")
		service?.disconnect()
	}

	override suspend fun getPumpStatus(reason: String) {
		aapsLogger.debug(LTag.PUMP, "Get pump status: $reason")
		service?.requestMainInfo()
	}

	override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
		val result = pumpEnactResultProvider()
		aapsLogger.debug(LTag.PUMP, "Bolus: ${detailedBolusInfo.insulin} units")
		service?.bolus(detailedBolusInfo.insulin, detailedBolusInfo.timestamp)
		return result.success(true)
	}

	override fun stopBolusDelivering() {
		aapsLogger.debug(LTag.PUMP, "Stop bolus delivering")
	}

	override suspend fun setTempBasalAbsolute(absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
		val result = pumpEnactResultProvider()
		aapsLogger.debug(LTag.PUMP, "Set temp basal: $absoluteRate units/h for $durationInMinutes min")
		service?.setTempBasal(absoluteRate, durationInMinutes)
		return result.success(true)
	}

	override suspend fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
		return pumpEnactResultProvider().success(false).comment(rh.gs(R.string.xindana_not_implemented))
	}

	override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
		return pumpEnactResultProvider().success(false).comment(rh.gs(R.string.xindana_not_implemented))
	}

	override fun manufacturer() = pump.manufacturer

	override fun model() = pump.model

	override fun serialNumber() = pump.serialNumber

	override suspend fun loadTDDs(): PumpEnactResult {
		return pumpEnactResultProvider().success(false).comment(rh.gs(R.string.xindana_not_implemented))
	}

	override fun canHandleDST() = false

	override val lastDataTime: StateFlow<Long> = pump.lastDataTime

	override val lastBolusTime: StateFlow<Long?> = pump.lastBolusTime

	override val lastBolusAmount: StateFlow<PumpInsulin?> = pump.lastBolusAmount

	override val baseBasalRate: PumpRate
		get() = pump.baseBasalRate

	override val reservoirLevel: StateFlow<PumpInsulin> = pump.reservoirLevel

	override val batteryLevel: StateFlow<Int?> = pump.batteryLevel

	override val isFakingTempsByExtendedBoluses = false

	override val pumpDescription = PumpDescription().fillFor(model())

	override fun isBusy() = false

	override fun isSuspended() = false

	override fun isInitialized() = service != null

	override fun isConnecting() = false

	override fun isHandshakeInProgress() = false

	override fun isConnected() = service != null

	override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult {
		return pumpEnactResultProvider().success(false).comment(rh.gs(R.string.xindana_not_implemented))
	}

	override fun isThisProfileSet(profile: PumpProfile): Boolean {
		return false
	}

	override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
		return pumpEnactResultProvider().success(false).comment(rh.gs(R.string.xindana_not_implemented))
	}

	override suspend fun cancelExtendedBolus(): PumpEnactResult {
		return pumpEnactResultProvider().success(false).comment(rh.gs(R.string.xindana_not_implemented))
	}
}
