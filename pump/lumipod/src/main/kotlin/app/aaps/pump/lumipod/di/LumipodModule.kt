package app.aaps.pump.lumipod.di

import dagger.Module

@Module(
    includes = [
        LumipodActivitiesModule::class
    ]
)
open class LumipodModule
