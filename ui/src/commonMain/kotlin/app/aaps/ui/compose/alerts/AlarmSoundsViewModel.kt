package app.aaps.ui.compose.alerts

import androidx.lifecycle.ViewModel
import app.aaps.core.interfaces.alerts.CustomAlarmSounds
import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.AlarmSoundPlayer
import app.aaps.core.interfaces.notifications.NotificationCategory
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class AlarmSoundsViewModel(
    private val customSounds: CustomAlarmSounds,
    private val userAlarmSoundFiles: UserAlarmSoundFiles,
    private val alarmSoundPlayer: AlarmSoundPlayer
) : ViewModel() {

    data class Row(
        val id: NotificationId,
        val category: NotificationCategory,
        val label: String,
        val fileName: String?,
        val fileExists: Boolean
    )

    data class UiState(
        val rows: List<Row> = emptyList(),
        val pickerTarget: NotificationId? = null,
        val previewing: NotificationId? = null,
        val note: Note? = null
    )

    enum class Note { NOT_AUDIO, TOO_LONG, UNREADABLE, NOT_SUPPORTED, STORED }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    fun onOpen() {
        userAlarmSoundFiles.cleanup(customSounds.referencedFiles())
        refresh()
    }

    fun onChoose(id: NotificationId) = _uiState.update { it.copy(pickerTarget = id, note = null) }

    fun onPickerDismissed() = _uiState.update { it.copy(pickerTarget = null) }

    suspend fun pick(id: NotificationId, uri: String) {
        val note = when (val result = userAlarmSoundFiles.import(uri)) {
            is UserAlarmSoundFiles.ImportResult.Stored -> {
                customSounds.set(id, result.fileName)
                Note.STORED
            }

            is UserAlarmSoundFiles.ImportResult.Rejected -> when (result.reason) {
                UserAlarmSoundFiles.Reason.NOT_AUDIO -> Note.NOT_AUDIO
                UserAlarmSoundFiles.Reason.TOO_LONG -> Note.TOO_LONG
                UserAlarmSoundFiles.Reason.UNREADABLE -> Note.UNREADABLE
            }

            UserAlarmSoundFiles.ImportResult.NotSupported -> Note.NOT_SUPPORTED
        }
        _uiState.update { it.copy(pickerTarget = null, note = note) }
        refresh()
    }

    fun onReset(id: NotificationId) {
        customSounds.set(id, null)
        refresh()
    }

    fun onNoteShown() = _uiState.update { it.copy(note = null) }

    fun onTest(id: NotificationId) {
        if (_uiState.value.previewing != null) alarmSoundPlayer.stop(AlarmSoundPlayer.OWNER_PREVIEW)
        val row = _uiState.value.rows.firstOrNull { it.id == id }
        alarmSoundPlayer.play(
            sound = AlarmSound.ALARM,
            ownerTag = AlarmSoundPlayer.OWNER_PREVIEW,
            customSound = row?.fileName?.takeIf { row.fileExists }
        )
        _uiState.update { it.copy(previewing = id) }
    }

    fun onStopPreview() {
        alarmSoundPlayer.stop(AlarmSoundPlayer.OWNER_PREVIEW)
        _uiState.update { it.copy(previewing = null) }
    }

    override fun onCleared() {
        if (_uiState.value.previewing != null) alarmSoundPlayer.stop(AlarmSoundPlayer.OWNER_PREVIEW)
    }

    private fun refresh() {
        val rows = NotificationId.entries
            .filter { it.defaultLevel == NotificationLevel.URGENT }
            .sortedWith(compareBy({ it.category.ordinal }, { it.name }))
            .map { id ->
                val fileName = customSounds.fileNameFor(id)
                Row(
                    id = id,
                    category = id.category,
                    label = id.name.split('_').joinToString(" ") { part ->
                        part.lowercase().replaceFirstChar { it.uppercase() }
                    },
                    fileName = fileName,
                    fileExists = fileName?.let { userAlarmSoundFiles.exists(it) } == true
                )
            }
        _uiState.update { it.copy(rows = rows) }
    }
}
