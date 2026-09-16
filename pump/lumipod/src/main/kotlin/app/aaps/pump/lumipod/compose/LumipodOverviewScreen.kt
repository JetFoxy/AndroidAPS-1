package app.aaps.pump.lumipod.compose

import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.pump.lumipod.ui.fill.LumipodFillActivity
import app.aaps.pump.lumipod.ui.pair.LumipodPairActivity

class LumipodComposeContent : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?
    ) {
        val viewModel: LumipodOverviewViewModel = metroViewModel()
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val context = LocalContext.current

        LaunchedEffect(Unit) {
            viewModel.events.collect { event ->
                val activity = when (event) {
                    LumipodOverviewEvent.StartPair -> LumipodPairActivity::class.java
                    LumipodOverviewEvent.StartFill -> LumipodFillActivity::class.java
                }
                context.startActivity(Intent(context, activity))
            }
        }

        LaunchedEffect(Unit) {
            setToolbarConfig(
                ToolbarConfig(
                    title = "Lumipod",
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        if (onSettings != null) {
                            IconButton(onClick = { onSettings.invoke() }) {
                                Icon(Icons.Filled.Settings, contentDescription = "Settings")
                            }
                        }
                    }
                )
            )
        }

        LumipodOverviewScreen(uiState = uiState)
    }
}

@Composable
fun LumipodOverviewScreen(uiState: PumpOverviewUiState) {
    PumpOverviewScreen(state = uiState)
}
