package app.aaps.plugins.source.sibionics

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.qr.AapsQrScanner
import app.aaps.core.ui.R as CoreUiR

/** A Bluetooth device seen while the pairing wizard scans. */
internal data class DiscoveredDevice(val name: String, val address: String)

/**
 * Reads one printed code. The camera is on from the start, so the user only has to point the phone
 * at the code. A photo and typing by hand are the two other ways, behind two small buttons.
 *
 * @param error shown under the camera, for example when the code read is not the wanted one
 * @param typedLabel label of the field in the "type by hand" dialog
 */
@Composable
internal fun CodeScanner(
    typedLabel: String,
    error: String?,
    onCode: (String) -> Unit,
) {
    val context = LocalContext.current
    var photoFailed by remember { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val decoded = decodeCodeFromPhoto(context, uri)
        photoFailed = decoded == null
        if (decoded != null) onCode(decoded)
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
        AapsQrScanner(
            onScanned = { decoded ->
                photoFailed = false
                onCode(decoded)
            },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(CAMERA_ASPECT_RATIO)
                .clip(MaterialTheme.shapes.medium),
        )
        val message = if (photoFailed) stringResource(R.string.sibionics_qr_failed) else error
        if (message != null) {
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { galleryLauncher.launch("image/*") }) { Text(stringResource(R.string.sibionics_qr_from_gallery)) }
            TextButton(onClick = { typing = true }) { Text(stringResource(R.string.sibionics_type_by_hand)) }
        }
    }
    if (typing) {
        TextEntryDialog(
            label = typedLabel,
            onConfirm = { text ->
                typing = false
                photoFailed = false
                onCode(text)
            },
            onDismiss = { typing = false },
        )
    }
}

/**
 * A small dialog with one text field, for a value the user types instead of scanning.
 * OK is off while [isValid] says no.
 */
@Composable
internal fun TextEntryDialog(
    label: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    isValid: (String) -> Boolean = { it.isNotBlank() },
) {
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(enabled = isValid(text), onClick = { onConfirm(text.trim()) }) { Text(stringResource(CoreUiR.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(CoreUiR.string.cancel)) } },
    )
}

/** One found Bluetooth device in a list where one device is picked. */
@Composable
internal fun DeviceRow(device: DiscoveredDevice, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = AapsSpacing.medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.large),
    ) {
        Icon(imageVector = Icons.Filled.Bluetooth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
            Text(device.name.ifBlank { device.address }, style = MaterialTheme.typography.bodyLarge)
            Text(device.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RadioButton(selected = selected, onClick = null)
    }
}

/** Reads a code from a photo. A large photo is read at a smaller size, so it fits in memory. */
private fun decodeCodeFromPhoto(context: Context, uri: Uri): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
    val sampleSize = SibionicsQrDecoder.sampleSizeFor(bounds.outWidth, bounds.outHeight)
    val bitmap = runCatching {
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sampleSize })
        }
    }.getOrNull() ?: return null
    return SibionicsQrDecoder.decode(bitmap)
}

/**
 * Scans for Bluetooth devices that advertise the transmitter's service,
 * [SibionicsConstants.SERVICE_FF30]. The scan ends by itself after
 * [SibionicsScanPolicy.SCAN_TIMEOUT_MS], and at once when Bluetooth goes off.
 *
 * @param active false stops the scan
 * @param onDevice one device that carries the service
 * @param onEnded why the scan ended; the caller shows it and may start another one
 */
@Composable
internal fun BluetoothScan(
    active: Boolean,
    onDevice: (DiscoveredDevice) -> Unit,
    onEnded: (SibionicsScanPolicy.End) -> Unit,
) {
    val context = LocalContext.current
    val currentOnDevice by rememberUpdatedState(onDevice)
    val currentOnEnded by rememberUpdatedState(onEnded)
    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose { }
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val scanner = adapter?.bluetoothLeScanner
        val bluetoothOn = adapter != null && runCatching { adapter.isEnabled }.getOrDefault(false)
        val endAtStart = SibionicsScanPolicy.endReason(bluetoothOn = bluetoothOn, bluetoothAllowed = true, elapsedMs = 0L)
        if (scanner == null || endAtStart != null) {
            currentOnEnded(endAtStart ?: SibionicsScanPolicy.End.BLUETOOTH_OFF)
            return@DisposableEffect onDispose { }
        }
        val handler = Handler(Looper.getMainLooper())
        val callback = object : ScanCallback() {
            @SuppressLint("MissingPermission")
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (!SibionicsScanPolicy.advertisesService(result.scanRecord?.serviceUuids?.map { it.uuid })) return
                val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull()
                currentOnDevice(DiscoveredDevice(name.orEmpty(), result.device.address))
            }

            override fun onScanFailed(errorCode: Int) {
                currentOnEnded(SibionicsScanPolicy.End.FAILED)
            }
        }
        val stopScan = {
            runCatching { scanner.stopScan(callback) }
            Unit
        }
        val timeout = Runnable {
            stopScan()
            currentOnEnded(SibionicsScanPolicy.End.TIMEOUT)
        }
        handler.postDelayed(timeout, SibionicsScanPolicy.SCAN_TIMEOUT_MS)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state != BluetoothAdapter.STATE_OFF && state != BluetoothAdapter.STATE_TURNING_OFF) return
                handler.removeCallbacks(timeout)
                stopScan()
                currentOnEnded(SibionicsScanPolicy.End.BLUETOOTH_OFF)
            }
        }
        val stateFilter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, stateFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, stateFilter)
        }
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SibionicsConstants.SERVICE_FF30)).build())
        runCatching { scanner.startScan(filters, ScanSettings.Builder().build(), callback) }
            .onFailure {
                handler.removeCallbacks(timeout)
                currentOnEnded(SibionicsScanPolicy.End.NOT_ALLOWED)
            }
        onDispose {
            handler.removeCallbacks(timeout)
            runCatching { context.unregisterReceiver(receiver) }
            stopScan()
        }
    }
}

/** Width to height of the camera picture in the wizard. */
private const val CAMERA_ASPECT_RATIO = 4f / 3f
