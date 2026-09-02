package app.aaps.pump.apex.connectivity

import java.util.UUID

/**
 * The pump's Bluetooth-password handshake, on vendor service `0xFFC0`.
 *
 * When the pump has its password requirement switched on it refuses the CCCD write that enables
 * notifications on `0xFFE4` with `0x03 Write Not Permitted`, and since nothing can be received
 * without notifications that single refusal stops the protocol dead. The pump does not refuse the
 * connection and answers service discovery normally, which is what makes the failure look like an
 * ordinary communication problem — see the 2026-09-01 field log, 174 refusals in a row.
 *
 * The sequence, which must complete **before** subscribing to `0xFFE4`:
 * ```
 * subscribe to 0xFFC2 (write its CCCD)
 * write 0xFFC1 = the six-digit password, repeated, as twelve ASCII bytes
 * notify 0xFFC2 = 0x00 accepted / 0x01 rejected
 * only now: subscribe to 0xFFE4
 * ```
 *
 * Authorisation is per **connection**, not a lasting binding — every reconnect redoes it — and it
 * is not Bluetooth pairing: the pump answers SMP with `Pairing Not Supported` and there is no
 * bonding and no link encryption at any point.
 *
 * Source: `PROTOCOL.md`, "Connection authorisation", from bench-pump HCI captures.
 */
object PasswordAuth {

    val SERVICE_UUID: UUID = UUID.fromString("0000FFC0-0000-1000-8000-00805F9B34FB")
    val WRITE_UUID: UUID = UUID.fromString("0000FFC1-0000-1000-8000-00805F9B34FB")
    val NOTIFY_UUID: UUID = UUID.fromString("0000FFC2-0000-1000-8000-00805F9B34FB")

    /**
     * The password a pump carries until something changes it, and what the official client sends
     * on its own first connection. Sending the handshake unconditionally with this default is
     * therefore safe on a pump nobody has claimed, which is why there is no "protection enabled"
     * toggle.
     *
     * **How a pump stops being on this default** (from the tester who reverse-engineered the
     * official client, and consistent with `PROTOCOL.md`): the official client connects with
     * `000000`, then writes a password *of its own choosing* via the control frame `35/A1/35` —
     * the user never picks it, which is why it looks random. From then on the pump displays it as
     * `B/P: <six digits>` on its own status screen and demands it on every connection.
     *
     * So a pump that has ever been paired with the official app will reject this default, and the
     * only place its real password exists is the pump's own screen — it is never transmitted by
     * the pump over the air. That is what the settings field is for, and why a rejection while
     * sending this default is reported as "read B/P off the pump" rather than "wrong password".
     *
     * This driver never sends `35/A1/35`. Changing the password belongs to the official client,
     * and its opcode neighbour `0x32` rewrites the whole settings block — including the maximum
     * bolus and the maximum basal rate.
     */
    const val DEFAULT_PIN = "000000"

    const val PIN_LENGTH = 6

    enum class Verdict {
        /** `0x00` — the link may now subscribe to `0xFFE4`. */
        ACCEPTED,

        /** A single byte that is not `0x00`. `0x01` is the confirmed rejection code. */
        REJECTED,

        /** Not shaped like a verdict at all (not exactly one byte); treated as a failure. */
        MALFORMED
    }

    /**
     * Coerce a user-entered value into something sendable. A pump password is always six digits,
     * so anything else is a typo or an empty preference; falling back to [DEFAULT_PIN] means such
     * a pump still connects if it has no password set, instead of writing malformed bytes.
     */
    fun normalisePin(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.length == PIN_LENGTH && trimmed.all { it.isDigit() }) trimmed else DEFAULT_PIN
    }

    /** The twelve ASCII bytes written to [WRITE_UUID]: the six digits, repeated. */
    fun buildPayload(pin: String = DEFAULT_PIN): ByteArray =
        normalisePin(pin).let { it + it }.toByteArray(Charsets.US_ASCII)

    /** Read the answer notified on [NOTIFY_UUID]. */
    fun parseVerdict(data: ByteArray): Verdict = when (data.singleOrNull()?.toInt()) {
        null -> Verdict.MALFORMED
        0    -> Verdict.ACCEPTED
        else -> Verdict.REJECTED
    }

    /**
     * Whether the handshake is worth attempting for a pinned firmware preference.
     *
     * Authorisation exists only in firmware 1.1.1.0 / protocol 4.12. When the user has pinned an
     * older firmware, attempting it would stall connections that work today, so it is skipped.
     * With [FirmwareVersion.AUTO] — the default — the version is not knowable at handshake time
     * (`Get Version` needs the very notifications this handshake unlocks), so the attempt goes
     * ahead and the pump's own `FFC0` service, plus the caller's watchdog, decide the outcome.
     */
    fun protocolMayRequireAuth(pinned: FirmwareVersion): Boolean =
        pinned == FirmwareVersion.AUTO || pinned.protocolVersion == ProtocolVersion.PROTO_4_12
}
