package app.aaps.pump.lumipod.manager

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Lumipod pairing state machine — 4 BLE round trips.
 *
 * Reverse-engineered from libblecomm-lib.so (ARM64). The pump (not the app) generates the
 * 32-byte deviceId and 32-byte password. Independent native disassembly of
 * `PumpSecurityController::handleCommand` found this is **not** a single validate+extract
 * step (as originally documented in LUMIPOD_PROTOCOL_COMPARISON.md §19.2.3) but two distinct
 * native branches:
 * - port 0x0D, op 7: validates the pump's response has non-zero bytes 0x20..0x3F, then the
 *   app ACKs on port 0x0E. Does **not** extract deviceId/password.
 * - port 0x0E, gated on internal state `==4` (reached only after the app's ACK): this is
 *   where deviceId (offset 0x20, 32 bytes) and password (last 32 bytes) are actually copied
 *   out. A **separate** message from the port-0x0D validation response.
 *
 * Round trips:
 * 1. App sends stage-1 request on port 0x0D (subcmd 7): 32-byte ASCII-hex MD5(hostId) +
 *    32-byte random nonce, see [buildStage1Request] kdoc.
 * 2. Pump replies on port 0x0D; app validates bytes 0x20..0x3F non-zero
 *    ([handleValidationResponse]). All-zero mirrors Equil's own `CmdPair.ERROR_PWD`
 *    convention (all-zero = pump rejected the request) — not a decode bug, a real outcome.
 *    If accepted, app ACKs on port 0x0E ([buildValidationAck] — exact ACK payload format not
 *    confirmed beyond "1 byte" per doc §19.2.3, best available guess pending real-hardware
 *    confirmation).
 * 3. Pump replies on port 0x0E with the real deviceId/password
 *    ([handleCredentialsResponse]).
 * 4. App sends bond request on port 0x0F (subcmd 9).
 *
 * See LUMIPOD_PROTOCOL_COMPARISON.md §19.2 for the (partially superseded, see above) original
 * byte-level spec.
 */
class LumipodPairing {

    enum class Stage {
        /** Before any BLE traffic. */
        INIT,
        /** Stage-1 request sent; awaiting the pump's port-0x0D validation response. */
        AWAITING_VALIDATION,
        /** Validation accepted, ACK sent; awaiting the pump's port-0x0E credentials response. */
        AWAITING_CREDENTIALS,
        /** Credentials received; ready to bond. */
        AWAITING_STAGE3,
        /** Bond confirmed; security context active. */
        BONDED,
        /** Pump rejected the stage-1 request (all-zero validation response). Terminal. */
        REJECTED
    }

    var currentStage: Stage = Stage.INIT
        private set

    /** 32-byte device identifier negotiated during the credentials round trip. */
    var deviceId: ByteArray? = null
        private set

    /** 32-byte session password negotiated during the credentials round trip. */
    var password: ByteArray? = null
        private set

    /** 32-byte random nonce sent in stage 1; reused as the key for decrypting pump responses. */
    var stage1Nonce: ByteArray? = null
        private set

    /**
     * Build the 64-byte stage-1 plaintext.
     *
     * The caller (e.g. [CmdPairLumipod]) must wrap these bytes in AES-GCM
     * encryption and BLE 16-byte framing via [EquilPacketCodec].
     *
     * Structure confirmed via live Frida capture of `DevSM_Encode` in the official app's
     * `libblecomm-lib.so` (7 real pairing attempts, see memory
     * `lumipod_stage1_payload_structure_confirmed.md`):
     * - bytes 0-31: ASCII-hex text of an MD5 digest. The real app hashes a persistent
     *   Google/Samsung account-derived user ID here (`setHostAddress(MD5(userID).bytes)`,
     *   per static RE) — AAPS has no equivalent, so [hostId] is a placeholder. **Real-hardware
     *   evidence as of 2026-07-11**: a pairing attempt with the `DEFAULT_HOST_ID` placeholder
     *   got a real (successfully GCM-authenticated) all-zero validation response from the
     *   pump — i.e. rejected — consistent with (though not proof of) this field being
     *   strictly validated against a real registered account.
     * - bytes 32-63: a fresh random nonce. Confirmed empirically: this exact byte range was
     *   all-zero in `DevSM_Encode`'s entry-time memory dump and populated only on exit, and
     *   4 captures showed 0/32 matching byte positions between any pair — the signature of a
     *   CSPRNG nonce, not a derived value. [SecureRandom] is used here to match.
     *
     * @param hostId placeholder input hashed into bytes 0-31; see kdoc above.
     * @return 64-byte inner packet.
     */
    fun buildStage1Request(hostId: String = DEFAULT_HOST_ID): ByteArray {
        check(currentStage == Stage.INIT) { "Pairing must start from INIT stage, current=$currentStage" }
        currentStage = Stage.AWAITING_VALIDATION
        val hostIdDigestHex = MessageDigest.getInstance("MD5")
            .digest(hostId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val hostIdBytes = hostIdDigestHex.toByteArray(Charsets.US_ASCII)
        val nonce = ByteArray(STAGE1_NONCE_LENGTH).also { SECURE_RANDOM.nextBytes(it) }
        stage1Nonce = nonce.copyOf()
        return hostIdBytes + nonce
    }

    /**
     * Validate the pump's port-0x0D response to the stage-1 request.
     *
     * @param data decrypted inner payload. Must be at least [MIN_STAGE2_LENGTH] bytes.
     * @return `true` if the pump accepted the request (transitions to
     *   [Stage.AWAITING_CREDENTIALS]; caller should send [buildValidationAck] next), `false`
     *   if the pump rejected it (all-zero bytes 0x20..0x3F; transitions to [Stage.REJECTED],
     *   terminal — caller should stop, no ACK is expected in this case).
     * @throws IllegalArgumentException if the response is shorter than [MIN_STAGE2_LENGTH]
     *   (a genuine protocol-mismatch error, distinct from a normal pump-side rejection).
     */
    fun handleValidationResponse(data: ByteArray): Boolean {
        check(currentStage == Stage.AWAITING_VALIDATION) {
            "Unexpected validation response in stage $currentStage"
        }
        require(data.size >= MIN_STAGE2_LENGTH) {
            "Validation response must be at least $MIN_STAGE2_LENGTH bytes, got ${data.size}"
        }
        val marker = data.copyOfRange(OFFSET_DEVICE_ID, OFFSET_DEVICE_ID + PAIR_DATA_LENGTH)
        val accepted = marker.any { it != 0x00.toByte() }
        currentStage = if (accepted) Stage.AWAITING_CREDENTIALS else Stage.REJECTED
        return accepted
    }

    /**
     * Build the ACK sent after a successful validation response, per native
     * `PumpSecurityController::handleCommand`'s port-0x0D branch ("sends an ACK on port
     * 0x0E" per doc §19.2.3). Exact ACK payload was not resolved by static disassembly beyond
     * "1 byte" — a single zero byte is the best available guess pending real-hardware
     * confirmation.
     *
     * @return 1-byte inner packet.
     */
    fun buildValidationAck(): ByteArray {
        check(currentStage == Stage.AWAITING_CREDENTIALS) {
            "ACK requires AWAITING_CREDENTIALS, current=$currentStage"
        }
        return byteArrayOf(0x00)
    }

    /**
     * Process the decrypted port-0x0E credentials response from the pump — the message
     * carrying the actual deviceId/password, separate from the earlier validation response
     * (see class kdoc).
     *
     * @param data decrypted inner payload. Must be at least [MIN_STAGE2_LENGTH] bytes:
     *             deviceId at [OFFSET_DEVICE_ID] (32 bytes), negotiated password as the
     *             **last** 32 bytes of the buffer (id and key are read relative to offset
     *             `0x20` and `len-0x20` respectively, not a fixed total size).
     * @throws IllegalArgumentException if validation fails (too short or zero deviceId — at
     *   this point in the handshake an all-zero deviceId is an unexpected protocol error, not
     *   a normal rejection outcome, since the pump already accepted the request at the
     *   validation step).
     */
    fun handleCredentialsResponse(data: ByteArray) {
        check(currentStage == Stage.AWAITING_CREDENTIALS) {
            "Unexpected credentials response in stage $currentStage"
        }
        require(data.size >= MIN_STAGE2_LENGTH) {
            "Credentials response must be at least $MIN_STAGE2_LENGTH bytes, got ${data.size}"
        }

        val responseDeviceId = data.copyOfRange(OFFSET_DEVICE_ID, OFFSET_DEVICE_ID + PAIR_DATA_LENGTH)
        require(responseDeviceId.any { it != 0x00.toByte() }) {
            "Credentials response deviceId is all zero after an accepted validation — unexpected protocol mismatch"
        }

        deviceId = responseDeviceId
        password = data.copyOfRange(data.size - PAIR_DATA_LENGTH, data.size)
        currentStage = Stage.AWAITING_STAGE3
    }

    /**
     * Build the inner packet bytes for stage 3 (bond request).
     *
     * @return 2-byte inner packet: `[port=0x0F, subcmd=0x09]`
     */
    fun buildStage3Request(): ByteArray {
        check(currentStage == Stage.AWAITING_STAGE3) {
            "Bond request requires AWAITING_STAGE3, current=$currentStage"
        }
        currentStage = Stage.BONDED
        return byteArrayOf(PORT_BOND, SUBCMD_BOND)
    }

    /** Returns `true` once all stages completed successfully. */
    fun isBonded(): Boolean = currentStage == Stage.BONDED

    /** Returns `true` if the pump rejected the stage-1 request (see [handleValidationResponse]). */
    fun isRejected(): Boolean = currentStage == Stage.REJECTED

    companion object {
        const val PORT_PAIR_REQUEST: Byte = 0x0D
        const val PORT_PAIR_RESPONSE: Byte = 0x0E
        const val PORT_BOND: Byte = 0x0F
        const val SUBCMD_PAIR: Byte = 0x07
        const val SUBCMD_BOND: Byte = 0x09
        const val PAIR_DATA_LENGTH: Int = 32

        /**
         * deviceId offset in both the validation-marker and credentials response. Confirmed
         * via independent native disassembly of `PumpSecurityController::handleCommand`
         * (port 0x0E branch, state==4): `memcpy(id, data+0x20, 0x20)`. Previously `0x00` —
         * that was wrong, disproven against the .so; the earlier value was an unverified guess.
         */
        const val OFFSET_DEVICE_ID: Int = 0x20

        /**
         * Minimum response length for both the validation and credentials round trips.
         * Native code reads deviceId from `data+0x20` and password from `data+len-0x20`
         * using the *actual* received length, not a fixed total — so the response is not
         * necessarily exactly 64 bytes (if it were, deviceId and password ranges would
         * collide). 64 is the floor needed for the deviceId read to be in-bounds.
         */
        const val MIN_STAGE2_LENGTH: Int = PAIR_DATA_LENGTH * 2

        /** Length in bytes of the random nonce forming the second half of the stage-1 payload. */
        const val STAGE1_NONCE_LENGTH: Int = 32

        /**
         * Input hashed into stage-1 payload bytes 0-31 by [buildStage1Request]. The real app
         * hashes a persistent per-account `appLoginUserId` here (`AppPumpManager.getUserID()`,
         * MMKV key `"appLoginUserId"`) — this is a real, live-captured value (2026-07-11, Frida
         * hook on `SaveUtils.getString()` in the official app, cross-confirmed against the
         * `userId` claim embedded in that same session's JWT auth token), **not** a placeholder.
         *
         * Captured from one specific test account (on the developer's own RE phone) — it is NOT
         * yet confirmed whether the pump validates this field against the SPECIFIC account that
         * originally registered/paired it, or just checks the field is present and correctly
         * shaped. If pairing still fails with this real value, that would be strong evidence the
         * pump requires the tester's OWN account's `appLoginUserId` specifically (same capture
         * procedure, repeated on whichever phone/account the physical pump is actually
         * registered to).
         */
        const val DEFAULT_HOST_ID: String = "c6bc7ce0f25601574cc465c6e7d90302"

        private val SECURE_RANDOM = SecureRandom()

        /**
         * Stage-1 AES-256-GCM key. Confirmed via a live Frida hook on `mbedtls_gcm_setkey` in
         * the official app's `libblecomm-lib.so` during real pairing attempts (identical across
         * 7 separate encrypted messages across two capture sessions) — this is a hardcoded
         * constant baked into the app binary, not derived from the user's password or the pump
         * serial. See memory `lumipod_stage1_key_recovered.md` for the capture method and raw
         * log.
         *
         * Also confirmed on 2026-07-11 to be the correct key for decrypting the pump's *reply*
         * (not just encrypting our request): a real port-0x0D validation response was
         * successfully AES-GCM-authenticated using [stage1Nonce] as the key (tag verification
         * would have thrown on a wrong key) — see memory
         * `lumipod_pairing_2step_handshake_gap.md`.
         */
        const val STAGE1_KEY_HEX: String =
            "90f706fcdc8d4c1f343c15a96eab58462f6990d076441634b2f54f533c7f23d2"
    }
}
