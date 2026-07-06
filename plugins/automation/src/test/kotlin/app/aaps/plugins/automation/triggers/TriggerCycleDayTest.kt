package app.aaps.plugins.automation.triggers

import app.aaps.core.interfaces.periodcalendar.PeriodCalendar
import app.aaps.core.interfaces.plugin.PluginBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class TriggerCycleDayTest : TriggerTestBase() {

    private lateinit var periodCalendarPlugin: PluginBase
    private lateinit var periodCalendar: PeriodCalendar

    @BeforeEach
    fun setUp() {
        periodCalendarPlugin = mock(extraInterfaces = arrayOf(PeriodCalendar::class))
        periodCalendar = periodCalendarPlugin as PeriodCalendar
        whenever(periodCalendarPlugin.isEnabled()).thenReturn(true)
        whenever(activePlugin.getSpecificPluginsListByInterface(PeriodCalendar::class.java)).thenReturn(arrayListOf(periodCalendarPlugin))
    }

    @Test
    fun shouldRun_usesPeriodCalendarCurrentDay() = runTest {
        whenever(periodCalendar.getCurrentCycleDay()).thenReturn(7)
        val trigger = TriggerCycleDay(injector)
        trigger.day.value = 7

        assertThat(trigger.shouldRun()).isTrue()
    }

    @Test
    fun shouldRun_falseWhenCycleNotStarted() = runTest {
        whenever(periodCalendar.getCurrentCycleDay()).thenReturn(0)
        val trigger = TriggerCycleDay(injector)
        trigger.day.value = 1

        assertThat(trigger.shouldRun()).isFalse()
    }
}
