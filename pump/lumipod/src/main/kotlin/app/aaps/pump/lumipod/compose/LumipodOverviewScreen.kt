package app.aaps.pump.lumipod.compose

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.pump.lumipod.R
import app.aaps.pump.lumipod.ui.fill.LumipodFillActivity
import app.aaps.pump.lumipod.ui.pair.LumipodPairActivity
import app.aaps.core.ui.R as CoreUiR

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
        var showHistory by remember { mutableStateOf(false) }
        var showUnpair by remember { mutableStateOf(false) }
        var showChangeReservoir by remember { mutableStateOf(false) }
        val changeReservoirViewModel: LumipodChangeReservoirViewModel = metroViewModel()

        val fillLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            changeReservoirViewModel.onFillResult(result.resultCode == Activity.RESULT_OK)
        }

        LaunchedEffect(Unit) {
            viewModel.events.collect { event ->
                when (event) {
                    LumipodOverviewEvent.StartPair             -> context.startActivity(Intent(context, LumipodPairActivity::class.java))
                    LumipodOverviewEvent.StartFill              -> context.startActivity(Intent(context, LumipodFillActivity::class.java))
                    LumipodOverviewEvent.StartHistory           -> showHistory = true
                    LumipodOverviewEvent.StartUnpair            -> showUnpair = true
                    LumipodOverviewEvent.StartChangeReservoir   -> showChangeReservoir = true
                }
            }
        }

        val title = stringResource(R.string.lumipod_name)

        LaunchedEffect(showHistory, showUnpair, showChangeReservoir) {
            if (!showHistory && !showUnpair && !showChangeReservoir) {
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
        }

        if (showHistory) {
            val historyViewModel: LumipodHistoryViewModel = metroViewModel()
            LumipodHistoryScreen(
                viewModel = historyViewModel,
                onNavigateBack = { showHistory = false }
            )
        } else if (showUnpair) {
            val unpairViewModel: LumipodUnpairViewModel = metroViewModel()
            LumipodUnpairScreen(
                viewModel = unpairViewModel,
                onCancel = { showUnpair = false }
            )
            LaunchedEffect(unpairViewModel) {
                unpairViewModel.events.collect { event ->
                    when (event) {
                        LumipodUnpairEvent.Finish -> showUnpair = false
                    }
                }
            }
        } else if (showChangeReservoir) {
            LumipodChangeReservoirScreen(
                viewModel = changeReservoirViewModel,
                onCancel = { showChangeReservoir = false }
            )
            LaunchedEffect(changeReservoirViewModel) {
                changeReservoirViewModel.events.collect { event ->
                    when (event) {
                        LumipodChangeReservoirEvent.LaunchFill -> fillLauncher.launch(Intent(context, LumipodFillActivity::class.java))
                        LumipodChangeReservoirEvent.Finish     -> showChangeReservoir = false
                    }
                }
            }
        } else {
            LumipodOverviewScreen(uiState = uiState)
        }
    }
}

private val PUMP_IMAGE_HEIGHT = 128.dp

@Composable
fun LumipodOverviewScreen(uiState: PumpOverviewUiState) {
    PumpOverviewScreen(
        state = uiState,
        customContent = {
            Image(
                painter = painterResource(id = app.aaps.core.ui.R.drawable.ic_equil_128),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(PUMP_IMAGE_HEIGHT),
                contentScale = ContentScale.Fit
            )
        }
    )
}
