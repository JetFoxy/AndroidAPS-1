package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.MessageDigest

class LumipodPairingTest {

    /** Non-zero validation-marker response, header/preamble content doesn't matter here. */
    private fun acceptedValidationResponse(): ByteArray =
        ByteArray(64) { idx -> if (idx in 0x20..0x3F) (idx + 1).toByte() else 0x00 }

    private fun rejectedValidationResponse(): ByteArray = ByteArray(64) { 0x00 }

    /**
     * password(0x00) + deviceId(0x20) — exactly 64 bytes, matching the real credentials
     * response confirmed via live capture 2026-08-06 (see [LumipodPairing.handleCredentialsResponse]
     * kdoc): the two 32-byte fields span the whole message back-to-back, non-overlapping.
     */
    private fun credentialsResponse(deviceIdFill: Int = 0xAA, passwordFill: Int = 0xBB): ByteArray {
        val password = ByteArray(32) { (it + passwordFill).toByte() }
        val deviceId = ByteArray(32) { (it + deviceIdFill).toByte() }
        return password + deviceId
    }

    /** Drives a fresh pairing through stage 1 + accepted validation + ACK, ready for credentials. */
    private fun pairingAwaitingCredentials(): LumipodPairing {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        pairing.handleValidationResponse(acceptedValidationResponse())
        pairing.buildValidationAck()
        return pairing
    }

    @Test
    fun `initial stage should be INIT`() {
        val pairing = LumipodPairing()
        assertEquals(LumipodPairing.Stage.INIT, pairing.currentStage)
    }

    @Test
    fun `buildStage1Request should return 64-byte payload with MD5 hex prefix`() {
        val pairing = LumipodPairing()
        val request = pairing.buildStage1Request()
        assertEquals(64, request.size)

        val expectedHostIdHex = MessageDigest.getInstance("MD5")
            .digest(LumipodPairing.DEFAULT_HOST_ID.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val actualHostIdHex = String(request.copyOfRange(0, 32), Charsets.US_ASCII)
        assertEquals(expectedHostIdHex, actualHostIdHex)
    }

    @Test
    fun `buildStage1Request nonce should differ between instances`() {
        val nonceA = LumipodPairing().buildStage1Request().copyOfRange(32, 64)
        val nonceB = LumipodPairing().buildStage1Request().copyOfRange(32, 64)
        assertFalse(nonceA.contentEquals(nonceB))
    }

    @Test
    fun `buildStage1Request should retain nonce for response decrypt`() {
        val pairing = LumipodPairing()
        val request = pairing.buildStage1Request()
        assertArrayEquals(request.copyOfRange(32, 64), pairing.stage1Nonce)
    }

    @Test
    fun `buildStage1Request should transition to AWAITING_VALIDATION`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        assertEquals(LumipodPairing.Stage.AWAITING_VALIDATION, pairing.currentStage)
    }

