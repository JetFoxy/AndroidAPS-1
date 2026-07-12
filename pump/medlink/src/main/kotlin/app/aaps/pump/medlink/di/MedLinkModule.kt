package app.aaps.pump.medlink.di

import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.pump.medlink.MedLinkPumpPlugin
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntKey
import dagger.multibindings.IntoMap

@Module(includes = [
	MedLinkServicesModule::class,
])
@InstallIn(SingletonComponent::class)
@Suppress("unused")
abstract class MedLinkModule {
	// Pump plugin registration — @IntKey range 1000–1200
	@Binds
	@PumpDriver
	@IntoMap
	@IntKey(1160)
	abstract fun bindMedLinkPumpPlugin(plugin: MedLinkPumpPlugin): PluginBase
}
