package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.manager.AESUtil
import app.aaps.pump.equil.manager.EquilCmdModel
import app.aaps.pump.equil.manager.Utils
import java.security.SecureRandom

/**
 * Lumipod **reconnect** session — the protocol used for every connection to an
 * *already-paired* pump, distinct from the one-time [LumipodPairing] handshake
 * (ports 0x0D/0x0E/0x0F, deviceId/password negotiation).
 *
 * Reverse-engineered from a live combined btsnoop + Frida hook capture on real
 * hardware (2026-08-05), hooking `mbedtls_gcm_crypt_and_tag`/`mbedtls_gcm_auth_decrypt`
 * in the official app's `libblecomm-lib.so`. Reproduced identically across 4+
 * independent connections in the same capture session (different per-connection
 * random material each time, identical structure). Raw artifacts, decoder script,
 * and the full byte-level analysis this class is built from:
 * `~/Projects/Dia/lumipod-re/captures/2026-08-05-protocol-map.md` and
 * `2026-08-05-handshake-findings.md` (outside this repo, not committed).
 *
 * ### Handshake (4 round trips, keys change every round)
 *
 * ```
 * round 1 (64B, no header):
 *   → identity(32B ASCII-hex) + clientNonce(32B random)     [key = STAGE1_KEY_HEX]
 *   ← valueA(32B) + keyRound2(32B)                          [key = clientNonce]
 *
 * round 2 (64B, no header, mutual confirm):
 *   → valueA(32B, echoed) + clientNonce(32B, echoed)        [key = keyRound2]
 *   ← identical echo back                                   [key = keyRound2]
 *
 * round 3 (36B, header now present):
 *   → [seq][marker3] + valueA(32B)                          [key = keyRound2]
 *   ← [seq][marker3] + operationalKey(32B)                  [key = keyRound2]
 *
 * operational phase (variable length, same header format):
 *   → [seq][marker3] + cmd + payload                        [key = operationalKey]
 *   ← [seq][marker3] + cmd + payload                        [key = operationalKey]
 * ```
 *
 * Each round's key is delivered *inside* the previous round's ciphertext, confirmed
 * byte-for-byte against the next `mbedtls_gcm_setkey` call in every captured session
 * — not inferred, directly observed. The [1B seq][3B marker] header only appears
 * from round 3 onward; rounds 1-2 are bare 64-byte encrypted blobs. The 3-byte
 * marker is fresh random per connection (not a fixed protocol constant — an earlier
 * single-session analysis wrongly assumed it was fixed).
 *
 * The 32-byte `identity` sent in round 1 is the hex-encoded MD5 of the user account
 * identifier — `MD5(userId).toHexString().toByteArray(ASCII)` — identical to the
 * value sent as stage-1 payload bytes 0-31 during pairing (see
 * [LumipodPairing.buildStage1Request]). Confirmed constant across every Type-B
 * reconnect in live captures (e.g. `2a2b54d18fe257a8345b61455e5f8373` is MD5 of
 * that capture's logged-in account; our pairing account's value is MD5 of
 * [LumipodPairing.DEFAULT_HOST_ID], a different 32-character hex string).
 * **Do not hardcode a specific identity value here** — this class takes it as a
 * parameter computed from the stored hostId.
 *
 * ### What this class deliberately does NOT do
 *
 * It is not wired into [app.aaps.pump.lumipod.LumipodPumpPlugin] or any BLE transport
 * yet, and provides no bolus/basal/history commands. Only the handshake and the
 * command *envelope* (header + confirmed opcode pairing) are implemented — dosing
 * command payload semantics were not observed with enough confidence in this capture
 * to implement safely. See [LumipodOperationalCodec] for what's covered.
 */
class LumipodSession {

    enum class Stage {
        INIT,
        AWAITING_ROUND1_RESPONSE,
        AWAITING_ROUND2_ECHO,
        AWAITING_ROUND3_RESPONSE,
        ACTIVE
    }

    var currentStage: Stage = Stage.INIT
        private set

    private var clientNonce: ByteArray? = null
    private var round2Key: ByteArray? = null
    private var echoedValueA: ByteArray? = null
    private var connectionMarker: ByteArray? = null
    private var requestSeq: Int = 0

