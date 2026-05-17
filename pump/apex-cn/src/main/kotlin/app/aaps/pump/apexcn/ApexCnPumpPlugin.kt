package app.aaps.pump.apexcn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.DoseStepSize
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.waitMillis
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import javax.inject.Inject
import javax.inject.Provider

class ApexCnPumpPlugin @Inject constructor(
	aapsLogger: AAPSLogger,
	rh: ResourceHelper,
	preferences: Preferences,
	commandQueue: CommandQueue,
	val context: Context,
	val rxBus: RxBus,
	val aapsSchedulers: AapsSchedulers,
	val dateUtil: app.aaps.core.interfaces.utils.DateUtil,
	val config: Config,
	private val pumpEnactResultProvider: Provider<PumpEnactResult>
) : PumpPluginBase(
	pluginDescription = PluginDescription()
		.mainType(PluginType.PUMP)
		.pluginName(R.string.apex_cn_plugin_name)
		.shortName(R.string.apex_cn_plugin_shortname)
		.description(R.string.apex_cn_plugin_description)
		.pluginIcon(R.drawable.ic_apex_cn)
		.preferencesId(PluginDescription.PREFERENCE_SCREEN),
	aapsLogger, rh, preferences, commandQueue
), Pump, PluginConstraints {

	private val disposable = CompositeDisposable()
	private var service: ApexCnService? = null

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

	override fun onStart() {
		super.onStart()
		aapsLogger.debug(LTag.PUMP, "ApexCnPumpPlugin started")

		val intent = Intent(context, ApexCnService::class.java)
		context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
		context.startService(intent)
	}

	override fun onStop() {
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

	override val pumpDescription: PumpDescription = PumpDescription().apply {
		pumpType = PumpType.APEX_CN
		manufacturer = ManufacturerType.Apex
		basalStep = 0.05
		bolusStep = 0.01
		doseStepSize = DoseStepSize.Apex
		maxBolus = 25.0
		maxBasal = 10.0
		iob = true
	}

	override val pump: Pump
		get() = this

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

	override fun getPumpStatus(reason: String): Boolean {
		return true
	}

	override fun isConnected(): Boolean {
		return true
	}

	override fun isConnecting(): Boolean {
		return false
	}

	override fun isSuspended(): Boolean {
		return false
	}

	override fun executeCustomAction(customActionType: String): PumpEnactResult {
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
	}

	override fun bolus(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult {
		val result = pumpEnactResultProvider.get()
		aapsLogger.debug(LTag.PUMP, "Bolus: ${detailedBolusInfo.insulin} units")
		service?.bolus(detailedBolusInfo.insulin, detailedBolusInfo.timestamp)
		return result.success(true)
	}

	override fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult {
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
	}

	override fun cancelExtendedBolus(): PumpEnactResult {
		return pumpEnactResultProvider.get().success(false).comment("Not implemented")
	}
}
