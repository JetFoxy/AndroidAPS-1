package app.aaps.implementation.androidNotification

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.AlarmSoundPlayer
import app.aaps.core.interfaces.notifications.NotificationHolder
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.IconsProvider
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.interfaces.Preferences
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
 * "Mute" from the lock-screen notification has to actually stop the alarm, not just remove the
 * notification, and the notification has to offer the same two choices the activity does.
 *
 * The looping audio is started by [AlarmNotificationManager.postFullScreenAlarm] as
 * [AlarmSoundPlayer.OWNER_FULLSCREEN] and is not part of the system tray, so `cancel()` on the
 * notification leaves it playing. This pins the stop that the pre-Metro `NotificationManagerImpl`
 * did and the `CommonNotificationManager` port dropped, plus the two actions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmNotificationManagerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val alarmSoundPlayer: AlarmSoundPlayer = mock()
    private val uiInteraction: UiInteraction = mock()
    private val rh: ResourceHelper = mock()

    private lateinit var sut: AlarmNotificationManager

    @Before
    fun setUp() {
        whenever(uiInteraction.mainActivity).thenReturn(Activity::class)
        whenever(uiInteraction.errorHelperActivity).thenReturn(Activity::class)
        whenever(rh.gs(app.aaps.core.ui.R.string.mute)).thenReturn("Mute")
        whenever(rh.gs(app.aaps.core.ui.R.string.mute5min)).thenReturn("Mute 5 min")
        sut = AlarmNotificationManager(
            context = context,
            aapsLogger = mock<AAPSLogger>(),
            preferences = mock<Preferences>(),
            iconsProvider = mock<IconsProvider>(),
            uiInteractionProvider = { uiInteraction },
            notificationHolderProvider = { mock<NotificationHolder>() },
            alarmSoundPlayer = alarmSoundPlayer,
            rh = rh
        )
    }

    @Test
    fun `cancelAlarm stops the looping full-screen audio, not only the notification`() {
        sut.cancelAlarm()

        verify(alarmSoundPlayer).stop(AlarmSoundPlayer.OWNER_FULLSCREEN)
    }

    @Test
    fun `the full-screen notification offers mute and mute 5 min`() {
        sut.postFullScreenAlarm(status = "status", title = "title", sound = AlarmSound.ALARM)

        val notification = shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .getNotification(AlarmNotificationManager.NOTIFICATION_ID_FULL_SCREEN)

        assertThat(notification.actions.map { it.title.toString() }).containsExactly("Mute", "Mute 5 min").inOrder()
    }
}
