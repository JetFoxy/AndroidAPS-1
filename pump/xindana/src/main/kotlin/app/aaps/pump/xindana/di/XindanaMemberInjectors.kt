package app.aaps.pump.xindana.di

import app.aaps.core.interfaces.di.FeatureMemberInjectors
import app.aaps.pump.xindana.XindanaService
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ClassKey
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoMap
import dev.zacsweers.metro.MembersInjector
import dev.zacsweers.metro.Provides

@ContributesTo(AppScope::class)
@BindingContainer
object XindanaMemberInjectors {

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(XindanaService::class)
    fun bindXindanaService(injector: MembersInjector<XindanaService>): MembersInjector<*> = injector
}
