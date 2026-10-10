package app.aaps.ui.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.view.Display
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

internal class WidgetScreenGateTest {

    private val context: Context = mock()
    private val displayManager: DisplayManager = mock()
    private val display: Display = mock()
    private lateinit var sut: WidgetScreenGate

    @BeforeEach
    fun setUp() {
        whenever(context.getSystemService(DisplayManager::class.java)).thenReturn(displayManager)
        whenever(displayManager.displays).thenReturn(arrayOf(display))
        sut = WidgetScreenGate(context)
    }

    private fun screen(state: Int) = whenever(display.state).thenReturn(state)

    @Test
    fun `with a display on the update runs`() {
        screen(Display.STATE_ON)

        assertThat(sut.admit("WorkFlow") {}).isTrue()
        verify(context, never()).registerReceiver(anyOrNull(), anyOrNull<IntentFilter>(), any<Int>())
    }

    @Test
    fun `with every display off the update is deferred and the receiver registered once`() {
        screen(Display.STATE_OFF)

        assertThat(sut.admit("WorkFlow") {}).isFalse()
        assertThat(sut.admit("ScheduleEveryMin") {}).isFalse()
        verify(context, times(1)).registerReceiver(anyOrNull(), anyOrNull<IntentFilter>(), any<Int>())
    }

    @Test
    fun `the configure screen always updates`() {
        screen(Display.STATE_OFF)

        assertThat(sut.admit(WidgetScreenGate.WIDGET_CONFIGURE) {}).isTrue()
    }

    @Test
    fun `screen-on replays deferred updates once`() {
        screen(Display.STATE_OFF)
        var replays = 0
        sut.admit("WorkFlow") { replays++ }
        sut.admit("ScheduleEveryMin") { replays++ }
        val receiver = argumentCaptor<BroadcastReceiver>()
        verify(context).registerReceiver(receiver.capture(), anyOrNull<IntentFilter>(), any<Int>())

        receiver.firstValue.onReceive(context, mock<Intent>())
        receiver.firstValue.onReceive(context, mock<Intent>())

        assertThat(replays).isEqualTo(1)
    }
}
