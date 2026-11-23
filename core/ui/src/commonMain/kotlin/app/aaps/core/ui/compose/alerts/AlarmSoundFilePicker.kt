package app.aaps.core.ui.compose.alerts

import androidx.compose.runtime.Composable

/**
 * Opens the platform file picker for an alarm sound while [active] is true.
 *
 * `onPicked` receives the picked document URI, or null when the user dismissed the picker.
 * `onDismissed` is called instead when the platform cannot pick files at all.
 */
@Composable
expect fun AlarmSoundFilePicker(
    active: Boolean,
    onPicked: (String?) -> Unit,
    onDismissed: () -> Unit
)

/** False on platforms where a user alarm file cannot be picked (iOS, desktop). */
expect fun alarmSoundFilePickingSupported(): Boolean
