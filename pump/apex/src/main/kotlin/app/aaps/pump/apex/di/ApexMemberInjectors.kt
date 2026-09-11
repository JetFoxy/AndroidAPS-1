package app.aaps.pump.apex.di

import app.aaps.core.interfaces.di.FeatureMemberInjectors
import app.aaps.pump.apex.ApexService
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ClassKey
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoMap
import dev.zacsweers.metro.MembersInjector
import dev.zacsweers.metro.Provides

/**
 * Metro's answer to the Dagger `ApexServicesModule` `@ContributesAndroidInjector` entries.
 * `MetroService` looks the concrete class up here in `onCreate`, via the `@ClassKey` map the
 * application's member-injector reach reaches. Only `ApexService` is framework-constructed; the rest
 * of the module's singletons are constructor-injected and need no entry here.
 */
@ContributesTo(AppScope::class)
@BindingContainer
object ApexMemberInjectors {

    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(ApexService::class)
    fun bindApexService(injector: MembersInjector<ApexService>): MembersInjector<*> = injector
}