    /** The 32-byte session key active once [currentStage] reaches [Stage.ACTIVE]. */
    var operationalKey: ByteArray? = null
        private set

    /**
     * Build round 1: `identity(32B) + clientNonce(32B)`, to be encrypted by the
     * caller with [LumipodPairing.STAGE1_KEY_HEX].
     *
     * @param identity 32-byte ASCII representation of [MD5]`(userId)`, the same value
     *                 sent as stage-1 payload bytes 0-31 during pairing.
     */
    fun buildRound1Request(identity: ByteArray): ByteArray {
        check(currentStage == Stage.INIT) { "Round 1 must start from INIT, current=$currentStage" }
        require(identity.size == IDENTITY_LENGTH) { "identity must be $IDENTITY_LENGTH bytes, got ${identity.size}" }
        val nonce = ByteArray(FIELD_LENGTH).also { SECURE_RANDOM.nextBytes(it) }
        clientNonce = nonce
        currentStage = Stage.AWAITING_ROUND1_RESPONSE
        return identity + nonce
    }

    /**
     * The key to decrypt round 1's response with — our own [clientNonce], per the
     * observed key schedule (see class kdoc). Call this before decrypting, then feed
     * the plaintext to [consumeRound1Response].
     */
    fun round1ResponseKey(): ByteArray =
        clientNonce ?: error("round1ResponseKey() called before buildRound1Request()")

    /**
     * Consume round 1's decrypted 64-byte response: `valueA(32B) + keyRound2(32B)`.
     */
    fun consumeRound1Response(plaintext: ByteArray) {
        check(currentStage == Stage.AWAITING_ROUND1_RESPONSE) { "Unexpected round-1 response in stage $currentStage" }
        require(plaintext.size == FIELD_LENGTH * 2) { "Round-1 response must be ${FIELD_LENGTH * 2} bytes, got ${plaintext.size}" }
        echoedValueA = plaintext.copyOfRange(0, FIELD_LENGTH)
        round2Key = plaintext.copyOfRange(FIELD_LENGTH, FIELD_LENGTH * 2)
        currentStage = Stage.AWAITING_ROUND2_ECHO
    }

    /** The key for round 2 (both directions) and round 3's request. */
    fun round2Key(): ByteArray = round2Key ?: error("round2Key() called before round 1 completed")

    /**
     * Build round 2: `valueA(32B, echoed from round 1) + clientNonce(32B, echoed
     * from our own round-1 request)`. Encrypt with [round2Key].
     */
    fun buildRound2Request(): ByteArray {
        check(currentStage == Stage.AWAITING_ROUND2_ECHO) { "Round 2 requires AWAITING_ROUND2_ECHO, current=$currentStage" }
        return echoedValueA!! + clientNonce!!
    }

    /**
     * Round 2 of the UNBIND handshake: `valueA(32B)` followed by 32 zero bytes instead of the
     * echoed client nonce. Captured 2026-10-09 from the official app's "Отменить контроль помпы":
     * rounds 1 and 2 only, the pump echoes this very payload back (its unbind acknowledgement),
     * and the host drops the link without ever sending round 3. After that the pump accepted a
     * different account's identity (the previous account was rejected with an all-zero round-1
     * response beforehand). Encrypt with [round2Key], like the normal round 2.
     */
    fun buildRound2UnbindRequest(): ByteArray {
        check(currentStage == Stage.AWAITING_ROUND2_ECHO) { "Round 2 requires AWAITING_ROUND2_ECHO, current=$currentStage" }
        return echoedValueA!! + ByteArray(FIELD_LENGTH)
    }

    /**
     * Consume round 2's echo — the pump mirrors our round-2 request exactly. This is
     * a mutual-confirmation step; caller should verify the decrypted bytes equal
     * [buildRound2Request]'s output (not enforced here since the caller already has
     * both values to compare).
     */
    fun consumeRound2Response(plaintext: ByteArray) {
        check(currentStage == Stage.AWAITING_ROUND2_ECHO) { "Unexpected round-2 response in stage $currentStage" }
        currentStage = Stage.AWAITING_ROUND3_RESPONSE
    }

