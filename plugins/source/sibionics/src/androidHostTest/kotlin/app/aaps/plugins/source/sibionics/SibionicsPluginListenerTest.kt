package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.keys.interfaces.TextRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsPluginListenerTest {

    private class FakeNotifications : NotificationManager {
        val posted = mutableListOf<Pair<NotificationId, String>>()
        val dismissed = mutableListOf<NotificationId>()
        override val notifications: StateFlow<List<AapsNotification>> =
            MutableStateFlow(emptyList())

        override fun cleanUp() = Unit

        override fun post(
            id: NotificationId,
            text: String,
            level: NotificationLevel,
            validMinutes: Int,
            sound: AlarmSound?,
            actions: List<NotificationAction>,
            validityCheck: (() -> Boolean)?,
        ): NotificationHandle {
            posted += id to text
            return NotificationHandle(posted.size)
        }

        override fun post(
            id: NotificationId,
            text: String,
            level: NotificationLevel,
            date: Long,
            validTo: Long,
            sound: AlarmSound?,
            actions: List<NotificationAction>,
            validityCheck: (() -> Boolean)?,
        ): NotificationHandle = post(id, text, level, 0, sound, actions, validityCheck)

        override fun post(
            id: NotificationId,
            textRef: TextRef,
            level: NotificationLevel,
            validMinutes: Int,
            date: Long,
            validTo: Long,
            sound: AlarmSound?,
            actions: List<NotificationAction>,
            validityCheck: (() -> Boolean)?,
        ): NotificationHandle = post(id, textRef.toString(), level, validMinutes, sound, actions, validityCheck)

        override fun dismiss(id: NotificationId) {
            dismissed += id
        }

        override fun dismiss(handle: NotificationHandle) = Unit

        override fun muteAllAlarms() = Unit
    }

    private val notifications = FakeNotifications()
    private val delivered = mutableListOf<List<SibionicsBleManager.EmittedReading>>()

    private fun listener() = SibionicsPluginListener(
        notifications = notifications,
        signalLostText = "signal lost",
        log = {},
        onValues = { delivered += it },
        onBatteryLevel = {},
    )

    @Test
    fun readingsDismissTheSignalLostNotification() {
        val l = listener()
        l.onDisconnected()
        assertTrue(l.sensorError)

        l.onReadings(listOf(SibionicsBleManager.EmittedReading(1_700_000_000L, 123.4f, 98.7f, 34f, 0f, 2, true)))

        assertEquals(listOf(NotificationId.SIBIONICS_SENSOR_ERROR, NotificationId.SIBIONICS_SIGNAL_LOST), notifications.dismissed)
        assertEquals(1, delivered.size)
        assertFalse(l.sensorError)
    }

    @Test
    fun disconnectPostsSignalLostWithTheConfiguredText() {
        listener().onDisconnected()
        assertEquals(listOf(NotificationId.SIBIONICS_SIGNAL_LOST to "signal lost"), notifications.posted)
    }

    @Test
    fun errorPostsSensorErrorWithTheMessage() {
        listener().onError("write rejected")
        assertEquals(listOf(NotificationId.SIBIONICS_SENSOR_ERROR to "write rejected"), notifications.posted)
    }
}
