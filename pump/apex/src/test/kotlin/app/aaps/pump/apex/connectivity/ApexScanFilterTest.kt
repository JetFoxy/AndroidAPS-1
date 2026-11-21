package app.aaps.pump.apex.connectivity

import app.aaps.shared.tests.TestBase
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ApexScanFilterTest : TestBase() {

    @Test
    fun `a device without a name is never ours`() {
        assertFalse(ApexScanFilter.isOurPump(null, "34310237"))
    }

    @Test
    fun `a non-APEX device is never ours`() {
        assertFalse(ApexScanFilter.isOurPump("P22603XVYL", ""))
        assertFalse(ApexScanFilter.isOurPump("PXVYL", "34310237"))
    }

    @Test
    fun `with no configured serial any APEX device matches for first-time pairing`() {
        assertTrue(ApexScanFilter.isOurPump("APEX34310237", ""))
        assertTrue(ApexScanFilter.isOurPump("APEX34310237", "   "))
    }

    @Test
    fun `an APEX device with a different serial is not our pump`() {
        // 2026-11-21 field log: a second pump APEX32310111 in radio range captured the
        // driver after a status=147 address wipe, because matching used the name prefix only.
        assertFalse(ApexScanFilter.isOurPump("APEX32310111", "34310237"))
    }

    @Test
    fun `the configured pump matches by exact serial`() {
        assertTrue(ApexScanFilter.isOurPump("APEX34310237", "34310237"))
    }
}
