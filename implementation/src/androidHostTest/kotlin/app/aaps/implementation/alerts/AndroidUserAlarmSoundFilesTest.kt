package app.aaps.implementation.alerts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import app.aaps.core.interfaces.logging.AAPSLogger
import com.google.common.truth.Truth.assertThat
import kotlin.io.encoding.Base64
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidUserAlarmSoundFilesTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var probeDurationMs = 1_000L
    private val probe = SoundFileProbe { probeDurationMs }
    private lateinit var sut: AndroidUserAlarmSoundFiles

    @Before
    fun setUp() {
        sut = AndroidUserAlarmSoundFiles(context, mock<AAPSLogger>(), probe)
    }

    private fun dir() = java.io.File(context.filesDir, "alarm_sounds")

    private fun tempFile(): java.io.File =
        java.io.File(dir().apply { mkdirs() }, "incoming.tmp").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

    @Test
    fun `supported extensions`() {
        assertThat(AndroidUserAlarmSoundFiles.supportedExtension("a.MP3")).isEqualTo("mp3")
        assertThat(AndroidUserAlarmSoundFiles.supportedExtension("a.m4a")).isEqualTo("m4a")
        assertThat(AndroidUserAlarmSoundFiles.supportedExtension("a.aac")).isEqualTo("aac")
        assertThat(AndroidUserAlarmSoundFiles.supportedExtension("a.ogg")).isEqualTo("ogg")
        assertThat(AndroidUserAlarmSoundFiles.supportedExtension("a.wav")).isEqualTo("wav")
        assertThat(AndroidUserAlarmSoundFiles.supportedExtension("a.exe")).isNull()
    }

    @Test
    fun `a valid file is stored under a generated name`() {
        val result = sut.store(tempFile(), "m4a")

        assertThat(result is UserAlarmSoundFiles.ImportResult.Stored).isTrue()
        val name = (result as UserAlarmSoundFiles.ImportResult.Stored).fileName
        assertThat(name).endsWith(".m4a")
        assertThat(sut.exists(name)).isTrue()
    }

    @Test
    fun `a large valid wav can be imported`() {
        val temp = java.io.File(dir().apply { mkdirs() }, "big.tmp").apply { writeBytes(ByteArray(3 * 1024 * 1024)) }

        val result = sut.store(temp, "wav")

        assertThat(result is UserAlarmSoundFiles.ImportResult.Stored).isTrue()
    }

    @Test
    fun `a large imported file is included in the backup`() {
        val temp = java.io.File(dir().apply { mkdirs() }, "big.tmp").apply { writeBytes(ByteArray(3 * 1024 * 1024)) }
        val stored = sut.store(temp, "wav") as UserAlarmSoundFiles.ImportResult.Stored

        val exported = sut.exportFiles(setOf(stored.fileName))

        assertThat(exported.keys).containsExactly(stored.fileName)
    }

    @Test
    fun `a file over the import limit is rejected as too large`() {
        val temp = java.io.File(dir().apply { mkdirs() }, "huge.tmp").apply { writeBytes(ByteArray(9 * 1024 * 1024)) }

        assertThat(sut.store(temp, "wav")).isEqualTo(
            UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.TOO_LARGE)
        )
    }

    @Test
    fun `a file without an audio track is rejected`() {
        probeDurationMs = -1
        val temp = tempFile()

        assertThat(sut.store(temp, "m4a")).isEqualTo(
            UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.NOT_AUDIO)
        )
        assertThat(temp.exists()).isFalse()
        assertThat(dir().listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `a file longer than the limit is rejected`() {
        probeDurationMs = 61_000L

        assertThat(sut.store(tempFile(), "mp3")).isEqualTo(
            UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.TOO_LONG)
        )
        assertThat(dir().listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `cleanup keeps only referenced files`() {
        dir().mkdirs()
        val keep = java.io.File(dir(), "keep.m4a").apply { writeBytes(byteArrayOf(1)) }
        val drop = java.io.File(dir(), "drop.m4a").apply { writeBytes(byteArrayOf(2)) }

        sut.cleanup(setOf("keep.m4a"))

        assertThat(keep.exists()).isTrue()
        assertThat(drop.exists()).isFalse()
    }

    @Test
    fun `delete removes the file`() {
        val result = sut.store(tempFile(), "mp3")
        val name = (result as UserAlarmSoundFiles.ImportResult.Stored).fileName

        sut.delete(name)

        assertThat(sut.exists(name)).isFalse()
    }

    @Test
    fun `names with a path are never touched`() {
        assertThat(sut.exists("../secrets.txt")).isFalse()
        assertThat(sut.exportFiles(setOf("../secrets.txt"))).isEmpty()
        sut.delete("../secrets.txt")
        sut.restoreFromBackup(mapOf("../secrets.txt" to Base64.Default.encode(byteArrayOf(1))))
        assertThat(java.io.File(context.filesDir, "secrets.txt").exists()).isFalse()
    }

    @Test
    fun `exported files survive a backup round trip`() {
        val stored = sut.store(tempFile(), "m4a") as UserAlarmSoundFiles.ImportResult.Stored
        val exported = sut.exportFiles(setOf(stored.fileName))

        assertThat(exported.keys).containsExactly(stored.fileName)
        sut.delete(stored.fileName)
        assertThat(sut.exists(stored.fileName)).isFalse()

        sut.restoreFromBackup(exported)

        assertThat(sut.exists(stored.fileName)).isTrue()
    }
}
