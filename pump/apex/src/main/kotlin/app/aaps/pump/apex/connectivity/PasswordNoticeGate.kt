package app.aaps.pump.apex.connectivity

/**
 * Cooldown gate for the WRONG_PUMP_PASSWORD notice.
 *
 * During the 2026-11-21 pump-side auth lockout the notice was re-posted on every failed
 * reconnect attempt — 858 times in two hours (field log). The message itself doesn't
 * change: once it is on screen, re-posting adds nothing until either the user fixes the
 * password or the cooldown lapses and the condition is still present.
 */
class PasswordNoticeGate(private val cooldownMs: Long = 30L * 60_000L) {

    private var lastPostedAt = Long.MIN_VALUE

    /** Returns true when the notice should be (re)posted at [now], and arms the cooldown. */
    fun tryPost(now: Long): Boolean {
        if (lastPostedAt != Long.MIN_VALUE && now - lastPostedAt < cooldownMs) return false
        lastPostedAt = now
        return true
    }
}
