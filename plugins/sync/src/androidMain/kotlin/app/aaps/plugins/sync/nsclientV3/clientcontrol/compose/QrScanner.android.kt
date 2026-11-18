package app.aaps.plugins.sync.nsclientV3.clientcontrol.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.aaps.core.ui.compose.qr.AapsQrScanner

@Composable
internal actual fun QrScanner(onScanned: (String) -> Unit, modifier: Modifier) {
    AapsQrScanner(onScanned = onScanned, modifier = modifier)
}