    /**
     * Build round 3: `[seq][marker3] + valueA(32B)`. Encrypt with [round2Key]
     * (round 3's *request* still uses round 2's key — only the response introduces
     * the final operational key).
     *
     * Generates a fresh random 3-byte connection marker, reused as this session's
     * request-marker for every subsequent operational message.
     */
    fun buildRound3Request(): ByteArray {
        check(currentStage == Stage.AWAITING_ROUND3_RESPONSE) { "Round 3 requires AWAITING_ROUND3_RESPONSE, current=$currentStage" }
        val marker = ByteArray(MARKER_LENGTH).also { SECURE_RANDOM.nextBytes(it) }
        connectionMarker = marker
        requestSeq = SECURE_RANDOM.nextInt(256)
        val header = byteArrayOf(requestSeq.toByte()) + marker
        return header + echoedValueA!!
    }

    /**
     * Consume round 3's response: `[seq][marker3] + operationalKey(32B)`. The
     * header's marker is the *pump's* response-marker, independent of our own
     * request marker — both sides pick their own 3-byte marker for the connection.
     * On success, [currentStage] becomes [Stage.ACTIVE] and [operationalKey] is set.
     */
    fun consumeRound3Response(plaintext: ByteArray) {
        check(currentStage == Stage.AWAITING_ROUND3_RESPONSE) { "Unexpected round-3 response in stage $currentStage" }
        require(plaintext.size == HEADER_LENGTH + FIELD_LENGTH) {
            "Round-3 response must be ${HEADER_LENGTH + FIELD_LENGTH} bytes, got ${plaintext.size}"
        }
        operationalKey = plaintext.copyOfRange(HEADER_LENGTH, HEADER_LENGTH + FIELD_LENGTH)
        requestSeq = (requestSeq + 1) and 0xFF
        currentStage = Stage.ACTIVE
    }

    /** Next outgoing sequence byte for the operational phase; increments each call. */
    fun nextRequestSeq(): Int {
        check(currentStage == Stage.ACTIVE) { "Session not active, current=$currentStage" }
        val seq = requestSeq
        requestSeq = (requestSeq + 1) and 0xFF
        return seq
    }

    /** This connection's request marker, established during round 3. */
    fun requestMarker(): ByteArray =
        connectionMarker ?: error("requestMarker() called before round 3")

    companion object {
        const val IDENTITY_LENGTH: Int = 32
        const val FIELD_LENGTH: Int = 32
        const val MARKER_LENGTH: Int = 3
        const val HEADER_LENGTH: Int = 1 + MARKER_LENGTH

        private val SECURE_RANDOM = SecureRandom()
    }
}

