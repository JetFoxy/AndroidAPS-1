package app.aaps.ui.compose.alerts

import androidx.compose.runtime.Composable
import app.aaps.core.interfaces.notifications.NotificationId

@Composable
actual fun AlarmSoundFilePicker(
    target: NotificationId?,
    onPicked: (NotificationId, String?) -> Unit,
    onDismissed: () -> Unit
) = Unit
