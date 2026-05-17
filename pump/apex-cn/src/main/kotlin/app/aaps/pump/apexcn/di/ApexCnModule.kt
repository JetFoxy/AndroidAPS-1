package app.aaps.pump.apexcn.di

import dagger.Module

@Module(includes = [
	ApexCnUiModule::class,
	ApexCnServicesModule::class,
])
open class ApexCnModule
