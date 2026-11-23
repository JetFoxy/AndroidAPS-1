package app.aaps.ui.compose.alerts

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.aaps.core.interfaces.notifications.NotificationId

@Composable
actual fun AlarmSoundFilePicker(
    target: NotificationId?,
    onPicked: (NotificationId, String?) -> Unit,
    onDismissed: () -> Unit
) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = target
        if (id == null) onDismissed()
        else if (uri == null) onDismissed()
        else onPicked(id, uri.toString())
    }
    LaunchedEffect(target) {
        if (target != null) launcher.launch(arrayOf("audio/*"))
    }
}
