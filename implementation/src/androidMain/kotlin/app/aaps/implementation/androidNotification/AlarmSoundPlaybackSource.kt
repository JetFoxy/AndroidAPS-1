package app.aaps.implementation.androidNotification

import android.content.Context
import androidx.annotation.RawRes
import app.aaps.core.interfaces.alerts.CustomAlarmSounds
import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import java.io.File
import java.io.FileDescriptor

internal interface AlarmSoundMediaTarget {

    fun setFile(path: String)
    fun setDescriptor(fd: FileDescriptor, offset: Long, length: Long)
}

internal data class AlarmSoundSourceResult(val usedCustom: Boolean, val ok: Boolean)

/**
 * Chooses the MediaPlayer source. A user file is preferred, but any failure here ends with the
 * built-in resource: a broken custom file must never make a medical alarm silent.
 */
internal class AlarmSoundPlaybackSource(
    private val context: Context,
    private val files: UserAlarmSoundFiles,
    private val onError: (Exception) -> Unit,
    private val onMissing: (String) -> Unit = {}
) {

    fun setSource(
        target: AlarmSoundMediaTarget,
        @RawRes soundRes: Int,
        customName: String?,
        forceBuiltIn: Boolean
    ): AlarmSoundSourceResult {
        val name = customName?.takeIf { !forceBuiltIn && files.exists(it) }
        if (!forceBuiltIn && customName != null && name == null) onMissing(customName)
        if (name != null) {
            val file = File(context.filesDir, "${CustomAlarmSounds.DIR}/$name")
            try {
                target.setFile(file.path)
                return AlarmSoundSourceResult(usedCustom = true, ok = true)
            } catch (e: Exception) {
                onError(e)
            }
        }
        val afd = context.resources.openRawResourceFd(soundRes)
        if (afd == null) {
            onError(IllegalStateException("unable to open raw resource $soundRes"))
            return AlarmSoundSourceResult(usedCustom = false, ok = false)
        }
        return try {
            target.setDescriptor(afd.fileDescriptor, afd.startOffset, afd.length)
            AlarmSoundSourceResult(usedCustom = false, ok = true)
        } catch (e: Exception) {
            onError(e)
            AlarmSoundSourceResult(usedCustom = false, ok = false)
        } finally {
            afd.close()
        }
    }
}

/** An error from a player that is no longer current must not start a new alarm. */
internal fun shouldRetryAfterError(isActivePlayer: Boolean, hasOwner: Boolean, usedCustom: Boolean): Boolean =
    isActivePlayer && hasOwner && usedCustom
