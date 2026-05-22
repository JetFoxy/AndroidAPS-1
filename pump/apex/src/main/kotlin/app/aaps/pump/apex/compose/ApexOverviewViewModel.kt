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
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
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
import app.aaps.pump.apex.ApexPump
import app.aaps.pump.apex.R
import app.aaps.pump.apex.utils.keys.ApexBooleanKey
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import app.aaps.core.ui.R as CoreUiR

@HiltViewModel
@Stable
class ApexOverviewViewModel @Inject constructor(
    private val aapsLogger: AAPSLogger,
    private val rh: ResourceHelper,
    rxBus: RxBus,
    aapsSchedulers: AapsSchedulers,
    private val commandQueue: CommandQueue,
    private val dateUtil: DateUtil,
    private val apexPump: ApexPump,
    private val apexStatus: ApexDriverStatus,
    private val activePlugin: ActivePlugin,
    private val ch: ConcentrationHelper,
    private val uel: UserEntryLogger,
    private val preferences: Preferences,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val disposable = CompositeDisposable()

    private val rxTrigger = MutableStateFlow(0L)

    private val communicationStatus = PumpCommunicationStatus(rxBus, commandQueue, context, viewModelScope)

    init {
        for (clazz in listOf(
            EventInitializationChanged::class.java,
            EventPumpStatusChanged::class.java,
            EventApexPumpDataChanged::class.java,
            EventQueueChanged::class.java,
        )) {
            disposable += rxBus
                .toObservable(clazz)
                .observeOn(aapsSchedulers.io)
                .subscribe({ rxTrigger.value = System.currentTimeMillis() }, { aapsLogger.error(LTag.PUMP, "Error", it) })
        }

        tickerFlow(15_000L)
            .onEach { rxTrigger.value = System.currentTimeMillis() }
            .launchIn(viewModelScope)
    }

    private val pumpStateFlow = combine(
        apexPump.batteryLevelFlow,
        apexPump.reservoirLevelFlow,
        apexPump.basalRateFlow,
        apexPump.lastBolusTimeFlow,
        apexPump.lastBolusAmountFlow
    ) { battery, reservoir, basal, lastBolusTime, lastBolusAmount ->
        Tuple5(battery, reservoir, basal, lastBolusTime, lastBolusAmount)
    }

    val uiState: StateFlow<PumpOverviewUiState> = combine(
        pumpStateFlow,
        rxTrigger
    ) { pumpState, _ ->
        buildUiState(
            pumpState.a,
            pumpState.b,
            pumpState.c,
            pumpState.d,
            pumpState.e
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), buildInitialState())

    private data class Tuple5<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)

    override fun onCleared() {
        super.onCleared()
        disposable.clear()
    }

    fun onRefreshClick() {
        GlobalScope.launch {
            commandQueue.readStatus("ApexViewModel-manualRefresh")
        }
    }

    fun onCancelBolusClick() {
        uel.log(Action.CANCEL_BOLUS, Sources.Pump)
        GlobalScope.launch {
            commandQueue.cancelAllBoluses(null)
        }
    }

    private fun buildInitialState(): PumpOverviewUiState = buildUiState(
        apexPump.batteryLevelFlow.value,
        apexPump.reservoirLevelFlow.value,
        apexPump.basalRateFlow.value,
        apexPump.lastBolusTimeFlow.value,
        apexPump.lastBolusAmountFlow.value
    )

    private fun buildUiState(
        battery: Int?,
        reservoir: Double,
        basal: Double,
        lastBolusTime: Long?,
        lastBolusAmount: Double?
    ): PumpOverviewUiState {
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

            add(PumpInfoRow(label = "Connection", value = connectionStatusText))

            status?.let {
                add(PumpInfoRow(label = "Pump Status", value = it.getPumpStatus(rh)))
            }

            batteryText?.let {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.battery_label), value = it, level = batteryLevel))
            }

            reservoirText?.let {
                add(PumpInfoRow(label = rh.gs(CoreUiR.string.reservoir_label), value = it, level = reservoirLevel))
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
                add(PumpInfoRow(label = "Last Update", value = lastConnection))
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
                        label = "Cancel Bolus",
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