/**
 * Operational-phase message envelope. Header: `[1B seq][3B marker][cmd][subtype][payload]`.
 *
 * | Request cmd | Meaning | Response cmd |
 * |---|---|---|
 * | `0x01` | SET (write) | `0x06` (ack) |
 * | `0x02` | GET (read/poll) | `0x05` (data) |
 *
 * All rate/dose values use [RATE_SCALE]: `stored = U × 160`.
 *
 * Wire ports are command-specific: [PORT_MODE] for GET_MODE, [PORT_CONTROL] for delivery and
 * pump-control commands, and [PORT_CONFIG] for time/history/configuration commands.
 *
 * ### Subtype map (from PumpOperation.java: operation & 0xFF)
 *
 * | Subtype | SET (01) | GET (02) |
 * |---|---|---|
 * | `0x00` | SETTIME `[YY MM DD HH MM SS]` | GET_MODE → run mode byte |
 * | `0x01` | - | GET_DEVICE_INFO → 24B entry |
 * | `0x02` | BASAL PROFILE `[48 × uint16le]` | GET_BASAL_PROFILE |
 * | `0x03` | BOLUS `[amount_u32][duration_halfsec_u32][8B zero]` | GET_BOLUS |
 * | `0x04` | TEMP BASAL `[total_dose_u32 × 160][duration_sec_u32]` | GET_TEMP_PROFILE |
 * | `0x05` | SET_SETTING `[26B config]` | GET_SETTING |
 * | `0x06` | SET_REWINDING `[param]` | - |
 * | `0x07` | SET_PRIMING | FILL POLL `[param_u32]` → `[progress_u32]` |
 * | `0x09` | - | GET_CAPACITY ← reservoir level |
 * | `0x0a` | BOLUS RATIO `[param][00][value][00]` | - |
 *
 * ### Confirmed payload formats
 *
 * **`01 02 [48 × uint16le]`** — BASAL PROFILE. 0.5 U/h → slot `0x0028` (40).
 *
 * **`01 03 [amount_u32][duration_halfsec_u32][8B zero]`** — BOLUS.
 * 1U=`0xA0`(160), 2U=`0x0140`(320). Duration = amount / 8 half-sec (e.g. 160/8=20=10s).
 *
 * **`01 04 [total_dose_u32 × 160][duration_sec_u32]`** — TEMP BASAL.
 * Total dose = rate(U/h) × hours. Cancel: both fields zero.
 *
 * **`01 0a [param_byte][00][value_byte][00]`** — BOLUS RATIO.
 * Parameter `01` = integer speed (value × 3 = U/min). Parameter `02` = fractional (1→1/2→1.5 U/min).
 * Source: native `PumpController.setBolusRatio(numerator, denominator)`.
 *
 * **`01 06 [param_u32]`** — REWINDING/PRIME. Starts the rewind-then-prime sequence.
 * Parameter `0xBB80` (48000) is the motor position target. After sending, poll
 * `02 01` for busy state, then `02 07` for fill progress. Captured live
 * 2026-08-06: `01 06 80 bb 00 00` triggered full rewind+prime flow.
 *
 * **`02 07 [param_u32]`** — FILL POLL. Response `05 07 [progress_u32]`.
 * Captured: progress `f5010000` (501) during active fill.
 */
object LumipodOperationalCodec {

    const val PORT_MODE: String = "0000"
    const val PORT_KEEPALIVE: String = "0101"
    const val PORT_CONTROL: String = "0404"
    const val PORT_CONFIG: String = "0505"

    const val CMD_SET: Byte = 0x01
    const val CMD_GET: Byte = 0x02
    const val CMD_DATA: Byte = 0x05
    const val CMD_ACK: Byte = 0x06
    const val SUBTYPE_TIME: Byte = 0x00
    const val SUBTYPE_DEVICE_INFO: Byte = 0x01
    const val SUBTYPE_BASAL_PROFILE: Byte = 0x02
    const val SUBTYPE_BOLUS: Byte = 0x03
    const val SUBTYPE_TEMP_BASAL: Byte = 0x04
    const val SUBTYPE_SETTING: Byte = 0x05
    const val SUBTYPE_REWINDING: Byte = 0x06
    const val SUBTYPE_PRIMING: Byte = 0x07
    const val SUBTYPE_CAPACITY: Byte = 0x09
    const val SUBTYPE_BOLUS_RATIO: Byte = 0x0a
    const val SUBTYPE_ALARM: Byte = 0x0b

    /**
     * SET_EVENT_CONFIRMED (PLAN P.7) — acknowledges the pump's own alarm latch. Byte-identical to
     * [SUBTYPE_BASAL_PROFILE]; the two are told apart **only by wire port**:
     * [SUBTYPE_BASAL_PROFILE] fires on [PORT_CONTROL] (`0404`) and writes a basal profile,
     * while this subtype MUST go out on [PORT_CONFIG] (`0505`). See
     * `app.aaps.pump.lumipod.manager.command.CmdEventConfirmSet`, whose `wirePort` and dedicated
     * port test exist specifically to keep this command off `0404`.
     */
    const val SUBTYPE_EVENT_CONFIRM: Byte = 0x02

