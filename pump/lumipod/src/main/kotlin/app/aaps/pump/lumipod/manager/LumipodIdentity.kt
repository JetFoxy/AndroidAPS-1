package app.aaps.pump.lumipod.manager

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.lumipod.keys.LumipodStringKey

/**
 * Computes the 32-byte ASCII-hex identity sent in [LumipodSession] round 1.
 *
 * IMPORTANT (2026-08-07 correction): this is NOT `MD5(hostId)` computed at
 * runtime — that was a wrong guess and was verified wrong by directly decoding
 * the round-1 plaintext from a live Frida capture of the official app
 * (`mbedtls_gcm_crypt_and_tag` hooked directly at the native layer,
 * `~/Projects/Dia/lumipod-re/captures/official_bond_capture.log` line 26):
 * the real, pump-accepted identity is the literal 32-char ASCII-hex string
 * [DEFAULT_IDENTITY] below. `MD5("194ded0b75ac5ee5de1df26aea9c0549")` produces
 * `3aceb48bc2dfda7822c4f4cb89092cba`, which is a *different* value and the pump
 * silently rejects it (round-1 response decrypts to all-zero plaintext instead
 * of real key material — no exception, just a garbage handshake that fails
 * downstream at round 2). This exact value is reused identically across the
 * initial pairing handshake AND every subsequent reconnect for the same
 * account — there is no separate "pairing" identity vs. "reconnect" identity.
 */
object LumipodIdentity {

    /**
     * Real tester-account identity, confirmed accepted by the pump via direct
     * native-layer decode of a live official-app capture (2026-08-07). Not a
     * value to ship — see [app.aaps.pump.lumipod.manager.command.CmdLumipodSession]
     * for the plan to eventually replace this with a properly-registered account.
     */
    const val DEFAULT_IDENTITY: String = "2a2b54d18fe257a8345b61455e5f8373"

    fun compute(preferences: Preferences): ByteArray {
        val saved = preferences.get(LumipodStringKey.Identity)
        if (saved.isNotEmpty()) return saved.toByteArray(Charsets.US_ASCII)
        return DEFAULT_IDENTITY.toByteArray(Charsets.US_ASCII)
    }
}
