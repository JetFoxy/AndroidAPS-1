package app.aaps.ui.compose.overview.statusLights

import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged.Status
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

internal class StatusLightTriggersTest {

    @Test
    fun `connection progress ticks never refresh`() = runTest {
        val ticks = flowOf(
            EventPumpStatusChanged(Status.CONNECTING),
            EventPumpStatusChanged(Status.HANDSHAKING),
            EventPumpStatusChanged(Status.WAITING_FOR_DISCONNECTION)
        )

        assertThat(ticks.statusLightRefreshes().toList()).isEmpty()
    }

    @Test
    fun `a burst of real changes refreshes once`() = runTest {
        val burst = flow {
            repeat(5) { emit(EventPumpStatusChanged(Status.PERFORMING)); delay(200) }
            emit(EventPumpStatusChanged(Status.DISCONNECTED))
        }

        assertThat(burst.statusLightRefreshes().toList()).hasSize(1)
    }

    @Test
    fun `changes further apart than the debounce refresh separately`() = runTest {
        val apart = flow {
            emit(EventPumpStatusChanged(Status.DISCONNECTED))
            delay(5_000)
            emit(EventPumpStatusChanged(Status.DISCONNECTED))
        }

        assertThat(apart.statusLightRefreshes().toList()).hasSize(2)
    }
}
