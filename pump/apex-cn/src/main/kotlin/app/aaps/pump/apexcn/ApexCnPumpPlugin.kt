package app.aaps.pump.apexcn

import android.content.Context
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import javax.inject.Inject
import javax.inject.Provider

class ApexCnPumpPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    val context: Context,
    val config: Config,
    val constraintsChecker: ConstraintsChecker,
    private val pumpEnactResultProvider: Provider<PumpEnactResult>,
    private val pumpSync: PumpSync
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .pluginName(R.string.apex_cn_plugin_name)
        .shortName(R.string.apex_cn_plugin_shortname)
        .description(R.string.apex_cn_plugin_description),
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    commandQueue = commandQueue
) {
    override fun onStart() {}
    override fun onStop() {}
}
