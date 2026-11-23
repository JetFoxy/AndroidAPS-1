package app.aaps.core.ui.compose.alerts

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

@Composable
actual fun AlarmSoundFilePicker(
    active: Boolean,
    onPicked: (String?) -> Unit,
    onDismissed: () -> Unit
) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        onPicked(uri?.toString())
    }
    LaunchedEffect(active) {
        if (active) launcher.launch(arrayOf("audio/*"))
    }
}

actual fun alarmSoundFilePickingSupported(): Boolean = true
