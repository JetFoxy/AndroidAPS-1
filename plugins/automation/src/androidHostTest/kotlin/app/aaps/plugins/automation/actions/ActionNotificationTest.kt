package app.aaps.plugins.automation.actions

import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.AlarmSoundPlayer
import app.aaps.core.interfaces.notifications.NotificationLevel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ActionNotificationTest : ActionsTestBase() {

    private val userAlarmSoundFiles: UserAlarmSoundFiles = mock()
    private val alarmSoundPlayer: AlarmSoundPlayer = mock()

    private fun sut() = ActionNotification(
        aapsLogger, text, { pumpEnactResultProvider() }, rxBus, notificationManager, persistenceLayer, dateUtil, userAlarmSoundFiles, alarmSoundPlayer
    )

    @Test
    fun `without a sound the notification stays a silent automation message`() = runBlocking {
        val action = sut()
        action.text.value = "hello"

        action.doAction()

        verify(notificationManager).post(
            eq(NotificationId.AUTOMATION_MESSAGE), eq("hello"), eq(NotificationLevel.IMPORTANT), eq(0), isNull(), any(), isNull()
        )
    }

    @Test
    fun `the built-in alarm sound makes it an urgent notification`() = runBlocking {
        val action = sut()
        action.text.value = "hello"
        action.sound = ActionNotification.SOUND_ALARM

        action.doAction()

        verify(notificationManager).postWithCustomSound(
            eq(NotificationId.AUTOMATION_MESSAGE), eq("hello"), eq(NotificationLevel.URGENT), eq(0),
            eq(AlarmSound.ALARM), isNull(), any(), isNull()
        )
    }

    @Test
    fun `a stored file is passed as the custom sound`() = runBlocking {
        val action = sut()
        action.text.value = "hello"
        action.sound = "mine.m4a"

        action.doAction()

        verify(notificationManager).postWithCustomSound(
            eq(NotificationId.AUTOMATION_MESSAGE), eq("hello"), eq(NotificationLevel.URGENT), eq(0),
            eq(AlarmSound.ALARM), eq("mine.m4a"), any(), isNull()
        )
    }

    @Test
    fun `a picked file becomes the action's sound`() = runBlocking {
        whenever(userAlarmSoundFiles.import("content://picked"))
            .thenReturn(UserAlarmSoundFiles.ImportResult.Stored("new.m4a"))
        val action = sut()

        whenever(userAlarmSoundFiles.displayName("content://picked")).thenReturn("My sound.m4a")

        action.importSound("content://picked")

        assertThat(action.sound).isEqualTo("new.m4a")
        assertThat(action.soundLabel).isEqualTo("My sound.m4a")
    }

    @Test
    fun `a rejected pick leaves the sound alone`() = runBlocking {
        whenever(userAlarmSoundFiles.import("content://picked"))
            .thenReturn(UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.NOT_AUDIO))
        val action = actionWithSound("old.m4a")

        action.importSound("content://picked")

        assertThat(action.sound).isEqualTo("old.m4a")
    }

    private fun actionWithSound(sound: String) = sut().also { it.sound = sound }

    @Test
    fun `playing the choice previews the stored file`() {
        val action = sut()
        action.sound = "mine.m4a"

        action.playSound()

        verify(alarmSoundPlayer).play(
            eq(AlarmSound.ALARM), eq(AlarmSoundPlayer.OWNER_PREVIEW), eq(0L), eq("mine.m4a")
        )
    }

    @Test
    fun `playing the built-in choice previews the built-in sound`() {
        val action = sut()
        action.sound = ActionNotification.SOUND_ALARM

        action.playSound()

        verify(alarmSoundPlayer).play(eq(AlarmSound.ALARM), eq(AlarmSoundPlayer.OWNER_PREVIEW), eq(0L), isNull())
    }

    @Test
    fun `no preview while an alarm is sounding`() {
        val action = sut()
        action.sound = "mine.m4a"
        whenever(alarmSoundPlayer.isSounding()).thenReturn(true)

        action.playSound()

        verify(alarmSoundPlayer, org.mockito.kotlin.never()).play(any(), any(), any(), any())
    }

    @Test
    fun `stop ends the preview`() {
        sut().stopSound()

        verify(alarmSoundPlayer).stop(AlarmSoundPlayer.OWNER_PREVIEW)
    }

    @Test
    fun `the sound survives the JSON round trip`() {
        val action = sut()
        action.text.value = "hello"
        action.sound = "mine.m4a"
        action.soundLabel = "My sound.m4a"

        val restored = sut()
        restored.apply(action)

        assertThat(restored.sound).isEqualTo("mine.m4a")
        assertThat(restored.soundLabel).isEqualTo("My sound.m4a")
        assertThat(restored.text.value).isEqualTo("hello")
    }

    @Test
    fun `an older action JSON without a sound loads as silent`() {
        val action = sut()

        action.fromJSON("""{"text":"hello"}""")

        assertThat(action.sound).isEqualTo(ActionNotification.SOUND_NONE)
    }
}
