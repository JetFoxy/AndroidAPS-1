package app.aaps.plugins.source.sibionics

import java.util.UUID

/**
 * The rules of the pairing scan, kept apart from the Compose part so they can be tested.
 *
 * The scan looks for the transmitter's service, never its name: the design note records a real
 * transmitter whose advertised name no rule recognised. The advertisement of a Sibionics 2 has
 * not been captured, so the service used is the one its GATT link uses, FF30.
 */
internal object SibionicsScanPolicy {
    const val SCAN_TIMEOUT_MS = 30_000L

    /** Why a scan has ended. */
    enum class End { TIMEOUT, BLUETOOTH_OFF, NOT_ALLOWED, FAILED }

    /** The reason a scan has to end now, or null while it may run. */
    fun endReason(bluetoothOn: Boolean, bluetoothAllowed: Boolean, elapsedMs: Long): End? = when {
        !bluetoothAllowed -> End.NOT_ALLOWED
        !bluetoothOn -> End.BLUETOOTH_OFF
        elapsedMs >= SCAN_TIMEOUT_MS -> End.TIMEOUT
        else -> null
    }

    /** True when the advertisement carries the transmitter's service. A name alone never admits a device. */
    fun advertisesService(serviceUuids: Collection<UUID>?): Boolean =
        serviceUuids?.contains(SibionicsConstants.SERVICE_FF30) == true
}
