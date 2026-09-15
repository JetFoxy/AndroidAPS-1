package app.aaps.implementation.androidNotification

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.AlarmSoundPlayer
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.IconsProvider
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.interfaces.Preferences
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "Mute" from the lock-screen notification has to actually stop the alarm, not just remove the
 * notification.
 *
 * The looping audio is started by [postFullScreenAlarm][AlarmNotificationManager.postFullScreenAlarm]
 * as [AlarmSoundPlayer.OWNER_FULLSCREEN] and is not part of the system tray, so `cancel()` on the
 * notification leaves it playing. This pins the stop that the pre-Metro `NotificationManagerImpl`
 * did and the `CommonNotificationManager` port dropped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmNotificationManagerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val alarmSoundPlayer: AlarmSoundPlayer = mock()

    private lateinit var sut: AlarmNotificationManager

    @Before
    fun setUp() {
        sut = AlarmNotificationManager(
            context = context,
            aapsLogger = mock<AAPSLogger>(),
            preferences = mock<Preferences>(),
            iconsProvider = mock<IconsProvider>(),
            uiInteractionProvider = { mock<UiInteraction>() },
            alarmSoundPlayer = alarmSoundPlayer,
            rh = mock<ResourceHelper>()
        )
    }

    @Test
    fun `cancelAlarm stops the looping full-screen audio, not only the notification`() {
        sut.cancelAlarm()

        verify(alarmSoundPlayer).stop(AlarmSoundPlayer.OWNER_FULLSCREEN)
    }
}
