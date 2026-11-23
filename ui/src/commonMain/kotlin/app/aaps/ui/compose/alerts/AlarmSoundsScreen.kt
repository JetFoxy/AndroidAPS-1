package app.aaps.ui.compose.alerts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.alerts.AlarmSoundFilePicker
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsTopAppBar
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmSoundsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AlarmSoundsViewModel = metroViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { viewModel.onOpen() }
    DisposableEffect(Unit) { onDispose { viewModel.onStopPreview() } }

    AlarmSoundFilePicker(
        active = state.pickerTarget != null,
        onPicked = { uri ->
            val id = state.pickerTarget
            if (id == null || uri == null) viewModel.onPickerDismissed()
            else scope.launch { viewModel.pick(id, uri) }
        },
        onDismissed = viewModel::onPickerDismissed
    )

    Scaffold(
        topBar = {
            AapsTopAppBar(
                title = { Text(stringResource(UiStrings.alarm_sounds_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(CoreUiStrings.back)
                        )
                    }
                }
            )
        },
        modifier = modifier.fillMaxSize()
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            state.note?.let { note ->
                item {
                    Text(
                        text = stringResource(note.messageRef),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (note.isFailure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }
            val grouped = state.rows.groupBy { it.category }
            grouped.forEach { (category, rows) ->
                item(key = "header_${category.name}") {
                    Text(
                        text = category.name.lowercase().replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }
                items(rows, key = { it.id.name }) { row ->
                    AlarmSoundRow(
                        row = row,
                        previewing = state.previewing == row.id,
                        onChoose = { viewModel.onChoose(row.id) },
                        onReset = { viewModel.onReset(row.id) },
                        onTest = {
                            if (state.previewing == row.id) viewModel.onStopPreview() else viewModel.onTest(row.id)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AlarmSoundRow(
    row: AlarmSoundsViewModel.Row,
    previewing: Boolean,
    onChoose: () -> Unit,
    onReset: () -> Unit,
    onTest: () -> Unit
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(text = row.label, style = MaterialTheme.typography.titleSmall)
            Text(
                text = when {
                    row.fileName == null -> stringResource(UiStrings.alarm_sounds_default)
                    row.fileExists -> row.fileName
                    else -> stringResource(UiStrings.alarm_sounds_missing_file, row.fileName)
                },
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onChoose) { Text(stringResource(UiStrings.alarm_sounds_choose)) }
                OutlinedButton(onClick = onReset, enabled = row.fileName != null) { Text(stringResource(UiStrings.alarm_sounds_reset)) }
                OutlinedButton(onClick = onTest) {
                    Text(stringResource(if (previewing) UiStrings.alarm_sounds_stop else UiStrings.alarm_sounds_test))
                }
            }
        }
    }
}

private val AlarmSoundsViewModel.Note.messageRef: TextRef
    get() = when (this) {
        AlarmSoundsViewModel.Note.NOT_AUDIO -> UiStrings.alarm_sounds_note_not_audio
        AlarmSoundsViewModel.Note.TOO_LONG -> UiStrings.alarm_sounds_note_too_long
        AlarmSoundsViewModel.Note.TOO_LARGE -> UiStrings.alarm_sounds_note_too_large
        AlarmSoundsViewModel.Note.UNREADABLE -> UiStrings.alarm_sounds_note_unreadable
        AlarmSoundsViewModel.Note.NOT_SUPPORTED -> UiStrings.alarm_sounds_note_not_supported
        AlarmSoundsViewModel.Note.STORED -> UiStrings.alarm_sounds_note_stored
        AlarmSoundsViewModel.Note.ALARM_ACTIVE -> UiStrings.alarm_sounds_note_alarm_active
    }

private val AlarmSoundsViewModel.Note.isFailure: Boolean
    get() = this != AlarmSoundsViewModel.Note.STORED && this != AlarmSoundsViewModel.Note.ALARM_ACTIVE
