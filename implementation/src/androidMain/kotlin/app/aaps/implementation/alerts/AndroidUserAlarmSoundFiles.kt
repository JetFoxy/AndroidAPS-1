package app.aaps.implementation.alerts

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.aaps.core.interfaces.alerts.CustomAlarmSounds
import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles.ImportResult
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.io.encoding.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

fun interface SoundFileProbe {

    /** Duration in ms, or -1 if the file has no audio track or cannot be read. */
    fun durationMs(file: File): Long
}

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class AndroidSoundFileProbe : SoundFileProbe {

    override fun durationMs(file: File): Long {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            val hasAudio = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            val duration = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1L
            if (hasAudio) duration else -1L
        } catch (_: Exception) {
            -1L
        } finally {
            retriever.release()
        }
    }
}

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class AndroidUserAlarmSoundFiles(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
    private val probe: SoundFileProbe
) : UserAlarmSoundFiles {

    companion object {

        private const val MAX_FILE_BYTES = 8 * 1024 * 1024
        private const val MAX_BACKUP_BYTES = 8 * 1024 * 1024
        private val SAFE_NAME = Regex("[A-Za-z0-9._-]+")
        private val EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "wav")

        fun supportedExtension(name: String?): String? =
            name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it in EXTENSIONS }
    }

    private fun dir(): File = File(context.filesDir, CustomAlarmSounds.DIR).apply { mkdirs() }

    private fun fileOf(name: String): File? {
        if (!SAFE_NAME.matches(name) || ".." in name) return null
        return File(dir(), name)
    }

    override suspend fun import(uri: String): ImportResult = withContext(Dispatchers.IO) {
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return@withContext UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.UNREADABLE)
        val documentName = runCatching<String?> { displayName(parsed) }.getOrNull() ?: parsed.lastPathSegment
        val extension = supportedExtension(documentName)
            ?: return@withContext UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.NOT_AUDIO).also {
                aapsLogger.warn(LTag.CORE, "Alarm sound $documentName has no supported audio extension")
            }
        val temp = File(dir(), ".incoming-${UUID.randomUUID()}")
        try {
            val input = context.contentResolver.openInputStream(parsed)
                ?: return@withContext UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.UNREADABLE)
            var count = 0L
            input.use { stream ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        count += read
                        if (count > MAX_FILE_BYTES) return@withContext UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.TOO_LARGE)
                        out.write(buffer, 0, read)
                    }
                }
            }
            store(temp, extension).also { result ->
                if (result is UserAlarmSoundFiles.ImportResult.Rejected) {
                    aapsLogger.warn(LTag.CORE, "Alarm sound $documentName was rejected: ${result.reason}")
                }
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.CORE, "Cannot import alarm sound $documentName", e)
            UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.UNREADABLE)
        } finally {
            temp.delete()
        }
    }

    internal fun store(temp: File, extension: String): UserAlarmSoundFiles.ImportResult {
        if (!temp.exists()) return UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.UNREADABLE)
        if (temp.length() > MAX_FILE_BYTES) {
            temp.delete()
            return UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.TOO_LARGE)
        }
        val durationMs = probe.durationMs(temp)
        if (durationMs <= 0) {
            temp.delete()
            return UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.NOT_AUDIO)
        }
        if (durationMs > CustomAlarmSounds.MAX_SECONDS * 1_000L) {
            temp.delete()
            return UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.TOO_LONG)
        }
        val fileName = "${UUID.randomUUID()}.$extension"
        return if (temp.renameTo(File(dir(), fileName))) UserAlarmSoundFiles.ImportResult.Stored(fileName)
        else {
            temp.delete()
            UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.UNREADABLE)
        }
    }

    private fun displayName(uri: Uri): String? {
        val cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null) ?: return null
        return cursor.use {
            val column = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && it.moveToFirst()) it.getString(column) else null
        }
    }

    override fun displayName(uri: String): String? =
        runCatching { Uri.parse(uri) }.getOrNull()?.let { runCatching { displayName(it) }.getOrNull() }

    override fun exists(fileName: String): Boolean = fileOf(fileName)?.isFile == true

    override fun delete(fileName: String) {
        fileOf(fileName)?.delete()
    }

    override fun cleanup(keep: Set<String>) {
        dir().listFiles()?.forEach { file ->
            if (file.isFile && file.name !in keep) file.delete()
        }
    }

    override fun exportFiles(names: Set<String>): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var total = 0
        for (name in names) {
            val file = fileOf(name) ?: continue
            val bytes = try {
                if (!file.isFile) continue else file.readBytes()
            } catch (e: Exception) {
                aapsLogger.error(LTag.CORE, "Cannot read alarm sound $name for backup", e)
                continue
            }
            if (bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) {
                aapsLogger.warn(LTag.CORE, "Alarm sound $name is too large for the backup, skipped")
                continue
            }
            if (total + bytes.size > MAX_BACKUP_BYTES) {
                aapsLogger.warn(LTag.CORE, "Alarm sound backup is full, $name skipped")
                continue
            }
            total += bytes.size
            result[name] = Base64.Default.encode(bytes)
        }
        return result
    }

    override fun restoreFromBackup(files: Map<String, String>) {
        for ((name, encoded) in files) {
            val file = fileOf(name) ?: continue
            try {
                val bytes = Base64.Default.decode(encoded)
                if (bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) {
                    aapsLogger.warn(LTag.CORE, "Alarm sound $name from the backup has an unexpected size, skipped")
                } else {
                    file.writeBytes(bytes)
                }
            } catch (e: Exception) {
                aapsLogger.error(LTag.CORE, "Cannot restore alarm sound $name from backup", e)
            }
        }
    }
}
