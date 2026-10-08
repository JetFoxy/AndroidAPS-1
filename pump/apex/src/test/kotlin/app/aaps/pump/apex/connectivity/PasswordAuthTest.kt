package app.aaps.pump.apex.connectivity

import app.aaps.shared.tests.TestBase
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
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
    fun `password write payload is the six digits of pin plus 65536`() {
        // PROTOCOL.md, "Changing the password": payload 05 05 03 01 04 09 -> digits 553149,
        // and 553149 - 65536 = 487613 is what the pump then displayed. Confirmed on two captured
        // changes, each matched against a photograph of the pump's status screen.
        assertArrayEquals(
            byteArrayOf(5, 5, 3, 1, 4, 9),
            PasswordAuth.encodeNewPasswordPayload("487613")
        )
    }

    @Test
    fun `password write payload is always six bytes`() {
        assertEquals(6, PasswordAuth.encodeNewPasswordPayload("100000").size)
        assertEquals(6, PasswordAuth.encodeNewPasswordPayload(PasswordAuth.MAX_SETTABLE_PIN.toString()).size)
    }

    @Test
    fun `every payload byte is a single decimal digit`() {
        // The pump reads these as decimal digits, not as a packed number: any byte above 9 would
        // be a different value than the one we intend to set, and we would not know the password.
        listOf("100000", "487613", "550000", PasswordAuth.MAX_SETTABLE_PIN.toString()).forEach { pin ->
            PasswordAuth.encodeNewPasswordPayload(pin).forEach { b ->
                assertTrue(b in 0..9, "byte $b out of digit range for pin $pin")
            }
        }
    }

    @Test
    fun `payload round-trips back to the pin the pump will display`() {
        listOf("100000", "487613", "600123", PasswordAuth.MAX_SETTABLE_PIN.toString()).forEach { pin ->
            val digits = PasswordAuth.encodeNewPasswordPayload(pin).joinToString("") { it.toString() }
            assertEquals(pin.toInt(), digits.toInt() - 65536, "round-trip failed for $pin")
        }
    }

    @Test
    fun `a pin that would overflow six digits is refused rather than guessed at`() {
        // P + 65536 must stay within six digits. Nobody has captured what the pump does past that,
        // and a wrong guess sets a password we do not know — locking the pump out of AAPS.
        assertFalse(PasswordAuth.isSettablePin((PasswordAuth.MAX_SETTABLE_PIN + 1).toString()))
        assertFalse(PasswordAuth.isSettablePin("999999"))
        assertThrows(IllegalArgumentException::class.java) {
            PasswordAuth.encodeNewPasswordPayload("999999")
        }
    }

    @Test
    fun `non-numeric or wrong-length pins are not settable`() {
        assertFalse(PasswordAuth.isSettablePin(""))
        assertFalse(PasswordAuth.isSettablePin("12345"))
        assertFalse(PasswordAuth.isSettablePin("12345a"))
        assertFalse(PasswordAuth.isSettablePin("1234567"))
    }

    @Test
    fun `the default pin is never settable`() {
        // Writing 000000 would be indistinguishable from "no password", and the driver uses the
        // default as its signal that a pump is unclaimed — setting it deliberately breaks that.
        assertFalse(PasswordAuth.isSettablePin(PasswordAuth.DEFAULT_PIN))
    }

    @Test
    fun `the disable payload spells 65536 — zero plus the offset`() {
        // Writing 000000 does not set "000000" as a password: per the tester who RE'd the official
        // client, it clears the pump's B/P menu entry and switches authorisation off entirely.
        // 0 + 65536 = 65536, so the six digit-bytes are 0,6,5,5,3,6.
        assertArrayEquals(byteArrayOf(0, 6, 5, 5, 3, 6), PasswordAuth.encodeDisablePayload())
        assertEquals(6, PasswordAuth.encodeDisablePayload().size)
    }

    @Test
    fun `the disable payload is not reachable through the normal encoder`() {
        // Disabling authorisation must be a deliberate, separate call — never something a stray
        // "000000" in the password field can trigger.
        assertThrows(IllegalArgumentException::class.java) {
            PasswordAuth.encodeNewPasswordPayload(PasswordAuth.DEFAULT_PIN)
        }
    }

    @Test
    fun `generated pins are always settable and six digits`() {
        val random = java.util.Random(20260902)
        repeat(500) {
            val pin = PasswordAuth.generatePin(random)
            assertEquals(6, pin.length, "pin $pin is not six digits")
            assertTrue(PasswordAuth.isSettablePin(pin), "generated pin $pin is not settable")
            // Must survive the encode it was generated for.
            PasswordAuth.encodeNewPasswordPayload(pin)
        }
    }

    @Test
    fun `generated pins vary`() {
        val random = java.util.Random(20260902)
        val seen = (1..50).map { PasswordAuth.generatePin(random) }.toSet()
        assertTrue(seen.size > 40, "generator produced only ${seen.size} distinct pins out of 50")
    }

    @Test
    fun `literal candidate is the digit-string actually sent on the wire`() {
        // pin 487613 -> wire payload digits 553149 (487613 + 65536). If a pump's firmware stored
        // that payload verbatim instead of subtracting the offset back off, "553149" is the
        // password it actually holds.
        assertEquals("553149", PasswordAuth.literalCandidate("487613"))
    }

    @Test
    fun `literal candidate stays six digits for the maximum settable pin`() {
        assertEquals(6, PasswordAuth.literalCandidate(PasswordAuth.MAX_SETTABLE_PIN.toString()).length)
    }

    @Test
    fun `literal candidate of the default pin is the offset itself, zero padded`() {
        assertEquals("065536", PasswordAuth.literalCandidate(PasswordAuth.DEFAULT_PIN))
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