    @Test
    fun `buildStage1Request should throw when not in INIT`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        org.junit.jupiter.api.assertThrows<IllegalStateException> {
            pairing.buildStage1Request()
        }
    }

    @Test
    fun `handleValidationResponse should reject data shorter than 64 bytes`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            pairing.handleValidationResponse(ByteArray(63) { 0x01 })
        }
    }

    @Test
    fun `handleValidationResponse should return false and transition to REJECTED on all-zero marker`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        val accepted = pairing.handleValidationResponse(rejectedValidationResponse())
        assertFalse(accepted)
        assertEquals(LumipodPairing.Stage.REJECTED, pairing.currentStage)
        assertTrue(pairing.isRejected())
    }

    @Test
    fun `handleValidationResponse should return true and transition to AWAITING_CREDENTIALS on accepted marker`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        val accepted = pairing.handleValidationResponse(acceptedValidationResponse())
        assertTrue(accepted)
        assertEquals(LumipodPairing.Stage.AWAITING_CREDENTIALS, pairing.currentStage)
        assertFalse(pairing.isRejected())
    }

    @Test
    fun `buildValidationAck should return port 0E ack 06 value 01`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        pairing.handleValidationResponse(acceptedValidationResponse())
        assertArrayEquals(byteArrayOf(0x0E, 0x06, 0x00, 0x01), pairing.buildValidationAck())
    }

    @Test
    fun `buildValidationAck should throw when not in AWAITING_CREDENTIALS`() {
        val pairing = LumipodPairing()
        org.junit.jupiter.api.assertThrows<IllegalStateException> {
            pairing.buildValidationAck()
        }
    }

    @Test
    fun `handleCredentialsResponse should reject data shorter than 64 bytes`() {
        val pairing = pairingAwaitingCredentials()
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            pairing.handleCredentialsResponse(ByteArray(63) { 0x01 })
        }
    }

    @Test
    fun `handleCredentialsResponse should reject all-zero deviceId bytes`() {
        val pairing = pairingAwaitingCredentials()
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            pairing.handleCredentialsResponse(ByteArray(64) { 0x00 })
        }
    }

    @Test
    fun `handleCredentialsResponse should accept valid response and transition to AWAITING_STAGE3`() {
        val pairing = pairingAwaitingCredentials()
        pairing.handleCredentialsResponse(credentialsResponse())
        assertEquals(LumipodPairing.Stage.AWAITING_STAGE3, pairing.currentStage)
        assertNotNull(pairing.deviceId)
        assertEquals(32, pairing.deviceId!!.size)
        assertNotNull(pairing.password)
        assertEquals(32, pairing.password!!.size)
    }

    @Test
    fun `handleCredentialsResponse should extract deviceId from offset 0x20`() {
        val pairing = pairingAwaitingCredentials()
        val data = credentialsResponse(deviceIdFill = 0xAA, passwordFill = 0xBB)
        pairing.handleCredentialsResponse(data)
        val expectedDeviceId = ByteArray(32) { (it + 0xAA).toByte() }
        assertArrayEquals(expectedDeviceId, pairing.deviceId)
    }

    @Test
    fun `handleCredentialsResponse should extract password from first 32 bytes`() {
        val pairing = pairingAwaitingCredentials()
        val data = credentialsResponse(deviceIdFill = 0x01, passwordFill = 0x02)
        pairing.handleCredentialsResponse(data)
        val expectedPassword = ByteArray(32) { (it + 0x02).toByte() }
        assertArrayEquals(expectedPassword, pairing.password)
    }

    @Test
    fun `buildStage3Request should return an empty payload`() {
        val pairing = pairingAwaitingCredentials()
        pairing.handleCredentialsResponse(credentialsResponse())

        val request = pairing.buildStage3Request()
        assertArrayEquals(byteArrayOf(), request)
        assertEquals(0, request.size)
    }

    @Test
    fun `buildStage3Request should transition to BONDED`() {
        val pairing = pairingAwaitingCredentials()
        pairing.handleCredentialsResponse(credentialsResponse())
        pairing.buildStage3Request()
        assertEquals(LumipodPairing.Stage.BONDED, pairing.currentStage)
    }

    @Test
    fun `buildStage3Request should throw when not in AWAITING_STAGE3`() {
        val pairing = LumipodPairing()
        org.junit.jupiter.api.assertThrows<IllegalStateException> {
            pairing.buildStage3Request()
        }
    }

    @Test
    fun `isBonded should be false initially`() {
        val pairing = LumipodPairing()
        assertFalse(pairing.isBonded())
    }

    @Test
    fun `isBonded should be true after complete flow`() {
        val pairing = pairingAwaitingCredentials()
        pairing.handleCredentialsResponse(credentialsResponse())
        pairing.buildStage3Request()
        assertTrue(pairing.isBonded())
    }

    @Test
    fun `deviceId and password should be null initially`() {
        val pairing = LumipodPairing()
        assertNull(pairing.deviceId)
        assertNull(pairing.password)
    }

    @Test
    fun `complete flow should match independently re-derived native offsets`() {
        val pairing = LumipodPairing()

        // Stage 1 — 64-byte payload: 32-byte ASCII-hex MD5(hostId) + 32-byte random nonce
        val s1 = pairing.buildStage1Request()
        assertEquals(64, s1.size)

        // Validation round trip (port 0x0D) — must be accepted (non-zero bytes 0x20..0x3F)
        // before the app ACKs on port 0x0E.
        val accepted = pairing.handleValidationResponse(acceptedValidationResponse())
        assertTrue(accepted)
        assertEquals(LumipodPairing.Stage.AWAITING_CREDENTIALS, pairing.currentStage)
        val ack = pairing.buildValidationAck()
        assertEquals(4, ack.size)

        // Credentials round trip (port 0x0E) — separate message from validation. deviceId at
        // `data+0x20` is independent-native-disassembly-confirmed; password as the first 32
        // bytes (non-overlapping with deviceId across the real, confirmed-exactly-64-byte
        // message) is the current best-evidence hypothesis as of 2026-08-06 — see
        // [LumipodPairing.handleCredentialsResponse] kdoc for why the previous "last 32 bytes"
        // formula was mathematically indistinguishable from this at 64 bytes and had to be
        // disambiguated by a live pairing attempt.
        val expectedDeviceId = ByteArray(32) { (0xA0 + it).toByte() }
        val expectedPassword = ByteArray(32) { (0xB0 + it).toByte() }
        pairing.handleCredentialsResponse(credentialsResponse(deviceIdFill = 0xA0, passwordFill = 0xB0))
        assertEquals(LumipodPairing.Stage.AWAITING_STAGE3, pairing.currentStage)
        assertArrayEquals(expectedDeviceId, pairing.deviceId)
        assertArrayEquals(expectedPassword, pairing.password)

        // Stage 3 (bond)
        val s3 = pairing.buildStage3Request()
        assertEquals(0, s3.size) // port and command are supplied by the outer envelope

        assertTrue(pairing.isBonded())
    }
}
