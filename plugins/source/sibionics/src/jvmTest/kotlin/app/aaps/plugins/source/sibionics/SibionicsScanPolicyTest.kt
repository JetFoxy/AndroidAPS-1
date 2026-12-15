package app.aaps.plugins.source.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SibionicsScanPolicyTest {

    @Test
    fun aScanEndsByItselfAfterThirtySeconds() {
        assertNull(SibionicsScanPolicy.endReason(bluetoothOn = true, bluetoothAllowed = true, elapsedMs = 29_999L))
        assertEquals(
            SibionicsScanPolicy.End.TIMEOUT,
            SibionicsScanPolicy.endReason(bluetoothOn = true, bluetoothAllowed = true, elapsedMs = 30_000L),
        )
    }

    @Test
    fun bluetoothOffEndsTheScanAtOnce() {
        assertEquals(
            SibionicsScanPolicy.End.BLUETOOTH_OFF,
            SibionicsScanPolicy.endReason(bluetoothOn = false, bluetoothAllowed = true, elapsedMs = 0L),
        )
    }

    @Test
    fun aMissingPermissionEndsTheScanAtOnce() {
        assertEquals(
            SibionicsScanPolicy.End.NOT_ALLOWED,
            SibionicsScanPolicy.endReason(bluetoothOn = true, bluetoothAllowed = false, elapsedMs = 0L),
        )
    }

    @Test
    fun onlyTheTransmitterServiceAdmitsADeviceNeverItsName() {
        assertTrue(SibionicsScanPolicy.advertisesService(listOf(SibionicsConstants.SERVICE_FF30)))
        assertFalse(SibionicsScanPolicy.advertisesService(listOf(UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb"))))
        assertFalse(SibionicsScanPolicy.advertisesService(emptyList()))
        assertFalse(SibionicsScanPolicy.advertisesService(null))
    }
}
