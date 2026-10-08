package app.aaps.pump.apex.compose

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.time.T
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.interfaces.rx.events.EventQueueChanged
import app.aaps.pump.apex.events.EventApexPumpDataChanged
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.pump.ActionCategory
import app.aaps.core.ui.compose.pump.PumpAction
import app.aaps.core.ui.compose.pump.PumpCommunicationStatus
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.pump.tickerFlow
import app.aaps.pump.apex.ApexDriverStatus
import app.aaps.pump.apex.ApexDataFreshness
import app.aaps.pump.apex.connectivity.commands.device.GetValue
import app.aaps.pump.apex.ApexPump
import app.aaps.pump.apex.R
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import dev.zacsweers.metro.Inject
import app.aaps.core.ui.R as CoreUiR

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
class ApexOverviewViewModel @Inject constructor(
    private val aapsLogger: AAPSLogger,
    private val rh: ResourceHelper,
    rxBus: RxBus,
    private val commandQueue: CommandQueue,
    private val dateUtil: DateUtil,
    private val apexPump: ApexPump,
    private val apexStatus: ApexDriverStatus,
    private val freshness: ApexDataFreshness,
    private val activePlugin: ActivePlugin,
    private val ch: ConcentrationHelper,
    private val uel: UserEntryLogger,
    private val preferences: Preferences,
    private val context: Context
) : ViewModel() {

    private val rxTrigger = MutableStateFlow(0L)

    private val communicationStatus = PumpCommunicationStatus(rxBus, commandQueue, rh, viewModelScope)

    init {
        // viewModelScope dies with the view model like the CompositeDisposable did. UNDISPATCHED
        // because RxBus has no replay, so a scheduled collector could miss an event sent before it
        // starts.
        rxBus.toFlow(EventInitializationChanged::class)
            .collectResilient(viewModelScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) { rxTrigger.value = System.currentTimeMillis() }
        rxBus.toFlow(EventPumpStatusChanged::class)
            .collectResilient(viewModelScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) { rxTrigger.value = System.currentTimeMillis() }
        rxBus.toFlow(EventApexPumpDataChanged::class)
            .collectResilient(viewModelScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) { rxTrigger.value = System.currentTimeMillis() }
        rxBus.toFlow(EventQueueChanged::class)
            .collectResilient(viewModelScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) { rxTrigger.value = System.currentTimeMillis() }

        tickerFlow(15_000L)
            .onEach { rxTrigger.value = System.currentTimeMillis() }
            .launchIn(viewModelScope)
    }

    // ponytail: these flows are pure change notifications — buildUiState() reads the values it
    // needs straight off apexPump. Previously they were combine()d into a Tuple5 and threaded
    // through as five parameters that the builder then largely ignored.
    val uiState: StateFlow<PumpOverviewUiState> = merge(
        apexPump.batteryLevelFlow,
        apexPump.reservoirLevelFlow,
        apexPump.basalRateFlow,
        apexPump.lastBolusTimeFlow,
        apexPump.lastBolusAmountFlow,
        rxTrigger
    ).conflate()
        .map { buildUiState() }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), buildUiState())

    fun onRefreshClick() {
        viewModelScope.launch {
            commandQueue.readStatus("ApexViewModel-manualRefresh")
        }
    }

    fun onCancelBolusClick() {
        uel.log(Action.CANCEL_BOLUS, Sources.Pump)
        viewModelScope.launch {
            commandQueue.cancelAllBoluses(null)
        }
    }

    private fun buildUiState(): PumpOverviewUiState {
        val battery = apexPump.batteryLevelFlow.value
        val reservoir = apexPump.reservoirLevelFlow.value
        val status = apexPump.status
        val statusBanner = communicationStatus.statusBanner()
        val queueStatus = communicationStatus.queueStatus()

        val connectionStatusText = when {
            activePlugin.activePump.isConnected() -> rh.gs(R.string.overview_connection_status_connected)
            activePlugin.activePump.isConnecting() -> rh.gs(R.string.overview_connection_status_connecting)
            else -> rh.gs(R.string.overview_connection_status_disconnected)
        }

        val lastConnection = status?.let {
            val agoMinutes = ((System.currentTimeMillis() - it.dateTime.millis) / 60_000).toInt()
            dateUtil.timeString(it.dateTime.millis) + " (" + rh.gs(app.aaps.core.interfaces.R.string.minago, agoMinutes) + ")"
        } ?: ""

        val lastBolus = apexPump.lastBolus?.let { bolus ->
            ch.insulinAmountAgoString(
                PumpInsulin(bolus.standardPerformed * 0.025),
                bolus.dateTime.millis
            )
        }

        val tempBasalText = status?.getTBR(rh) ?: ""
        val baseBasalRate = status?.getBasal(rh) ?: ""
        val batteryText = battery?.let { "${it}%" }
        val reservoirText = if (reservoir > 0.0) ch.insulinAmountString(PumpInsulin(reservoir)) else null

        val firmwareText = apexPump.firmwareVersion?.toString()

        val batteryLevel = when {
            battery == null -> StatusLevel.UNSPECIFIED
            battery <= 26 -> StatusLevel.CRITICAL
            battery <= 51 -> StatusLevel.WARNING
            else -> StatusLevel.NORMAL
        }

        val reservoirLevel = when {
            ch.fromPump(PumpInsulin(reservoir)) <= 20.0 -> StatusLevel.CRITICAL
            ch.fromPump(PumpInsulin(reservoir)) <= 50.0 -> StatusLevel.WARNING
            else -> StatusLevel.NORMAL
        }

        val hideSerial = preferences.get(ApexBooleanKey.HideSerial)
        val isBolusing = apexPump.inProgressBolus != null

        val infoRows = buildList {
            if (!hideSerial) {
                apexPump.serialNumber.takeIf { it.isNotEmpty() }?.let {
                    add(PumpInfoRow(label = rh.gs(CoreUiR.string.serial_number), value = it))
                }
            }

            add(PumpInfoRow(label = rh.gs(R.string.apex_connection_label), value = connectionStatusText))

            status?.let {
                add(PumpInfoRow(label = rh.gs(R.string.status_pump_status), value = it.getPumpStatus(rh)))
            }

            batteryText?.let {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.battery_label), value = it, level = batteryLevel))
            }

            reservoirText?.let {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.reservoir_label), value = it, level = reservoirLevel))
            }

            freshness.get(GetValue.Value.Fill)
                ?.takeIf { it.availability == ApexDataFreshness.Availability.Polled }
                ?.let { health ->
                    val age = health.ageMs(System.currentTimeMillis())
                    add(
                        PumpInfoRow(
                            label = rh.gs(R.string.overview_fill_history_label),
                            value = if (age == null) {
                                rh.gs(R.string.overview_fill_history_never, health.totalFailures)
                            } else {
                                dateUtil.niceTimeScalar(age, rh) + " " + rh.gs(R.string.ago)
                            },
                            level = when {
                                age == null -> StatusLevel.WARNING
                                age >= ApexDataFreshness.FILL_STALE_CRIT_MS -> StatusLevel.CRITICAL
                                age >= ApexDataFreshness.FILL_STALE_WARN_MS -> StatusLevel.WARNING
                                else -> StatusLevel.NORMAL
                            },
                        )
                    )
                }

            if (tempBasalText.isNotEmpty() && tempBasalText != "-") {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.tempbasal_label), value = tempBasalText))
            }

            if (baseBasalRate.isNotEmpty() && baseBasalRate != "-") {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.base_basal_rate_label), value = baseBasalRate))
            }

            lastBolus?.let {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.last_bolus_label), value = it))
            }

            firmwareText?.let {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.firmware), value = it))
            }

            if (lastConnection.isNotEmpty()) {
                add(PumpInfoRow(label = rh.gs(R.string.apex_last_update_label), value = lastConnection))
            }
        }

        val primaryActions = buildList {
            add(
                PumpAction(
                    label = rh.gs(CoreUiR.string.refresh),
                    icon = Icons.Filled.Refresh,
                    category = ActionCategory.PRIMARY,
                    onClick = { onRefreshClick() }
                )
            )
            if (isBolusing) {
                add(
                    PumpAction(
                        label = rh.gs(R.string.uel_cancel_bolus),
                        icon = Icons.Filled.Cancel,
                        category = ActionCategory.PRIMARY,
                        onClick = { onCancelBolusClick() }
                    )
                )
            }
        }

        val managementActions = emptyList<PumpAction>()

        return PumpOverviewUiState(
            statusBanner = statusBanner,
            infoRows = infoRows,
            primaryActions = primaryActions,
            managementActions = managementActions,
            queueStatus = queueStatus
        )
    }
}
