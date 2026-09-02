package app.aaps.pump.apex.connectivity

import app.aaps.shared.tests.TestBase
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PasswordAuthTest : TestBase() {

    @Test
    fun `payload is the six digits repeated twice as ascii`() {
        // PROTOCOL.md: "six ASCII digits sent twice", confirmed against a capture where the
        // pump's own status screen showed `B/P: <six digits>`.
        assertArrayEquals("553149553149".toByteArray(Charsets.US_ASCII), PasswordAuth.buildPayload("553149"))
        assertEquals(12, PasswordAuth.buildPayload("553149").size)
    }

    @Test
    fun `default payload is all zeroes doubled`() {
        // PROTOCOL.md: with the requirement off, the client writes `000000` twice and the pump
        // accepts that too — so this is the safe unconditional default.
        assertArrayEquals("000000000000".toByteArray(Charsets.US_ASCII), PasswordAuth.buildPayload())
    }

    @Test
    fun `malformed pins fall back to the default rather than sending junk`() {
        assertEquals(PasswordAuth.DEFAULT_PIN, PasswordAuth.normalisePin(""))
        assertEquals(PasswordAuth.DEFAULT_PIN, PasswordAuth.normalisePin("12345"))
        assertEquals(PasswordAuth.DEFAULT_PIN, PasswordAuth.normalisePin("1234567"))
        assertEquals(PasswordAuth.DEFAULT_PIN, PasswordAuth.normalisePin("12345a"))
        assertEquals(PasswordAuth.DEFAULT_PIN, PasswordAuth.normalisePin("abcdef"))
    }

    @Test
    fun `surrounding whitespace is trimmed rather than rejected`() {
        assertEquals("553149", PasswordAuth.normalisePin(" 553149 "))
    }

    @Test
    fun `a valid pin passes through unchanged`() {
        assertEquals("553149", PasswordAuth.normalisePin("553149"))
        assertEquals("000000", PasswordAuth.normalisePin("000000"))
    }

    @Test
    fun `verdict zero is accepted`() {
        assertEquals(PasswordAuth.Verdict.ACCEPTED, PasswordAuth.parseVerdict(byteArrayOf(0x00)))
    }

    @Test
    fun `any non-zero single byte verdict is rejected`() {
        // PROTOCOL.md confirms 0x01 for four deliberately wrong codes. Anything else non-zero is
        // treated as "not accepted" too: guessing that an unseen code means success would hand a
        // pump that refused us a connection we then dose on.
        assertEquals(PasswordAuth.Verdict.REJECTED, PasswordAuth.parseVerdict(byteArrayOf(0x01)))
        assertEquals(PasswordAuth.Verdict.REJECTED, PasswordAuth.parseVerdict(byteArrayOf(0x02)))
        assertEquals(PasswordAuth.Verdict.REJECTED, PasswordAuth.parseVerdict(byteArrayOf(0x03)))
    }

    @Test
    fun `a payload that is not a single byte is malformed`() {
        // Zhikai's own parser gates on `size == 1`; anything else is not a verdict at all.
        assertEquals(PasswordAuth.Verdict.MALFORMED, PasswordAuth.parseVerdict(byteArrayOf()))
        assertEquals(PasswordAuth.Verdict.MALFORMED, PasswordAuth.parseVerdict(byteArrayOf(0x00, 0x00)))
    }

    @Test
    fun `auth is attempted for firmware 1_1 and for AUTO`() {
        assertTrue(PasswordAuth.protocolMayRequireAuth(FirmwareVersion.FW_1_1))
        assertTrue(PasswordAuth.protocolMayRequireAuth(FirmwareVersion.AUTO))
    }

    @Test
    fun `auth is skipped for every pinned pre-4_12 firmware`() {
        // These pumps connect today without any handshake; attempting one would stall them.
        assertFalse(PasswordAuth.protocolMayRequireAuth(FirmwareVersion.FW_6_24))
        assertFalse(PasswordAuth.protocolMayRequireAuth(FirmwareVersion.FW_6_25))
        assertFalse(PasswordAuth.protocolMayRequireAuth(FirmwareVersion.FW_6_27))
        assertFalse(PasswordAuth.protocolMayRequireAuth(FirmwareVersion.FW_6_28))
    }

    @Test
    fun `every firmware whose protocol is 4_12 is allowed to authorise`() {
        // Guards the gate against a future firmware being added on PROTO_4_12 and silently
        // inheriting "skip", which would look exactly like the bug this whole change fixes.
        FirmwareVersion.entries
            .filter { it.protocolVersion == ProtocolVersion.PROTO_4_12 }
            .forEach { assertTrue(PasswordAuth.protocolMayRequireAuth(it), "expected auth for ${it.name}") }
    }
}
