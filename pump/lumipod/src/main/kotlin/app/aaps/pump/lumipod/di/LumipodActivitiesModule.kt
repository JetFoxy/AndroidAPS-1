package app.aaps.pump.lumipod.di

import app.aaps.pump.lumipod.LumipodFragment
import app.aaps.pump.lumipod.ui.pair.LumipodPairActivity
import app.aaps.pump.lumipod.ui.pair.LumipodPairFragment
import dagger.Module
import dagger.android.ContributesAndroidInjector

@Module
@Suppress("unused")
abstract class LumipodActivitiesModule {

    @ContributesAndroidInjector abstract fun contributesLumipodFragment(): LumipodFragment
    @ContributesAndroidInjector abstract fun contributesLumipodPairActivity(): LumipodPairActivity
    @ContributesAndroidInjector abstract fun contributesLumipodPairFragment(): LumipodPairFragment
}
