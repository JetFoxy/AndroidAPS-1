package app.aaps.implementation.alerts

import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

class CustomAlarmSoundsImplTest : TestBase() {

    @Mock lateinit var preferences: Preferences

    private var stored = ""

    @BeforeEach
    fun setUp() {
        whenever(preferences.get(StringKey.AlarmCustomSounds)).thenAnswer { stored }
        whenever(preferences.put(eq(StringKey.AlarmCustomSounds), any<String>())).thenAnswer { stored = it.getArgument<String>(1); Unit }
    }

    private fun sut() = CustomAlarmSoundsImpl(aapsLogger, preferences)

    @Test
    fun `stores and reads a file name for an alarm`() {
        val store = sut()

        store.set(NotificationId.PUMP_ERROR, "abc.m4a")

        assertThat(store.fileNameFor(NotificationId.PUMP_ERROR)).isEqualTo("abc.m4a")
        assertThat(stored).isEqualTo("""{"PUMP_ERROR":"abc.m4a"}""")
    }

    @Test
    fun `null and blank remove the choice`() {
        val store = sut()
        store.set(NotificationId.PUMP_ERROR, "abc.m4a")

        store.set(NotificationId.PUMP_ERROR, null)

        assertThat(store.fileNameFor(NotificationId.PUMP_ERROR)).isNull()
        assertThat(stored).isEmpty()
        store.set(NotificationId.BOLUS_DELIVERY_FAILED, "xyz.mp3")
        store.set(NotificationId.BOLUS_DELIVERY_FAILED, "")
        assertThat(store.fileNameFor(NotificationId.BOLUS_DELIVERY_FAILED)).isNull()
    }

    @Test
    fun `unparsable value is treated as no choice`() {
        stored = "{not json"

        assertThat(sut().fileNameFor(NotificationId.PUMP_ERROR)).isNull()
    }

    @Test
    fun `unknown id in stored value is ignored`() {
        stored = """{"NO_SUCH_ALARM":"x.m4a","PUMP_ERROR":"ok.m4a"}"""

        val store = sut()

        assertThat(store.fileNameFor(NotificationId.NS_URGENT_ALARM)).isNull()
        assertThat(store.fileNameFor(NotificationId.PUMP_ERROR)).isEqualTo("ok.m4a")
        assertThat(store.referencedFiles()).containsExactly("ok.m4a")
    }

    @Test
    fun `referenced files and reference counts`() {
        val store = sut()
        store.set(NotificationId.PUMP_ERROR, "shared.m4a")
        store.set(NotificationId.BOLUS_DELIVERY_FAILED, "shared.m4a")
        store.set(NotificationId.NS_ALARM, "ns.mp3")

        assertThat(store.referencedFiles()).containsExactly("shared.m4a", "ns.mp3")
        assertThat(store.referenceCount("shared.m4a")).isEqualTo(2)
        assertThat(store.referenceCount("ns.mp3")).isEqualTo(1)
    }
}
