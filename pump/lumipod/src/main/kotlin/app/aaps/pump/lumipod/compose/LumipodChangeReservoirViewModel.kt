package app.aaps.pump.lumipod.compose

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.TE
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.R
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.database.EquilHistoryRecordDao
import app.aaps.pump.equil.database.ResolvedResult
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.LumipodPumpPlugin
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.command.CmdPrimingSet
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

enum class LumipodChangeReservoirStep {
    DETACH, ASSEMBLE, FILL, ATTACH, CONFIRM
}

sealed class LumipodChangeReservoirEvent {
    data object LaunchFill : LumipodChangeReservoirEvent()
    data object Finish : LumipodChangeReservoirEvent()
}

/**
 * Ported from Equil's CHANGE_INSULIN wizard (Detach/Assemble/Fill/Attach/Confirm - Equil's
 * SelectInsulin and SiteLocation steps are left out, Lumipod doesn't track either yet).
 *
 * Each step uses whatever Lumipod already has, verified, rather than a straight command port:
 * - DETACH sends [CmdPrimingSet] (SUBTYPE_REWINDING over PORT_CONTROL) - the same rewind command
 *   the working Fill flow already uses, not the separate, never-called, port-unconfirmed
 *   `CmdInsulinChange`.
 * - ASSEMBLE / ATTACH are purely instructional, matching Equil's own step content.
 * - FILL hands off to the existing, hardware-tuned [app.aaps.pump.lumipod.ui.fill.LumipodFillActivity]
 *   rather than reimplementing fill/air-removal in Compose - that activity already does the real
 *   work (LumipodFillSession/FillDropDetector) and is what the overview's own "Fill / Prime"
 *   button launches.
 * - CONFIRM does the AAPS-side bookkeeping Equil's wizard does on completion: CANNULA_CHANGE and
 *   INSULIN_CHANGE therapy events via [PumpSync], plus an [EquilHistoryRecord] entry so this shows
 *   up in the journal - this is the actual point of the dialog for Loop (cannula/insulin age).
 */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class LumipodChangeReservoirViewModel(
    private val rh: ResourceHelper,
    private val aapsLogger: AAPSLogger,
    private val preferences: Preferences,
    private val commandQueue: CommandQueue,
    private val equilManager: EquilManager,
    private val operationalState: LumipodOperationalState,
    private val plugin: LumipodPumpPlugin,
    private val pumpSync: PumpSync,
    private val equilHistoryRecordDao: EquilHistoryRecordDao
) : ViewModel() {

    private val _step = MutableStateFlow(LumipodChangeReservoirStep.DETACH)
    val step: StateFlow<LumipodChangeReservoirStep> = _step.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _events = MutableSharedFlow<LumipodChangeReservoirEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<LumipodChangeReservoirEvent> = _events

    fun startDetach() {
        _isLoading.value = true
        _errorMessage.value = null
        viewModelScope.launch {
            val r = commandQueue.customCommand(CmdPrimingSet(aapsLogger, preferences, equilManager, operationalState))
            _isLoading.value = false
            if (r.success) {
                _step.value = LumipodChangeReservoirStep.ASSEMBLE
            } else {
                aapsLogger.error(LTag.PUMPCOMM, "LumipodChangeReservoir: detach rewind failed: ${r.comment}")
                _errorMessage.value = rh.gs(R.string.equil_error)
            }
        }
    }

    fun onAssembleNext() {
        _step.value = LumipodChangeReservoirStep.FILL
        _events.tryEmit(LumipodChangeReservoirEvent.LaunchFill)
    }

    /** Called with the result of [app.aaps.pump.lumipod.ui.fill.LumipodFillActivity]. */
    fun onFillResult(completed: Boolean) {
        if (completed) {
            _step.value = LumipodChangeReservoirStep.ATTACH
        } else {
            // User backed out of fill - stay on ASSEMBLE so they can retry rather than silently
            // treating a cancelled fill as done.
            _step.value = LumipodChangeReservoirStep.ASSEMBLE
        }
    }

    fun onAttachNext() {
        _step.value = LumipodChangeReservoirStep.CONFIRM
    }

    fun confirmChange() {
        _isLoading.value = true
        viewModelScope.launch {
            val time = System.currentTimeMillis()
            val serial = plugin.serialNumber()
            pumpSync.insertTherapyEventIfNewWithTimestamp(
                timestamp = time,
                type = TE.Type.CANNULA_CHANGE,
                pumpType = PumpType.EQUIL,
                pumpSerial = serial
            )
            pumpSync.insertTherapyEventIfNewWithTimestamp(
                timestamp = time,
                type = TE.Type.INSULIN_CHANGE,
                pumpType = PumpType.EQUIL,
                pumpSerial = serial
            )
            val record = EquilHistoryRecord(
                id = time,
                type = EquilHistoryRecord.EventType.INSERT_CANNULA,
                timestamp = time,
                serialNumber = serial,
                resolvedAt = System.currentTimeMillis(),
                resolvedStatus = ResolvedResult.SUCCESS
            )
            kotlinx.coroutines.withContext(Dispatchers.IO) { equilHistoryRecordDao.insert(record) }
            equilManager.setLastDataTime(time)
            _isLoading.value = false
            _events.emit(LumipodChangeReservoirEvent.Finish)
        }
    }
}
