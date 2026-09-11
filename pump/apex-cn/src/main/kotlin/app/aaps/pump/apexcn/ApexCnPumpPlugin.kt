package app.aaps.pump.apexcn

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
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAppExit
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.pump.apexcn.utils.keys.ApexCnStringKey
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.flow.StateFlow
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.interfaces.pump.PumpProfile

class ApexCnPumpPlugin @Inject constructor(
	aapsLogger: AAPSLogger,
	rh: ResourceHelper,
	preferences: Preferences,
	commandQueue: CommandQueue,
	val context: Context,
	val rxBus: RxBus,
	val aapsSchedulers: AapsSchedulers,
	val fabricPrivacy: FabricPrivacy,
	val dateUtil: DateUtil,
	val config: Config,
	val profileFunction: ProfileFunction,
	private val pumpEnactResultProvider: Provider<PumpEnactResult>
) : PumpPluginBase(
	pluginDescription = PluginDescription()
		.mainType(PluginType.PUMP)
		.pluginName(R.string.apex_cn_plugin_name)
		.shortName(R.string.apex_cn_plugin_shortname)
		.description(R.string.apex_cn_plugin_description),
	ownPreferences = listOf(ApexCnStringKey::class.java),
	aapsLogger, rh, preferences, commandQueue
), Pump, PluginConstraints {

	private val disposable = CompositeDisposable()
	private var service: ApexCnService? = null
	private val pump = ApexCnPump()

	private val serviceConnection = object : ServiceConnection {
		override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
			val localBinder = binder as? ApexCnService.LocalBinder
			service = localBinder?.getService()
			aapsLogger.debug(LTag.PUMP, "ApexCnService connected")
		}

		override fun onServiceDisconnected(name: ComponentName?) {
			service = null
			aapsLogger.debug(LTag.PUMP, "ApexCnService disconnected")
		}
	}

	override suspend fun onStart() {
		super.onStart()
		aapsLogger.debug(LTag.PUMP, "ApexCnPumpPlugin started")

		val intent = Intent(context, ApexCnService::class.java)
		context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
		context.startService(intent)

		disposable += rxBus
			.toObservable(EventAppExit::class.java)
			.observeOn(aapsSchedulers.io)
			.subscribe({ disconnect("App exit") }, fabricPrivacy::logException)
	}

	override suspend fun onStop() {
		aapsLogger.debug(LTag.PUMP, "ApexCnPumpPlugin stopped")
		try {
			context.unbindService(serviceConnection)
		} catch (e: Exception) {
			aapsLogger.debug(LTag.PUMP, "Error unbinding service: ${e.message}")
		}
		service = null
		disposable.clear()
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
		val result = pumpEnactResultProvider.get()
		aapsLogger.debug(LTag.PUMP, "Bolus: ${detailedBolusInfo.insulin} units")
		service?.bolus(detailedBolusInfo.insulin, detailedBolusInfo.timestamp)
		return result.success(true)
	}

	override fun stopBolusDelivering() {
		aapsLogger.debug(LTag.PUMP, "Stop bolus delivering")
	}

	override suspend fun setTempBasalAbsolute(absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
		val result = pumpEnactResultProvider.get()
		aapsLogger.debug(LTag.PUMP, "Set temp basal: $absoluteRate units/h for $durationInMinutes min")
		service?.setTempBasal(absoluteRate, durationInMinutes)
		return result.success(true)
	}

	override suspend fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType): PumpEnactResult {
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
	}

	override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
	}

	override fun manufacturer() = pump.manufacturer

	override fun model() = pump.model

	override fun serialNumber() = pump.serialNumber

	override suspend fun loadTDDs(): PumpEnactResult {
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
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
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
	}

	override fun isThisProfileSet(profile: PumpProfile): Boolean {
		return false
	}

	override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
	}

	override suspend fun cancelExtendedBolus(): PumpEnactResult {
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
	}
}
