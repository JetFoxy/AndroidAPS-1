package app.aaps.plugins.periodcalendar.di

import app.aaps.plugins.periodcalendar.PeriodCalendarPlugin
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class PeriodCalendarModule {
    @Binds
    abstract fun bindPeriodCalendarPlugin(plugin: PeriodCalendarPlugin): app.aaps.core.interfaces.periodcalendar.PeriodCalendar
}
