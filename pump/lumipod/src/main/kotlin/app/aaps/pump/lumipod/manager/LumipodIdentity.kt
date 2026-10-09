package app.aaps.pump.lumipod.manager

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.lumipod.keys.LumipodStringKey
import java.security.SecureRandom

/**
 * The 32-byte ASCII-hex identity sent in round 1 of the session handshake ([LumipodSession]).
 *
 * The pump binds to the first identity it sees after being unbound, and from then on rejects every
 * other one by answering round 1 with an all-zero plaintext. The official app derives it from the
 * logged-in account, so a pump bound by the official app must first be released there ("cancel pump
 * control"); after that the identity is whatever this driver generates. There is no way to recover
 * a bound pump without the identity, so it is persisted before the first handshake and only removed
 * once the pump has acknowledged an unbind.
 */
object LumipodIdentity {

    private const val IDENTITY_RANDOM_BYTES = 16
    private val IDENTITY_FORMAT = Regex("[0-9a-f]{32}")

    /** The persisted identity, or null when this install has never paired (or has unbound). */
    fun saved(preferences: Preferences): ByteArray? =
        preferences.get(LumipodStringKey.Identity).takeIf { IDENTITY_FORMAT.matches(it) }?.toByteArray(Charsets.US_ASCII)

    /** The persisted identity, creating and persisting a new random one first when there is none. */
    fun getOrCreateForPairing(preferences: Preferences): ByteArray {
        saved(preferences)?.let { return it }
        val random = ByteArray(IDENTITY_RANDOM_BYTES).also { SecureRandom().nextBytes(it) }
        val hex = random.joinToString("") { "%02x".format(it) }
        preferences.put(LumipodStringKey.Identity, hex)
        return hex.toByteArray(Charsets.US_ASCII)
    }

    fun clear(preferences: Preferences) {
        preferences.remove(LumipodStringKey.Identity)
    }
}
