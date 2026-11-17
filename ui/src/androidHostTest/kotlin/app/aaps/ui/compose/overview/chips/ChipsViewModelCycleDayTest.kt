package app.aaps.ui.compose.overview.chips

import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.overview.SensitivityOverview
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.periodcalendar.PeriodCalendar
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.keys.interfaces.Preferences
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * The cycle day is shown on the overview only while the Period Calendar plugin is enabled.
 *
 * It comes from the plugin, through [PeriodCalendar.getCycleDayText], so this is the one piece of
 * the chip the plugin cannot provide on its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChipsViewModelCycleDayTest {

    private val activePlugin = mock<ActivePlugin>()

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = ChipsViewModel(
        cache = mock<OverviewDataCache>(),
        iobCobCalculator = mock<IobCobCalculator>(),
        loop = mock<Loop>(),
        config = mock<Config>(),
        persistenceLayer = mock<PersistenceLayer>(),
        sensitivityOverview = mock<SensitivityOverview>(),
        rh = mock<TextResolver>(),
        decimalFormatter = mock<DecimalFormatter>(),
        rxBus = mock<RxBus>(),
        activePlugin = activePlugin,
        preferences = mock<Preferences>()
    )

    @Test
    fun `cycle day text comes from an enabled period calendar plugin`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val plugin = mock<PluginBase>(extraInterfaces = arrayOf(PeriodCalendar::class))
        whenever(plugin.isEnabled()).thenReturn(true)
        whenever((plugin as PeriodCalendar).getCycleDayText()).thenReturn("14ME")
        whenever(activePlugin.getSpecificPluginsListByInterface(PeriodCalendar::class)).thenReturn(arrayListOf(plugin))

        val sut = viewModel()
        val job = launch { sut.cycleDayText.collect {} }
        runCurrent()

        assertThat(sut.cycleDayText.value).isEqualTo("14ME")
        job.cancel()
    }

    @Test
    fun `cycle day text is empty when the plugin is disabled`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val plugin = mock<PluginBase>(extraInterfaces = arrayOf(PeriodCalendar::class))
        whenever(plugin.isEnabled()).thenReturn(false)
        whenever(activePlugin.getSpecificPluginsListByInterface(PeriodCalendar::class)).thenReturn(arrayListOf(plugin))

        val sut = viewModel()
        val job = launch { sut.cycleDayText.collect {} }
        runCurrent()

        assertThat(sut.cycleDayText.value).isEmpty()
        job.cancel()
    }
}
