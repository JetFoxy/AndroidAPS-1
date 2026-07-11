package app.aaps.pump.lumipod.ui.pair

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.ble.ScannedDevice
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.pump.equil.ble.EquilBleTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class LumipodPairFragment(
    private val bleTransport: EquilBleTransport,
    private val commandQueue: CommandQueue,
    private val pairCommandFactory: LumipodPairCommandFactory,
    private val aapsLogger: AAPSLogger,
    private val scope: CoroutineScope
) {

    private val _pairingState = MutableStateFlow<LumipodPairingState>(LumipodPairingState.Idle)
    val pairingState: StateFlow<LumipodPairingState> = _pairingState.asStateFlow()

    private var scanJob: Job? = null

    fun startPairing(serialNumber: String? = null) {
        stopPairing()
        _pairingState.value = LumipodPairingState.Scanning
        bleTransport.scanAddress = null
        scanJob = scope.launch {
            bleTransport.scanner.scannedDevices.collect { device ->
                if (device.matchesLumipod(serialNumber)) {
                    stopPairing()
                    pair(device)
                }
            }
        }
        bleTransport.scanner.startScan()
    }

    fun stopPairing() {
        scanJob?.cancel()
        scanJob = null
        bleTransport.scanner.stopScan()
    }

    private suspend fun pair(device: ScannedDevice) {
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod pair: ${device.name} / ${device.address}")
        _pairingState.value = LumipodPairingState.Pairing(device.name, device.address)
        val result = commandQueue.customCommand(pairCommandFactory.create(device.name, device.address))
        _pairingState.value = if (result.success && result.enacted) {
            LumipodPairingState.Paired(device.name, device.address)
        } else {
            LumipodPairingState.Error(device.name, device.address, result.comment)
        }
    }

    private fun ScannedDevice.matchesLumipod(serialNumber: String?): Boolean {
        if (!name.startsWith(LUMIPOD_NAME_PREFIX)) return false
        return serialNumber.isNullOrBlank() || name.contains(serialNumber)
    }

    companion object {

        // Pod hardware advertises under its OEM "Equil" branding regardless of app-side
        // "Lumipod" naming (confirmed against a real device 2026-07-09 — see
        // LUMIPOD_PROTOCOL_COMPARISON.md). "Lumi-" is a different device family
        // (Lumiflex/AiDEX CGM sensors), not the pump.
        private const val LUMIPOD_NAME_PREFIX = "Equil - "
    }
}

fun interface LumipodPairCommandFactory {

    fun create(deviceName: String, deviceAddress: String): CustomCommand
}

sealed interface LumipodPairingState {

    data object Idle : LumipodPairingState
    data object Scanning : LumipodPairingState
    data class Pairing(val deviceName: String, val deviceAddress: String) : LumipodPairingState
    data class Paired(val deviceName: String, val deviceAddress: String) : LumipodPairingState
    data class Error(val deviceName: String, val deviceAddress: String, val message: String) : LumipodPairingState
}
