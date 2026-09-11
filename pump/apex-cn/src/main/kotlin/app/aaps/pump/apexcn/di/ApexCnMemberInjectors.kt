package app.aaps.pump.apexcn.di

import app.aaps.core.interfaces.di.FeatureMemberInjectors
import app.aaps.pump.apexcn.ApexCnService
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ClassKey
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoMap
import dev.zacsweers.metro.MembersInjector
import dev.zacsweers.metro.Provides

@ContributesTo(AppScope::class)
@BindingContainer
object ApexCnMemberInjectors {

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(ApexCnService::class)
    fun bindApexCnService(injector: MembersInjector<ApexCnService>): MembersInjector<*> = injector
}