    /**
     * SET_ADDRESS (PLAN R.1, 2026-09-04) — recovered from `PumpController::clearAddress()` /
     * `PumpController::setAddress()` in `libblecomm-lib.so` (nm -D + objdump, no capture): both
     * call the shared `BleController::send(port, op, param, data, len)` with identical
     * `(port=0x01, op=CMD_SET, param=0x03)` and a 6-byte payload — `setAddress()` fills it with
     * the pod's serial (`ByteUtils::snToBytes`), `clearAddress()` zeroes it. Byte-identical to
     * [SUBTYPE_BOLUS]; the two are told apart **only by wire port** — this one MUST go out on
     * [PORT_KEEPALIVE] (`0101`), never [PORT_CONTROL] (`0404`), same convention as
     * [SUBTYPE_EVENT_CONFIRM]/[SUBTYPE_BASAL_PROFILE] above.
     *
     * `clearAddress()`'s response is what the official app's `PumpModel.onMessagePump` (case
     * `operation == 5`) recognises as "pump unbind succeeded" — confirmed live 2026-09-04: a
     * captured "Отменить контроль помпы" tap sent exactly one such round before the pump's ACK
     * triggered that path. `BleController::unpair()` (a distinct, unrelated native symbol) is a
     * dead stub (`return 0xffff` unconditionally, no wire traffic at all) — the unpair *this*
     * driver's `CmdLumipodUnPair` used to target before this was recovered.
     */
    const val SUBTYPE_ADDRESS: Byte = 0x03
    /** Pump rates/doses are encoded as U × 160 (uint16 for basal slots, uint32 for TBR/bolus). */
    const val RATE_SCALE: Int = 160

    /** Prepend the `[seq][marker]` header to a command payload. */
    fun buildEnvelope(session: LumipodSession, payload: ByteArray): ByteArray {
        val seq = session.nextRequestSeq()
        return byteArrayOf(seq.toByte()) + session.requestMarker() + payload
    }

    /**
     * SETTIME: `01 00 [YY MM DD HH MM SS]`, plain binary (not BCD) year-since-2000.
     * Confirmed exact: captured bytes `1a 08 05 0f 36 21` decoded to 2026-08-05
     * 15:54:33 (MSK), matching real wall-clock time at the moment of capture to
     * within 1 second.
     */
    fun buildSetTime(session: LumipodSession, calendar: java.util.Calendar): ByteArray {
        val year = (calendar.get(java.util.Calendar.YEAR) - 2000).toByte()
        val month = (calendar.get(java.util.Calendar.MONTH) + 1).toByte()
        val day = calendar.get(java.util.Calendar.DAY_OF_MONTH).toByte()
        val hour = calendar.get(java.util.Calendar.HOUR_OF_DAY).toByte()
        val minute = calendar.get(java.util.Calendar.MINUTE).toByte()
        val second = calendar.get(java.util.Calendar.SECOND).toByte()
        val payload = byteArrayOf(CMD_SET, SUBTYPE_TIME, year, month, day, hour, minute, second)
        return buildEnvelope(session, payload)
    }

    /** Build bare SETTIME payload bytes (no envelope — caller wraps via [LumipodOperationalState]). */
    fun buildSetTimePayload(calendar: java.util.Calendar = java.util.Calendar.getInstance()): ByteArray {
        val year = (calendar.get(java.util.Calendar.YEAR) - 2000).toByte()
        val month = (calendar.get(java.util.Calendar.MONTH) + 1).toByte()
        val day = calendar.get(java.util.Calendar.DAY_OF_MONTH).toByte()
        val hour = calendar.get(java.util.Calendar.HOUR_OF_DAY).toByte()
        val minute = calendar.get(java.util.Calendar.MINUTE).toByte()
        val second = calendar.get(java.util.Calendar.SECOND).toByte()
        return byteArrayOf(CMD_SET, SUBTYPE_TIME, year, month, day, hour, minute, second)
    }
    fun encrypt(session: LumipodSession, plaintext: ByteArray): EquilCmdModel =
        AESUtil.aesEncrypt(session.operationalKey ?: error("Session not active"), plaintext)

    /** Decrypt an operational-phase ciphertext with the session's active key. */
    fun decrypt(session: LumipodSession, model: EquilCmdModel): ByteArray =
        Utils.hexStringToBytes(AESUtil.decrypt(model, session.operationalKey ?: error("Session not active")))
}
