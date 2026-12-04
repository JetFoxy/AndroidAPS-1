package app.aaps.pump.lumipod.compose

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.equil.R
import app.aaps.pump.lumipod.LumipodPumpPlugin
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LumipodUnpairStep {
    DETACH, CONFIRM
}

sealed class LumipodUnpairEvent {
    data object Finish : LumipodUnpairEvent()
}

/**
 * Two-step unpair dialog ported from Equil's UnpairDetach/UnpairConfirm steps.
 *
 * Equil's detach step also sends a low-level "insulin change" command before confirming
 * ([app.aaps.pump.equil.compose.EquilWizardViewModel.startUnpairDetach] -> `CmdInsulinChange`).
 * Lumipod has a same-named [app.aaps.pump.lumipod.manager.command.CmdInsulinChange] class, but
 * it has zero call sites anywhere in the driver and its own kdoc says "Port is unknown, keep the
 * base fallback until an official capture confirms it" - it has never been exercised against a
 * real pump. Sending it here would be worse than not having this dialog at all, so the detach
 * step is purely instructional (matches what the user does physically) and only the confirm step
 * talks to the pump, via [LumipodPumpPlugin.forceDisconnectAndUnpair] - the one unpair path in
 * this driver that already mirrors the official app end to end.
 */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class LumipodUnpairViewModel(
    private val rh: ResourceHelper,
    private val plugin: LumipodPumpPlugin
) : ViewModel() {

    private val _step = MutableStateFlow(LumipodUnpairStep.DETACH)
    val step: StateFlow<LumipodUnpairStep> = _step.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _unpairResultMessage = MutableStateFlow<String?>(null)
    val unpairResultMessage: StateFlow<String?> = _unpairResultMessage.asStateFlow()

    private val _serialNumberDisplay = MutableStateFlow(plugin.serialNumber())
    val serialNumberDisplay: StateFlow<String> = _serialNumberDisplay.asStateFlow()

    private val _events = MutableSharedFlow<LumipodUnpairEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<LumipodUnpairEvent> = _events

    fun startDetach() {
        _step.value = LumipodUnpairStep.CONFIRM
    }

    fun confirmUnpair() {
        _isLoading.value = true
        _errorMessage.value = null
        viewModelScope.launch {
            // forceDisconnectAndUnpair() is a plain blocking call (LumipodCommandOwner.runBlocking
            // under the hood) - it must never run on viewModelScope's default Main dispatcher, or
            // the BLE round-trip freezes the UI thread for its duration (this is what produced the
            // "waited 5001ms for MotionEvent" ANR).
            val message = try {
                val released = withContext(Dispatchers.IO) { plugin.forceDisconnectAndUnpair() }
                if (released) rh.gs(R.string.equil_device_unpaired) else rh.gs(app.aaps.pump.lumipod.R.string.lumipod_unpair_not_released)
            } catch (e: Exception) {
                rh.gs(R.string.equil_removed_anyway)
            }
            _isLoading.value = false
            _serialNumberDisplay.value = ""
            _unpairResultMessage.value = message
        }
    }

    fun dismissUnpairResult() {
        _unpairResultMessage.value = null
        _events.tryEmit(LumipodUnpairEvent.Finish)
    }
}
