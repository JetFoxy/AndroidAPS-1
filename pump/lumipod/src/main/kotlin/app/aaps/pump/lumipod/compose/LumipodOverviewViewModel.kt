package app.aaps.pump.lumipod.compose

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.pump.ActionCategory
import app.aaps.core.ui.compose.pump.PumpAction
import app.aaps.core.ui.compose.pump.PumpCommunicationStatus
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.pump.tickerFlow
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.LumipodPumpPlugin
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import app.aaps.pump.lumipod.R
import app.aaps.core.ui.R as CoreUiR
import app.aaps.core.interfaces.R as CoreInterfacesR

/** Restores the two buttons the pre-Compose LumipodFragment had: pairing has no fill/prime step
 *  chained onto it, so both need their own entry point once a screen is reachable again. */
sealed class LumipodOverviewEvent {
    data object StartPair : LumipodOverviewEvent()
    data object StartFill : LumipodOverviewEvent()
    data object StartHistory : LumipodOverviewEvent()
    data object StartUnpair : LumipodOverviewEvent()
    data object StartChangeReservoir : LumipodOverviewEvent()
}

// Registers itself: @ViewModelKey infers the key from the class. No graph entry, and deliberately
// unscoped so each screen gets its own.
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class LumipodOverviewViewModel(
    private val rh: ResourceHelper,
    private val dateUtil: DateUtil,
    private val ch: ConcentrationHelper,
    private val plugin: LumipodPumpPlugin,
    private val equilManager: EquilManager,
    private val commandQueue: CommandQueue,
    rxBus: RxBus
) : ViewModel() {

    private val communicationStatus = PumpCommunicationStatus(rxBus, commandQueue, rh, viewModelScope)

    private val _events = MutableSharedFlow<LumipodOverviewEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<LumipodOverviewEvent> = _events

    private fun isPaired(): Boolean = !equilManager.equilState?.address.isNullOrEmpty()

    val uiState: StateFlow<PumpOverviewUiState> = combine(
        plugin.batteryLevel,
        plugin.reservoirLevel,
        plugin.lastDataTime,
        communicationStatus.refreshTrigger,
        tickerFlow(30_000L)
    ) { _, _, _, _, _ ->
        buildUiState()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), buildUiState())

    fun onRefreshClick() {
        viewModelScope.launch { commandQueue.readStatus("LumipodOverviewViewModel-manualRefresh") }
    }

    fun onConnectToggleClick() {
        // connect()/disconnect() are plain blocking calls (LumipodCommandOwner.runBlocking under
        // the hood) - must run off the main thread or the BLE round-trip freezes the UI (same
        // ANR class as LumipodUnpairViewModel.confirmUnpair(), see its comment).
        viewModelScope.launch(Dispatchers.IO) {
            if (plugin.isConnected() || plugin.isConnecting()) plugin.disconnect("LumipodOverviewViewModel-manualToggle")
            else plugin.connect("LumipodOverviewViewModel-manualToggle")
        }
    }

    fun onPairClick() {
        _events.tryEmit(LumipodOverviewEvent.StartPair)
    }

    fun onFillClick() {
        _events.tryEmit(LumipodOverviewEvent.StartFill)
    }

    fun onHistoryClick() {
        _events.tryEmit(LumipodOverviewEvent.StartHistory)
    }

    fun onUnpairClick() {
        _events.tryEmit(LumipodOverviewEvent.StartUnpair)
    }

    fun onChangeReservoirClick() {
        _events.tryEmit(LumipodOverviewEvent.StartChangeReservoir)
    }

    private fun buildUiState(): PumpOverviewUiState {
        val battery = plugin.batteryLevel.value
        val reservoir = plugin.reservoirLevel.value
        val lastDataTime = plugin.lastDataTime.value
        val lastBolusTime = plugin.lastBolusTime.value
        val lastBolusAmount = plugin.lastBolusAmount.value

        val connectionStatusText = when {
            plugin.isConnected()  -> rh.gs(CoreInterfacesR.string.connected)
            plugin.isConnecting() -> rh.gs(CoreUiR.string.connecting)
            else                  -> rh.gs(CoreUiR.string.disconnected)
        }

        val infoRows = buildList {
            add(PumpInfoRow(label = rh.gs(R.string.lumipod_connection_label), value = connectionStatusText))
            plugin.serialNumber().takeIf { it.isNotEmpty() }?.let {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.serial_number), value = it))
            }
            if (lastDataTime > 0) {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.last_connection_label), value = dateUtil.dateAndTimeAndSecondsString(lastDataTime)))
            }
            battery?.let {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.battery_label), value = "$it%"))
            }
            add(PumpInfoRow(label = rh.gs(CoreUiR.string.reservoir_label), value = ch.insulinAmountString(reservoir)))
            add(PumpInfoRow(label = rh.gs(CoreUiR.string.base_basal_rate_label), value = ch.basalRateString(plugin.baseBasalRate, isAbsolute = true, decimals = 2)))
            if (lastBolusTime != null && lastBolusAmount != null) {
                ch.insulinAmountAgoString(lastBolusAmount, lastBolusTime)?.let {
                    add(PumpInfoRow(label = rh.gs(CoreUiR.string.last_bolus_label), value = it))
                }
            }
        }

        val paired = isPaired()
        val managementActions = buildList {
            if (paired) {
                add(
                    PumpAction(
                        label = if (plugin.isConnected() || plugin.isConnecting()) rh.gs(R.string.lumipod_disconnect) else rh.gs(R.string.lumipod_connect),
                        icon = if (plugin.isConnected() || plugin.isConnecting()) Icons.Filled.BluetoothDisabled else Icons.Filled.Bluetooth,
                        category = ActionCategory.MANAGEMENT,
                        onClick = { onConnectToggleClick() }
                    )
                )
                add(
                    PumpAction(
                        label = rh.gs(R.string.lumipod_fill_prime),
                        icon = Icons.Filled.SwapHoriz,
                        category = ActionCategory.MANAGEMENT,
                        onClick = { onFillClick() }
                    )
                )
                add(
                    PumpAction(
                        label = rh.gs(R.string.lumipod_change_reservoir),
                        icon = Icons.Filled.SwapHoriz,
                        category = ActionCategory.MANAGEMENT,
                        onClick = { onChangeReservoirClick() }
                    )
                )
                add(
                    PumpAction(
                        label = rh.gs(R.string.lumipod_unpair),
                        icon = Icons.Filled.BluetoothDisabled,
                        category = ActionCategory.MANAGEMENT,
                        onClick = { onUnpairClick() }
                    )
                )
            } else {
                add(
                    PumpAction(
                        label = rh.gs(R.string.lumipod_pair),
                        icon = Icons.Filled.Bluetooth,
                        category = ActionCategory.MANAGEMENT,
                        onClick = { onPairClick() }
                    )
                )
            }
            add(
                PumpAction(
                    label = rh.gs(CoreUiR.string.history),
                    icon = Icons.Filled.History,
                    category = ActionCategory.MANAGEMENT,
                    onClick = { onHistoryClick() }
                )
            )
        }

        return PumpOverviewUiState(
            statusBanner = communicationStatus.statusBanner(),
            infoRows = infoRows,
            primaryActions = listOf(
                PumpAction(
                    label = rh.gs(CoreUiR.string.refresh),
                    icon = Icons.Filled.Refresh,
                    category = ActionCategory.PRIMARY,
                    onClick = { onRefreshClick() }
                )
            ),
            managementActions = managementActions,
            queueStatus = communicationStatus.queueStatus()
        )
    }
}
