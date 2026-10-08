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

    // ---- Setting a new password (control frame 35/A1/35) --------------------------------------
    //
    // The payload is six bytes, each a single decimal digit, spelling out the new password **plus
    // 65536**. From PROTOCOL.md, confirmed on two captured changes against photographs of the
    // pump's status screen taken right afterwards:
    //
    //     payload 05 05 03 01 04 09  ->  digits 553149  ->  553149 - 65536 = 487613, shown by the pump
    //
    // Nothing establishes what the pump does when the sum exceeds six digits, so [isSettablePin]
    // refuses those outright rather than guessing: a wrong guess sets a password we cannot predict,
    // and the pump would then be reachable only by reading `B/P` off its own screen.

    /** The constant the pump adds. Confirmed exactly, on two separate captured changes. */
    const val PASSWORD_WRITE_OFFSET = 65536

    /** Lowest PIN worth setting — below this the pump would display leading zeroes. */
    const val MIN_SETTABLE_PIN = 100000

    /** Highest PIN whose `+ PASSWORD_WRITE_OFFSET` still fits in six digits: 934463. */
    const val MAX_SETTABLE_PIN = 999999 - PASSWORD_WRITE_OFFSET

    /**
     * Whether [pin] is one this driver is willing to write. Excludes [DEFAULT_PIN] deliberately:
     * the driver treats "still on the default" as its signal that a pump is unclaimed, so setting
     * the default as a password would erase that distinction.
     */
    fun isSettablePin(pin: String): Boolean {
        if (pin.length != PIN_LENGTH || !pin.all { it.isDigit() }) return false
        val value = pin.toIntOrNull() ?: return false
        return value in MIN_SETTABLE_PIN..MAX_SETTABLE_PIN
    }

    /**
     * Build the six-byte payload of `35/A1/35` that sets [pin] as the pump's password.
     *
     * @throws IllegalArgumentException if [pin] is not [isSettablePin] — callers must check first;
     *         writing an out-of-range value would set a password nobody can predict.
     */
    fun encodeNewPasswordPayload(pin: String): ByteArray {
        require(isSettablePin(pin)) { "PIN is not settable: length/range/default check failed" }
        return encodeRaw(pin.toInt())
    }

    /**
     * Payload that switches the pump's Bluetooth authorisation **off** — it clears the `B/P` entry
     * from the pump's own menu and stops it demanding a password at all. Reported by the tester who
     * reverse-engineered the official client, after users who had set a password of their own tried
     * to return to `000000` and found authorisation gone.
     *
     * Kept as its own function rather than folded into [encodeNewPasswordPayload], which refuses
     * [DEFAULT_PIN]: turning authorisation off is a deliberate act and must never be something a
     * stray `000000` left in the password field can trigger.
     */
    fun encodeDisablePayload(): ByteArray = encodeRaw(0)

    private fun encodeRaw(pin: Int): ByteArray =
        (pin + PASSWORD_WRITE_OFFSET).toString().padStart(PIN_LENGTH, '0')
            .map { (it - '0').toByte() }.toByteArray()

    /**
     * The other password [pin]'s own change write could plausibly have landed as.
     *
     * [encodeNewPasswordPayload] sends `pin + PASSWORD_WRITE_OFFSET` as six decimal digits,
     * confirmed against two captured changes to come back out as `pin` on the pump's own screen —
     * i.e. the pump subtracts the offset back off. If a pump's firmware instead stored that wire
     * payload *verbatim* as the new password (never subtracting), the password it actually holds
     * is the digit-string that was sent, not [pin]. Nothing has captured this happening on an Apex
     * pump; this exists only as a fallback to try once, cheaply, before giving up and asking the
     * user to read `B/P` off the pump's own screen — see the caller in `ApexBluetooth.onAuthVerdict`.
     */
    fun literalCandidate(pin: String): String {
        val value = normalisePin(pin).toInt()
        return (value + PASSWORD_WRITE_OFFSET).toString().padStart(PIN_LENGTH, '0')
    }

    /**
     * A fresh password in the settable range. The official client picks its value the same way —
     * the user never chooses it — and the pump then shows the result as `B/P` on its own screen,
     * which is what makes an automatically-set password recoverable rather than a lockout.
     */
    fun generatePin(random: java.util.Random = java.util.Random()): String =
        (MIN_SETTABLE_PIN + random.nextInt(MAX_SETTABLE_PIN - MIN_SETTABLE_PIN + 1)).toString()
}
