package app.aaps.implementation.androidNotification

import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.ui.UiInteraction
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The two actions on the background alarm notification.
 *
 * `handle` is called directly rather than `onReceive`: the latter asks the Metro graph for the
 * receiver's fields, which a unit test does not have. The scheduling is the part worth pinning -
 * "Mute 5 min" has to bring the alarm back even if the process is gone by then, so it goes through
 * [AlarmManager] and is read back here the way the OS would deliver it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmMuteReceiverTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val uiInteraction: UiInteraction = mock()
    private lateinit var sut: AlarmMuteReceiver

    private val alarmManager: AlarmManager
        get() = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    @Before
    fun setUp() {
        whenever(uiInteraction.mainActivity).thenReturn(Activity::class)
        sut = AlarmMuteReceiver().also {
            it.uiInteraction = uiInteraction
            it.aapsLogger = mock<AAPSLogger>()
        }
    }

    private fun muteIntent() = Intent(context, AlarmMuteReceiver::class.java)

    private fun mute5MinIntent() = Intent(context, AlarmMuteReceiver::class.java).apply {
        putExtra(AlarmMuteReceiver.EXTRA_SNOOZE_MINUTES, AlarmMuteReceiver.SNOOZE_MINUTES)
        putExtra(AlarmMuteReceiver.EXTRA_STATUS, "pump error")
        putExtra(AlarmMuteReceiver.EXTRA_TITLE, "AAPS")
        putExtra(AlarmMuteReceiver.EXTRA_SOUND, AlarmSound.ALARM.name)
    }

    @Test
    fun `mute stops the alarm and schedules nothing`() {
        sut.handle(context, muteIntent())

        verify(uiInteraction).stopAlarm("Notification mute action")
        assertThat(shadowOf(alarmManager).scheduledAlarms).isEmpty()
    }

    @Test
    fun `mute 5 min stops the alarm and schedules it to come back`() {
        sut.handle(context, mute5MinIntent())

        verify(uiInteraction).stopAlarm("Notification mute action")
        assertThat(shadowOf(alarmManager).scheduledAlarms).hasSize(1)
    }

    @Test
    fun `the scheduled broadcast re-posts the same alarm`() {
        sut.handle(context, mute5MinIntent())

        val scheduled = requireNotNull(shadowOf(alarmManager).nextScheduledAlarm)
        sut.handle(context, shadowOf(scheduled.operation).savedIntent)

        verify(uiInteraction).runAlarm(status = "pump error", title = "AAPS", sound = AlarmSound.ALARM)
    }
}
