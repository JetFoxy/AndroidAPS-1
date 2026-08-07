package app.aaps.pump.lumipod.di

import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.pump.lumipod.LumipodPumpPlugin
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntKey
import dagger.multibindings.IntoMap

@Module(
    includes = [
        LumipodActivitiesModule::class
    ]
)
@InstallIn(SingletonComponent::class)
@Suppress("unused")
abstract class LumipodModule {

    @Binds
    @PumpDriver
    @IntoMap
    @IntKey(1170)
    abstract fun bindLumipodPumpPlugin(plugin: LumipodPumpPlugin): PluginBase
}
