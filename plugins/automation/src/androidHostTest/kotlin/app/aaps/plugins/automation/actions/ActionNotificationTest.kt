package app.aaps.plugins.automation.actions

import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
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

    private fun sut() = ActionNotification(
        aapsLogger, text, { pumpEnactResultProvider() }, rxBus, notificationManager, persistenceLayer, dateUtil, userAlarmSoundFiles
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

        action.importSound("content://picked")

        assertThat(action.sound).isEqualTo("new.m4a")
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
    fun `the sound survives the JSON round trip`() {
        val action = sut()
        action.text.value = "hello"
        action.sound = "mine.m4a"

        val restored = sut()
        restored.apply(action)

        assertThat(restored.sound).isEqualTo("mine.m4a")
        assertThat(restored.text.value).isEqualTo("hello")
    }

    @Test
    fun `an older action JSON without a sound loads as silent`() {
        val action = sut()

        action.fromJSON("""{"text":"hello"}""")

        assertThat(action.sound).isEqualTo(ActionNotification.SOUND_NONE)
    }
}
