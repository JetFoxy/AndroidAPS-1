package app.aaps.core.ui.compose.alerts

import androidx.compose.runtime.Composable

@Composable
actual fun AlarmSoundFilePicker(
    active: Boolean,
    onPicked: (String?) -> Unit,
    onDismissed: () -> Unit
) = Unit

actual fun alarmSoundFilePickingSupported(): Boolean = false
