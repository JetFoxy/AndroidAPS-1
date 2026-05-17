package app.aaps.pump.apexcn.di

import app.aaps.pump.apexcn.ApexCnBluetooth
import app.aaps.pump.apexcn.ApexCnDriverStatus
import app.aaps.pump.apexcn.ApexCnService
import app.aaps.pump.apexcn.interfaces.ApexCnDeviceInfo
import app.aaps.pump.apexcn.misc.ApexCnDeviceInfoImpl
import dagger.Binds
import dagger.Module
import dagger.android.ContributesAndroidInjector
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class ApexCnServicesModule {
    @Binds
    abstract fun contributesApexCnDeviceInfo(impl: ApexCnDeviceInfoImpl): ApexCnDeviceInfo

    @ContributesAndroidInjector
    abstract fun contributesApexCnDriverStatus(): ApexCnDriverStatus

    @ContributesAndroidInjector
    abstract fun contributesApexCnBluetooth(): ApexCnBluetooth

    @ContributesAndroidInjector
    abstract fun contributesApexCnService(): ApexCnService
}
