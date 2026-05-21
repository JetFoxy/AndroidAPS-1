package app.aaps.plugins.automationstate.di

import app.aaps.core.interfaces.automation.AutomationStateInterface
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.plugins.automationstate.AutomationStatePlugin
import app.aaps.plugins.automationstate.services.AutomationStateService
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AutomationStateModule {

    @Binds
    abstract fun bindAutomationStatePlugin(plugin: AutomationStatePlugin): PluginBase

    companion object {
        @Provides
        @Singleton
        fun provideAutomationStateInterface(service: AutomationStateService): AutomationStateInterface {
            return service
        }
    }
}
