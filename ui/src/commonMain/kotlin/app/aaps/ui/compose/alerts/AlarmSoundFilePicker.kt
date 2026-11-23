package app.aaps.ui.compose.alerts

import androidx.compose.runtime.Composable
import app.aaps.core.interfaces.notifications.NotificationId

@Composable
expect fun AlarmSoundFilePicker(
    target: NotificationId?,
    onPicked: (NotificationId, String?) -> Unit,
    onDismissed: () -> Unit
)
