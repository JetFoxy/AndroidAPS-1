package app.aaps.pump.apexcn.di

import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.pump.apexcn.ApexCnPumpPlugin
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntKey
import dagger.multibindings.IntoMap

@Module(includes = [ApexCnUiModule::class, ApexCnServicesModule::class])
@InstallIn(SingletonComponent::class)
@Suppress("unused")
abstract class ApexCnModule {
    @Binds
    @PumpDriver
    @IntoMap
    @IntKey(1141)
    abstract fun bindApexCnPumpPlugin(plugin: ApexCnPumpPlugin): PluginBase
}
