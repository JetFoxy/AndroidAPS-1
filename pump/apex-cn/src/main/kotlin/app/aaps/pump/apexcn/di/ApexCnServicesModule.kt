package app.aaps.pump.apexcn.di

import app.aaps.pump.apexcn.ApexCnDriverStatus
import app.aaps.pump.apexcn.ApexCnService
import app.aaps.pump.apexcn.connectivity.ApexCnBluetooth
import dagger.Module
import dagger.android.ContributesAndroidInjector
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
@Suppress("unused")
abstract class ApexCnServicesModule {
	@ContributesAndroidInjector abstract fun contributesApexCnDriverStatus(): ApexCnDriverStatus
	@ContributesAndroidInjector abstract fun contributesApexCnBluetooth(): ApexCnBluetooth
	@ContributesAndroidInjector abstract fun contributesApexCnService(): ApexCnService
}
