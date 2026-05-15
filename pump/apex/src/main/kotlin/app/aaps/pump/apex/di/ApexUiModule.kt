package app.aaps.pump.apex.di

import app.aaps.pump.apex.compose.ApexOverviewViewModel
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.scopes.ActivityScoped
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@Module
@InstallIn(SingletonComponent::class)
@Suppress("unused")
abstract class ApexUiModule
