package app.aaps.ui.compose.overview.statusLights

import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged.Status
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlin.time.Duration.Companion.seconds

/**
 * CommandExecutor sends these as progress ticks, up to 10 a second while handshaking. None of them
 * changes what the status lights show (ages, reservoir, battery), so they never refresh them.
 * Filtering them is also what makes the debounce work: CONNECTING ticks come about a second apart,
 * and a one second debounce alone would fire on each of them.
 */
private val progressTicks = setOf(Status.CONNECTING, Status.HANDSHAKING, Status.WAITING_FOR_DISCONNECTION)

private val statusLightDebounce = 1.seconds

/** One refresh per burst of pump status events that can change the status lights (#5246). */
@OptIn(FlowPreview::class)
internal fun Flow<EventPumpStatusChanged>.statusLightRefreshes(): Flow<Unit> =
    filter { it.status !in progressTicks }
        .map { }
        .debounce(statusLightDebounce)
