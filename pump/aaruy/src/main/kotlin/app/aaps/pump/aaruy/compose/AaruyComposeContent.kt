package app.aaps.pump.aaruy.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.clearFocusOnTap
import app.aaps.pump.aaruy.AaruyPumpPlugin
import app.aaps.pump.aaruy.R

/**
 * Minimal AARUY screen: device address, link state and the status the driver has read.
 *
 * Reachable only in `unfinished_mode` (see the plugin's `showInList`), because the driver cannot dose yet.
 */
class AaruyComposeContent(private val plugin: AaruyPumpPlugin) : ComposablePluginContent {

    @Composable
    override fun Render(setToolbarConfig: (ToolbarConfig) -> Unit, onNavigateBack: () -> Unit, onSettings: (() -> Unit)?) {
        val title = stringResource(R.string.aaruy)
        LaunchedEffect(Unit) {
            setToolbarConfig(
                ToolbarConfig(
                    title = title,
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                        }
                    },
                    actions = {
                        if (onSettings != null) {
                            IconButton(onClick = { onSettings() }) {
                                Icon(Icons.Filled.Settings, contentDescription = null)
                            }
                        }
                    }
                )
            )
        }

        val connected by plugin.isConnectedFlow.collectAsStateWithLifecycle()
        val ready by plugin.isReadyFlow.collectAsStateWithLifecycle()
        val reservoir by plugin.reservoirLevel.collectAsStateWithLifecycle()

        val focusManager = LocalFocusManager.current
        var address by remember { mutableStateOf(plugin.deviceAddress()) }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .clearFocusOnTap(focusManager)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(
                    when {
                        !connected -> R.string.aaruy_disconnected
                        ready      -> R.string.aaruy_connected
                        else       -> R.string.aaruy_handshake
                    }
                ),
                style = MaterialTheme.typography.titleMedium
            )
            Text(stringResource(R.string.aaruy_serial, plugin.serialNumber()))
            Text(stringResource(R.string.aaruy_reservoir, reservoir.cU))

            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text(stringResource(R.string.aaruy_device_mac)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { plugin.setDeviceAddress(address) }) {
                    Text(stringResource(R.string.aaruy_save))
                }
                Button(onClick = { plugin.connectNow() }, enabled = !connected && address.isNotEmpty()) {
                    Text(stringResource(R.string.aaruy_connect))
                }
                Button(onClick = { plugin.disconnectNow() }, enabled = connected) {
                    Text(stringResource(R.string.aaruy_disconnect))
                }
            }
        }
    }
}
