package app.aaps.pump.aaruy.ble

import app.aaps.core.interfaces.pump.ble.BleTransport

/**
 * AARUY-specific extension of the shared fleet [BleTransport].
 *
 * Adds the two fields the fleet implementations carry but the generic interface does not:
 * [scanAddress] (MAC filter for [app.aaps.core.interfaces.pump.ble.BleScanner.startScan]) and
 * [onGattError133] (the status-133 bond-lock workaround).
 */
interface AaruyBleTransport : BleTransport {

    var scanAddress: String?

    var onGattError133: (() -> Unit)?
}
