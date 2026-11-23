package app.aaps.ui.compose.alerts

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings

@Composable
actual fun AlarmSoundFilePicker(
    target: NotificationId?,
    onPicked: (NotificationId, String?) -> Unit,
    onDismissed: () -> Unit
) {
    if (target != null) Text(stringResource(UiStrings.alarm_sounds_note_not_supported))
}
