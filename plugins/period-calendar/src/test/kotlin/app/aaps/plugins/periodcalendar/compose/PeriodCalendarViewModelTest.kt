package app.aaps.plugins.periodcalendar.compose

import app.aaps.plugins.periodcalendar.model.CyclePhase
import app.aaps.plugins.periodcalendar.services.CycleCounterService
import app.aaps.plugins.periodcalendar.services.CycleDayStatsService
import app.aaps.plugins.periodcalendar.services.CycleNotificationService
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class PeriodCalendarViewModelTest : TestBase() {

    @Mock lateinit var cycleCounterService: CycleCounterService
    @Mock lateinit var cycleNotificationService: CycleNotificationService
    @Mock lateinit var cycleDayStatsService: CycleDayStatsService

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        whenever(cycleCounterService.getCurrentCycleDay()).thenReturn(0)
        whenever(cycleCounterService.getCurrentPhase()).thenReturn(null)
        whenever(cycleCounterService.phases).thenReturn(
            listOf(
                CyclePhase(1, 5, "ME"),
                CyclePhase(6, 10, "FO"),
            ),
        )
        whenever(cycleNotificationService.notifyCycleStart).thenReturn(false)
        whenever(cycleNotificationService.notifyPhaseChange).thenReturn(false)
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = PeriodCalendarViewModel(cycleCounterService, cycleNotificationService, cycleDayStatsService)

    @Test
    fun savePhase_replacesEditedPhaseAtIndexAndResorts() {
        val edited = CyclePhase(11, 13, "OV")
        val viewModel = viewModel()

        viewModel.savePhase(edited, editIndex = 0)

        val captor = argumentCaptor<List<CyclePhase>>()
        verify(cycleCounterService).phases = captor.capture()
        assertThat(captor.firstValue).containsExactly(
            CyclePhase(6, 10, "FO"),
            CyclePhase(11, 13, "OV"),
        ).inOrder()
    }

    @Test
    fun `loadStats loads the aggregated statistics once`() = runBlocking {
        val stats = CycleDayStatsService.AggregatedCycleStats(emptyList(), 0)
        whenever(cycleDayStatsService.getAggregatedStats()).thenReturn(stats)
        val viewModel = viewModel()

        viewModel.loadStats()
        viewModel.loadStats()

        val state = viewModel.uiState.first { !it.statsLoading && it.stats != null }
        assertThat(state.stats).isSameInstanceAs(stats)
        verify(cycleDayStatsService).getAggregatedStats()
    }

    @Test
    fun `setStatsMode changes the plotted metric without reloading`() = runBlocking {
        val stats = CycleDayStatsService.AggregatedCycleStats(emptyList(), 0)
        whenever(cycleDayStatsService.getAggregatedStats()).thenReturn(stats)
        val viewModel = viewModel()

        viewModel.setStatsMode(CycleDayStatsMode.ISF)

        assertThat(viewModel.uiState.value.statsMode).isEqualTo(CycleDayStatsMode.ISF)
        verify(cycleDayStatsService, org.mockito.kotlin.never()).getAggregatedStats()
    }
}
