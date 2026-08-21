package app.aaps.pump.apex.connectivity

import java.util.UUID

/**
 * Password/pairing handshake on a separate BLE service, found by decompiling a cross-compatible
 * vendor app ("Zhikai", `com.insulin.phone.app` — see AAPS memory
 * `apex_zhikai_app_protocol_match_aug21.md`). **Not wired into [ApexBluetooth] or `ApexService`**:
 * our target Apex/Blueberry pumps have connected and dosed successfully without ever touching
 * this service, so nothing currently indicates it's required for our hardware. Kept here, unused,
 * as groundwork for a future pump/firmware variant that turns out to need it.
 *
 * Zhikai's usage (`BSDevCmdManager.syncPassword()` / `updatePassword()` / `forceUpdatePassword()`):
 * - Write the 6-digit PIN, doubled, as raw ASCII bytes (default PIN "000000" → the 12 ASCII bytes
 *   "000000000000") to [WRITE_UUID].
 * - Response arrives on [NOTIFY_UUID] as a single byte, value 0-3. Exact meaning of each code is
 *   unconfirmed from the decompile alone (presumably 0=ok, 1-3=distinct error/retry states).
 */
object PasswordAuth {
    val SERVICE_UUID: UUID = UUID.fromString("0000FFC0-0000-1000-8000-00805F9B34FB")
    val WRITE_UUID: UUID = UUID.fromString("0000FFC1-0000-1000-8000-00805F9B34FB")
    val NOTIFY_UUID: UUID = UUID.fromString("0000FFC2-0000-1000-8000-00805F9B34FB")

    const val DEFAULT_PIN = "000000"

    /** Build the write payload for [pin] — sent doubled, as raw ASCII, not hex- or unit-scaled. */
    fun buildPayload(pin: String = DEFAULT_PIN): ByteArray = (pin + pin).toByteArray(Charsets.US_ASCII)

    /** Parse a password-service notification. Returns the raw status code (0-3), or null if the
     *  payload isn't shaped like one — Zhikai's own parser gates on `size == 1`. */
    fun parseResponse(data: ByteArray): Int? = data.singleOrNull()?.toInt()
}
