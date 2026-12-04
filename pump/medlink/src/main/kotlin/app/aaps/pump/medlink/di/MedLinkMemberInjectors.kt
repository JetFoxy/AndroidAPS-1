package app.aaps.pump.medlink.di

import app.aaps.core.interfaces.di.FeatureMemberInjectors
import app.aaps.pump.medlink.MedLinkService
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ClassKey
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoMap
import dev.zacsweers.metro.MembersInjector
import dev.zacsweers.metro.Provides

@ContributesTo(AppScope::class)
@BindingContainer
object MedLinkMemberInjectors {

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(MedLinkService::class)
    fun bindMedLinkService(injector: MembersInjector<MedLinkService>): MembersInjector<*> = injector
}
