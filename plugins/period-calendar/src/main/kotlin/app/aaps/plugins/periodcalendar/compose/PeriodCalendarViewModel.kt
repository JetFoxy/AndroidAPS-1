package app.aaps.plugins.periodcalendar.compose

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.plugins.periodcalendar.model.CyclePhase
import app.aaps.plugins.periodcalendar.services.CycleCounterService
import app.aaps.plugins.periodcalendar.services.CycleNotificationService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PeriodCalendarUiState(
    val currentCycleDay: Int = 0,
    val currentPhase: CyclePhase? = null,
    val phases: List<CyclePhase> = emptyList(),
    val notifyCycleStart: Boolean = false,
    val notifyPhaseChange: Boolean = false,
)

@HiltViewModel
class PeriodCalendarViewModel @Inject constructor(
    private val cycleCounterService: CycleCounterService,
    private val cycleNotificationService: CycleNotificationService,
    private val aapsLogger: AAPSLogger,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PeriodCalendarUiState())
    val uiState: StateFlow<PeriodCalendarUiState> = _uiState.asStateFlow()

    init {
        loadState()
    }

    private fun loadState() {
        _uiState.update {
            it.copy(
                currentCycleDay = cycleCounterService.getCurrentCycleDay(),
                currentPhase = cycleCounterService.getCurrentPhase(),
                phases = cycleCounterService.phases,
                notifyCycleStart = cycleNotificationService.notifyCycleStart,
                notifyPhaseChange = cycleNotificationService.notifyPhaseChange,
            )
        }
    }

    fun resetCycle() {
        cycleCounterService.resetCycle()
        loadState()
    }

    fun setCycleDay(day: Int) {
        cycleCounterService.setCycleDay(day)
        loadState()
    }

    fun clearHistory() {
        cycleCounterService.clearHistory()
        loadState()
    }

    fun savePhase(phase: CyclePhase, isNew: Boolean) {
        val phases = cycleCounterService.phases.toMutableList()
        if (isNew) {
            phases.add(phase)
            phases.sortBy { it.dayFrom }
        } else {
            val idx = phases.indexOfFirst { it.dayFrom == phase.dayFrom && it.label == phase.label }
            if (idx >= 0) {
                phases[idx] = phase
            }
        }
        cycleCounterService.phases = phases
        loadState()
    }

    fun deletePhase(index: Int) {
        val phases = cycleCounterService.phases.toMutableList()
        if (index in phases.indices) {
            phases.removeAt(index)
            cycleCounterService.phases = phases
        }
        loadState()
    }

    fun toggleNotifyCycleStart(value: Boolean) {
        cycleNotificationService.notifyCycleStart = value
        _uiState.update { it.copy(notifyCycleStart = value) }
    }

    fun toggleNotifyPhaseChange(value: Boolean) {
        cycleNotificationService.notifyPhaseChange = value
        _uiState.update { it.copy(notifyPhaseChange = value) }
    }
}
