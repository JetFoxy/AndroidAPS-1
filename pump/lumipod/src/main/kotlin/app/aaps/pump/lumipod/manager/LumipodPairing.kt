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
 *    If accepted, app ACKs on port 0x0E ([buildValidationAck] — payload byte value `0x01`,
 *    confirmed 2026-07-28 via disassembly of `PumpSecurityController::handleCommand`'s
 *    accepted-validation branch: it writes a register holding the literal `1` into the 1-byte
 *    buffer passed to the send call, not `0x00` as originally guessed. That guess was tested
 *    against real hardware first: pump accepted stage-1, we ACKed with `0x00`, pump went silent
 *    for ~9.5s then force-disconnected (GATT status 19) without ever sending the port-0x0E
 *    credentials message — consistent with a rejected/ignored ACK).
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

    /** 32-byte ACK key extracted from validation response bytes 0x00..0x1F. */
    var ackKey: ByteArray? = null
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
    fun buildStage1Request(serialNumber: String = DEFAULT_HOST_ID): ByteArray {
        check(currentStage == Stage.INIT) { "Pairing must start from INIT stage, current=$currentStage" }
        currentStage = Stage.AWAITING_VALIDATION
        // Identity = 32 bytes of ASCII hex (MD5 of hostId), NOT SHA-256(SN).hex (64B).
        // Key derivation = SHA-256(nibble(SN)) via computeStage1Key(), used by caller.
        val hostIdDigestHex = MessageDigest.getInstance("MD5")
            .digest(serialNumber.toByteArray(Charsets.UTF_8))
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
        if (accepted) ackKey = data.copyOfRange(0, PAIR_DATA_LENGTH)
        currentStage = if (accepted) Stage.AWAITING_CREDENTIALS else Stage.REJECTED
        return accepted
    }

    /**
     * Build the ACK sent after a successful validation response, per native
     * `PumpSecurityController::handleCommand`'s port-0x0D accepted branch. Confirmed via
     * disassembly (2026-07-28): the branch reached only when validation bytes 0x20..0x3F are
     * non-zero writes the literal value `1` into the 1-byte stack buffer passed to the port-0x0E
     * send call — not `0x00`, which was the pre-real-hardware guess and confirmed wrong by a
     * real pairing attempt (pump accepted stage-1, then silently ignored a `0x00` ACK and
     * disconnected ~9.5s later without ever sending the credentials message).
     *
     * @return 1-byte inner packet.
     */
    fun buildValidationAck(): ByteArray {
        check(currentStage == Stage.AWAITING_CREDENTIALS) {
            "ACK requires AWAITING_CREDENTIALS, current=$currentStage"
        }
        return byteArrayOf(PORT_PAIR_RESPONSE, OP_ACKNOWLEDGE, PARAM_ZERO, ACK_VALUE)
    }

    /**
     * Process the decrypted port-0x0E credentials response from the pump — the message
     * carrying the actual deviceId/password, separate from the earlier validation response
     * (see class kdoc).
     *
     * **2026-08-06 update**: a live Frida capture of AAPS's own pairing attempt (after fixing
     * an unrelated chunk-reassembly bug in `CmdPairLumipod.decodeEquilPacket`, see
     * `LUMIPOD_REVIEW_43c4f3c20c_2026-08-06.md`) confirmed the real credentials response is
     * genuinely, exactly 64 bytes (`decodeModel()` chunk count and ciphertext length both
     * verified directly — not a reassembly truncation artifact). The previously-documented
     * `password = data[len-0x20 : len]` formula is therefore mathematically identical to
     * `deviceId = data[0x20 : 0x40]` for this real message length — round 3 (bond
     * confirmation) failed twice in a row with the pump going silent ~9-10s after the bond
     * request and disconnecting, the same signature as every other wrong-key guess in this
     * driver's history. Changed to the non-overlapping split (`password = data[0:0x20]`,
     * `deviceId = data[0x20:0x40]`, spanning the whole 64-byte message) as the more plausible
     * real layout — **not yet independently confirmed against a live capture of the official
     * app's own pairing** (that would be definitive; this is a logical best-guess from the
     * evidence above, next in line to test on real hardware).
     *
     * @param data decrypted inner payload. Must be at least [MIN_STAGE2_LENGTH] bytes:
     *             deviceId at [OFFSET_DEVICE_ID] (32 bytes), password as the first 32 bytes.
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
        password = data.copyOfRange(0, PAIR_DATA_LENGTH)
        currentStage = Stage.AWAITING_STAGE3
    }

    /**
     * Build the inner packet bytes for stage 3 (bond request).
     *
     * Per Frida trace (2026-08-07): `DevComm::send port=0xF op=0 param=9 len=0`
     * — the bond request has EMPTY data. DevSM/GCM encrypts 0 plaintext bytes
     * producing 64 bytes of GCM output (ciphertext + tag + DevSM overhead).
     *
     * @return empty byte array
     */
    fun buildStage3Request(): ByteArray {
        check(currentStage == Stage.AWAITING_STAGE3) {
            "Bond request requires AWAITING_STAGE3, current=$currentStage"
        }
        currentStage = Stage.BONDED
        return byteArrayOf()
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
        const val PORT_COMM: Byte = 0x01
        const val OP_EVENT: Byte = 0x00
        const val OP_ACKNOWLEDGE: Byte = 0x06
        const val PARAM_ZERO: Byte = 0x00
        const val ACK_VALUE: Byte = 0x01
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
         * MMKV key `"appLoginUserId"`) — this is a real, live-captured value, **not** a
         * placeholder.
         *
         * **2026-07-27 update**: static RE of the official app confirmed this field is genuinely
         * account-derived (recomputed on every connection, not a one-time pairing artifact) and
         * that the app's "unpair"/"delete account" flows never reset it pump-side (no BLE traffic
         * sent at all — see `lumipod_account_binding_confirmed_unpair_is_noop` memory). The
         * earlier 2026-07-11 capture used the developer's own RE-phone account and was rejected;
         * this value is a fresh capture (same Frida technique) from the tester's own account,
         * logged into the same rooted phone, immediately after they logged in with it — the
         * account structurally most likely to be the one that originally paired the physical
         * pump. Cross-confirmed two ways in the same capture (direct hook value + JWT `userId`
         * claim) and independently re-verified: `MD5(this value) == "3aceb48bc2dfda7822c4f4cb89092cba"`,
         * matching the raw bytes `PumpSecurityController.setHostAddress()` received in the same
         * capture. Real-hardware pairing result with this value not yet known.
         */
        const val DEFAULT_HOST_ID: String = "194ded0b75ac5ee5de1df26aea9c0549"

        private val SECURE_RANDOM = SecureRandom()

        /**
         * The stage-1 AES-256-GCM key. **NOT** a hardcoded constant — this is
         * SHA-256(nibble-decoded serial number). Confirmed via Frida hook on
         * `mbedtls_gcm_setkey` (2026-08-07, see BLE_AUTHORIZATION_ANALYSIS.md §14.7):
         * SN "D0067D" → nibble bytes [0x0D,0x00,0x00,0x06,0x07,0x0D] → SHA-256 →
         * 90f706fcdc8d4c1f343c15a96eab58462f6990d076441634b2f54f533c7f23d2.
         */
        fun computeStage1Key(serialNumber: String): ByteArray {
            val nibbles = serialNumber.uppercase().toCharArray().map { c ->
                c.digitToInt(16).toByte()
            }.toByteArray()
            return MessageDigest.getInstance("SHA-256").digest(nibbles)
        }

        /**
         * Identity bytes sent in stage-1 (first 32 bytes of 64B inner packet).
         * Mirrors the official app's `TS_SetConfig(128B config)` which contains
         * the SHA-256(SN) at offset 0x40.
         */
        fun computeIdentity(serialNumber: String): ByteArray {
            val hash = computeStage1Key(serialNumber)
            val hex = hash.joinToString("") { "%02x".format(it) }
            return hex.toByteArray(Charsets.US_ASCII)
        }

        // Hardcoded fallback for the test device D0067D — SHA-256 of its nibble-decoded SN.
        @Deprecated("Use computeStage1Key(serial) instead", ReplaceWith("computeStage1Key(serial)"))
        const val STAGE1_KEY_HEX: String =
            "90f706fcdc8d4c1f343c15a96eab58462f6990d076441634b2f54f533c7f23d2"
    }
}
