package app.aaps.core.interfaces.alerts

interface UserAlarmSoundFiles {

    suspend fun import(uri: String): ImportResult

    /** Human readable name of the picked document, for display only. Null where the platform cannot tell. */
    fun displayName(uri: String): String? = null
    fun exists(fileName: String): Boolean
    fun delete(fileName: String)
    fun cleanup(keep: Set<String>)

    /** Stored file name → base64 bytes, for the settings backup. */
    fun exportFiles(names: Set<String>): Map<String, String>

    /** Restore files from the settings backup. Never called on the alarm path. */
    fun restoreFromBackup(files: Map<String, String>)

    sealed interface ImportResult {

        data class Stored(val fileName: String) : ImportResult
        data class Rejected(val reason: Reason) : ImportResult
        data object NotSupported : ImportResult
    }

    enum class Reason { NOT_AUDIO, TOO_LONG, TOO_LARGE, UNREADABLE }
}
