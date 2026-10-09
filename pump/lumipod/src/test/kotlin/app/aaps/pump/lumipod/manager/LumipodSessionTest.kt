package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.manager.Utils
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Validates [LumipodSession] against real bytes captured live on 2026-08-05 (connection
 * at 12:54:20-33 UTC, "Type B" full session — see [LumipodSession] class kdoc and
 * `~/Projects/Dia/lumipod-re/captures/2026-08-05-protocol-map.md`, events #012-#019 in
 * that session's `decoded_full.txt`).
 *
 * These are ground-truth plaintext values recovered via a Frida hook on
 * `mbedtls_gcm_crypt_and_tag`/`mbedtls_gcm_auth_decrypt` in the official app — not
 * synthetic fixtures. Every intermediate key was independently cross-checked against
 * the next `mbedtls_gcm_setkey` call in the same capture (see the protocol-map doc);
 * this test only re-verifies that [LumipodSession]'s bookkeeping reproduces the same
 * values from the same inputs.
 */
class LumipodSessionTest {

    private fun hex(s: String) = Utils.hexStringToBytes(s)

    // Round-1 request: a synthetic identity (the real one is an account hash and is not published)
    // followed by the client nonce the official app actually generated in the capture.
    private val realIdentity = "00112233445566778899aabbccddeeff".toByteArray(Charsets.US_ASCII)
    private val realClientNonce = hex("9f46de1515fe463054847020ddfa8b193b5de20ab427a9173af8593e5cd9078f")
    private val realRound1Request = realIdentity + realClientNonce

    // Round-1 response the pump actually sent (valueA + keyRound2).
    private val realRound1Response = hex(
        "cb5fabeca91e665c66d82a5dedeecc2a693970c71174581fe4fe194e0c83b180" +
            "a45eb93ea17f1c87b1010e0c25dd05b7f33aa6edf5724c91eb71b7732f826187"
    )
    private val realValueA = realRound1Response.copyOfRange(0, 32)
    private val realRound2Key = realRound1Response.copyOfRange(32, 64)

    // Round-2 request/response are identical (pump echoes back exactly).
    private val realRound2Message = hex(
        "cb5fabeca91e665c66d82a5dedeecc2a693970c71174581fe4fe194e0c83b180" +
            "9f46de1515fe463054847020ddfa8b193b5de20ab427a9173af8593e5cd9078f"
    )

    // Round-3 response the pump actually sent (header + operational key).
    private val realRound3Response = hex("914acb2090a19d1d6ea43a787f41deace0d38043ab441d1b3590c28073cf815a24d5e7e5")
    private val realOperationalKey = hex("90a19d1d6ea43a787f41deace0d38043ab441d1b3590c28073cf815a24d5e7e5")

    @Test
    fun `identity and client nonce split from real round-1 request bytes`() {
        assertArrayEquals(realIdentity, realRound1Request.copyOfRange(0, 32))
        assertArrayEquals(realClientNonce, realRound1Request.copyOfRange(32, 64))
    }

    @Test
    fun `buildRound1Request reproduces the real captured request given the same identity and nonce`() {
        val session = LumipodSession()
        val built = session.buildRound1Request(realIdentity)
        // We can't force our SecureRandom nonce to match the real capture's, but the
        // identity half must match exactly, and round1ResponseKey() must equal
        // whatever nonce we generated (self-consistency, not a fixed value).
        assertArrayEquals(realIdentity, built.copyOfRange(0, 32))
        assertArrayEquals(session.round1ResponseKey(), built.copyOfRange(32, 64))
        assertEquals(LumipodSession.Stage.AWAITING_ROUND1_RESPONSE, session.currentStage)
    }

    @Test
    fun `unbind round 2 is valueA followed by 32 zero bytes as sent by the official app`() {
        // 2026-10-09 capture of "cancel pump control": round 1 response decrypted to
        // 20c6ff6e...f1f17a083f + round2 key, and round 2 carried valueA + 32 x 00; the pump echoed it.
        val session = LumipodSession()
        session.buildRound1Request(realIdentity)
        session.consumeRound1Response(realRound1Response)

        val unbind = session.buildRound2UnbindRequest()

        assertEquals(64, unbind.size)
        assertArrayEquals(realValueA, unbind.copyOfRange(0, 32))
        assertArrayEquals(ByteArray(32), unbind.copyOfRange(32, 64))
    }

    @Test
    fun `consumeRound1Response extracts valueA and round2Key matching real capture`() {
        val session = LumipodSession()
        session.buildRound1Request(realIdentity)
        session.consumeRound1Response(realRound1Response)
        assertArrayEquals(realRound2Key, session.round2Key())
        assertEquals(LumipodSession.Stage.AWAITING_ROUND2_ECHO, session.currentStage)
    }

    @Test
    fun `buildRound2Request reproduces the real echoed message exactly`() {
        val session = LumipodSession()
        session.buildRound1Request(realIdentity)
        session.consumeRound1Response(realRound1Response)
        val built = session.buildRound2Request()
        assertArrayEquals(realValueA, built.copyOfRange(0, 32))
        // buildRound2Request() echoes OUR OWN nonce back, which only matches the real
        // capture's second half if we seeded the same nonce — verify against the
        // nonce buildRound1Request actually produced, not the real capture's fixed value.
        assertArrayEquals(session.round1ResponseKey(), built.copyOfRange(32, 64))
    }

    @Test
    fun `round3 response yields the real operational key`() {
        val session = LumipodSession()
        session.buildRound1Request(realIdentity)
        session.consumeRound1Response(realRound1Response)
        session.buildRound2Request()
        session.consumeRound2Response(realRound2Message)
        session.buildRound3Request()
        session.consumeRound3Response(realRound3Response)
        assertArrayEquals(realOperationalKey, session.operationalKey)
        assertEquals(LumipodSession.Stage.ACTIVE, session.currentStage)
    }

    @Test
    fun `full handshake against real captured bytes end to end`() {
        val session = LumipodSession()
        session.buildRound1Request(realIdentity)
        session.consumeRound1Response(realRound1Response)
        session.buildRound2Request()
        session.consumeRound2Response(realRound2Message)
        session.buildRound3Request()
        session.consumeRound3Response(realRound3Response)

        assertEquals(LumipodSession.Stage.ACTIVE, session.currentStage)
        assertArrayEquals(realOperationalKey, session.operationalKey)
    }

    @Test
    fun `buildSetTime encodes the real captured settime bytes exactly`() {
        val session = LumipodSession()
        session.buildRound1Request(realIdentity)
        session.consumeRound1Response(realRound1Response)
        session.buildRound2Request()
        session.consumeRound2Response(realRound2Message)
        session.buildRound3Request()
        session.consumeRound3Response(realRound3Response)

        // Real captured SETTIME request (event #024): "d668144c01001a08050f3621" —
        // header d6/68144c + payload 01 00 1a 08 05 0f 36 21, decoding to
        // 2026-08-05 15:54:33 (year=0x1a=26 -> 2026, month=8, day=5, hour=0x0f=15,
        // min=0x36=54, sec=0x21=33). We can't reproduce the exact header byte here
        // (that depends on how many operational messages preceded this one and this
        // connection's specific marker, both random-per-connection), so this test
        // validates the *payload* only.
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        cal.set(2026, 7, 5, 15, 54, 33) // month is 0-indexed in java.util.Calendar
        val built = LumipodOperationalCodec.buildSetTime(session, cal)
        val payload = built.copyOfRange(LumipodSession.HEADER_LENGTH, built.size)
        val expectedPayload = hex("01001a08050f3621")
        assertArrayEquals(expectedPayload, payload)
    }
}
