package app.aaps.plugins.automation.triggers

import app.aaps.core.interfaces.periodcalendar.PeriodCalendar
import app.aaps.core.interfaces.plugin.PluginBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class TriggerCyclePhaseTest : TriggerTestBase() {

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
    fun shouldRun_usesPeriodCalendarCurrentPhaseLabel() = runTest {
        whenever(periodCalendar.getCurrentPhaseLabel()).thenReturn("OV")
        val trigger = TriggerCyclePhase(injector)
        trigger.phaseLabel.value = "OV"

        assertThat(trigger.shouldRun()).isTrue()
    }

    @Test
    fun phaseLabels_readConfiguredLabelsFromPeriodCalendar() {
        whenever(periodCalendar.getPhaseLabels()).thenReturn(listOf("ME", "OV"))

        assertThat(TriggerCyclePhase(injector).phaseLabels).containsExactly("ME", "OV").inOrder()
    }
}
