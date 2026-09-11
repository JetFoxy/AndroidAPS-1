package app.aaps.pump.lumipod.di

import app.aaps.core.interfaces.di.FeatureMemberInjectors
import app.aaps.pump.lumipod.LumipodFragment
import app.aaps.pump.lumipod.ui.fill.LumipodFillActivity
import app.aaps.pump.lumipod.ui.fill.LumipodFillFragment
import app.aaps.pump.lumipod.ui.pair.LumipodPairActivity
import app.aaps.pump.lumipod.ui.pair.LumipodPairFragment
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ClassKey
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoMap
import dev.zacsweers.metro.MembersInjector
import dev.zacsweers.metro.Provides

@ContributesTo(AppScope::class)
@BindingContainer
object LumipodMemberInjectors {

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(LumipodFragment::class)
    fun bindLumipodFragment(injector: MembersInjector<LumipodFragment>): MembersInjector<*> = injector

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(LumipodPairActivity::class)
    fun bindLumipodPairActivity(injector: MembersInjector<LumipodPairActivity>): MembersInjector<*> = injector

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(LumipodPairFragment::class)
    fun bindLumipodPairFragment(injector: MembersInjector<LumipodPairFragment>): MembersInjector<*> = injector

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(LumipodFillActivity::class)
    fun bindLumipodFillActivity(injector: MembersInjector<LumipodFillActivity>): MembersInjector<*> = injector

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(LumipodFillFragment::class)
    fun bindLumipodFillFragment(injector: MembersInjector<LumipodFillFragment>): MembersInjector<*> = injector
}
