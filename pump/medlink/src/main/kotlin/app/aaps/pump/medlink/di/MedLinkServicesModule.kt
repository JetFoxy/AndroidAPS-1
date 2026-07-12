package app.aaps.pump.medlink.di

import app.aaps.pump.medlink.MedLinkService
import app.aaps.pump.medlink.ble.MedLinkBluetooth
import dagger.Module
import dagger.android.ContributesAndroidInjector
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
@Suppress("unused")
abstract class MedLinkServicesModule {
	@ContributesAndroidInjector abstract fun contributesMedLinkBluetooth(): MedLinkBluetooth
	@ContributesAndroidInjector abstract fun contributesMedLinkService(): MedLinkService
}
