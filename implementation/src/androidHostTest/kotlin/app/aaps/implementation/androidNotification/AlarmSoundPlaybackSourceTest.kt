package app.aaps.implementation.androidNotification

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import app.aaps.core.ui.R
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileDescriptor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmSoundPlaybackSourceTest {

    private class FakeTarget(var failFile: Boolean = false) : AlarmSoundMediaTarget {

        val calls = mutableListOf<String>()

        override fun setFile(path: String) {
            calls += "file"
            if (failFile) throw java.io.IOException("bad file")
        }

        override fun setDescriptor(fd: FileDescriptor, offset: Long, length: Long) {
            calls += "raw"
        }
    }

    private class FakeFiles(var present: Boolean = true) : UserAlarmSoundFiles {

        override suspend fun import(uri: String): UserAlarmSoundFiles.ImportResult = UserAlarmSoundFiles.ImportResult.NotSupported
        override fun exists(fileName: String): Boolean = present
        override fun delete(fileName: String) = Unit
        override fun cleanup(keep: Set<String>) = Unit
        override fun exportFiles(names: Set<String>): Map<String, String> = emptyMap()
        override fun restoreFromBackup(files: Map<String, String>) = Unit
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `a missing custom file uses the built-in source`() {
        val target = FakeTarget()
        val source = AlarmSoundPlaybackSource(context, FakeFiles(present = false), onError = { })

        val result = source.setSource(target, R.raw.alarm, "gone.m4a", forceBuiltIn = false)

        assertThat(result.usedCustom).isFalse()
        assertThat(result.ok).isTrue()
        assertThat(target.calls).containsExactly("raw")
    }

    @Test
    fun `a missing custom file is reported`() {
        val target = FakeTarget()
        var missing: String? = null
        val source = AlarmSoundPlaybackSource(context, FakeFiles(present = false), onError = { }, onMissing = { missing = it })

        source.setSource(target, R.raw.alarm, "gone.m4a", forceBuiltIn = false)

        assertThat(missing).isEqualTo("gone.m4a")
    }

    @Test
    fun `a custom source that fails falls back to the built-in one`() {
        val target = FakeTarget(failFile = true)
        val source = AlarmSoundPlaybackSource(context, FakeFiles(), onError = { })

        val result = source.setSource(target, R.raw.alarm, "broken.m4a", forceBuiltIn = false)

        assertThat(result.usedCustom).isFalse()
        assertThat(result.ok).isTrue()
        assertThat(target.calls).containsExactly("file", "raw")
    }

    @Test
    fun `a valid custom source is used alone`() {
        val target = FakeTarget()
        val source = AlarmSoundPlaybackSource(context, FakeFiles(), onError = { })

        val result = source.setSource(target, R.raw.alarm, "good.m4a", forceBuiltIn = false)

        assertThat(result.usedCustom).isTrue()
        assertThat(target.calls).containsExactly("file")
    }

    @Test
    fun `force built in ignores a present custom file`() {
        val target = FakeTarget()
        val source = AlarmSoundPlaybackSource(context, FakeFiles(), onError = { })

        source.setSource(target, R.raw.alarm, "good.m4a", forceBuiltIn = true)

        assertThat(target.calls).containsExactly("raw")
    }

    @Test
    fun `a stale error callback is ignored`() {
        assertThat(shouldRetryAfterError(isActivePlayer = false, hasOwner = true, usedCustom = true)).isFalse()
        assertThat(shouldRetryAfterError(isActivePlayer = true, hasOwner = false, usedCustom = true)).isFalse()
        assertThat(shouldRetryAfterError(isActivePlayer = true, hasOwner = true, usedCustom = false)).isFalse()
        assertThat(shouldRetryAfterError(isActivePlayer = true, hasOwner = true, usedCustom = true)).isTrue()
    }
}
