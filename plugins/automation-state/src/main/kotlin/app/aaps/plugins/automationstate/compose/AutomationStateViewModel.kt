package app.aaps.plugins.automationstate.compose

import androidx.lifecycle.ViewModel
import app.aaps.plugins.automationstate.services.AutomationStateService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

data class AutomationStateUiState(
    val states: List<Pair<String, String>> = emptyList(),
    val stateValues: Map<String, List<String>> = emptyMap()
)

@HiltViewModel
class AutomationStateViewModel @Inject constructor(
    private val automationStateService: AutomationStateService
) : ViewModel() {

    private val _uiState = MutableStateFlow(AutomationStateUiState())
    val uiState: StateFlow<AutomationStateUiState> = _uiState.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        val states = automationStateService.getAllStates()
        val values = states.associate { (name, _) -> name to automationStateService.getStateValues(name) }
        _uiState.update { it.copy(states = states, stateValues = values) }
    }

    fun setState(name: String, value: String) {
        try {
            automationStateService.setState(name, value)
            reload()
        } catch (_: Exception) {}
    }

    fun setStateValues(name: String, values: List<String>) {
        if (values.isEmpty()) return
        automationStateService.setStateValues(name, values)
        // Set first value as current if not yet initialized
        if (automationStateService.getState(name).isEmpty()) {
            try { automationStateService.setState(name, values.first()) } catch (_: Exception) {}
        }
        reload()
    }

    fun deleteState(name: String) {
        automationStateService.deleteState(name)
        reload()
    }
}
