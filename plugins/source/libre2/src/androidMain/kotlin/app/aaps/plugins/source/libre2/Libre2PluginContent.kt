package app.aaps.plugins.source.libre2

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig

/** The BG source card: nothing to show yet, only the one-time sensor bootstrap. */
internal class Libre2PluginContent : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?,
    ) {
        val context = LocalContext.current
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(stringResource(R.string.libre2_setup_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.libre2_setup_hold),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            Button(onClick = { context.startActivity(Libre2SetupActivity.intent(context)) }) {
                Text(stringResource(R.string.libre2_setup_button))
            }
        }
    }
}
