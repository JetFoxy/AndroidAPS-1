package app.aaps.pump.apex.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.aaps.core.ui.compose.metroViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import app.aaps.pump.apex.ApexPump
import app.aaps.pump.apex.R
import app.aaps.core.ui.R as CoreUiR

class ApexComposeContent : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?
    ) {
        val viewModel: ApexOverviewViewModel = metroViewModel()
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val title = stringResource(R.string.apex_overview_title)

        LaunchedEffect(Unit) {
            setToolbarConfig(
                ToolbarConfig(
                    title = title,
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreUiR.string.back))
                        }
                    },
                    actions = {
                        if (onSettings != null) {
                            IconButton(onClick = { onSettings.invoke() }) {
                                Icon(Icons.Filled.Settings, contentDescription = stringResource(CoreUiR.string.settings))
                            }
                        }
                    }
                )
            )
        }

        ApexOverviewScreen(
            viewModel = viewModel,
            uiState = uiState
        )
    }
}

@Composable
fun ApexOverviewScreen(
    viewModel: ApexOverviewViewModel,
    uiState: PumpOverviewUiState
) {
    PumpOverviewScreen(
        state = uiState
    )
}
