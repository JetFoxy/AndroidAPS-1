package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.manager.EquilCmdModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Injected, singleton-scoped holder for the active [LumipodSession] (and the encryption key
 * inside it), the `runCode` protocol-chain token, and the fingerprint of the last response frame
 * consumed (used for stale-frame detection).
 *
 * ### Why every access here is guarded (PLAN O.1a, 2026-08-13)
 *
 * Before O.1a, this class was a global mutable `object` with **no synchronization at all** — no
 * `synchronized`, no `@Volatile`, no atomics — while its fields were written from four call sites
 * (`LumipodPumpPlugin`, `LumipodFillFragment`, `CmdLumipodSession`, `LumipodOperationalCmd`) across
 * BLE callback threads, CommandQueue workers, and the fill session's own worker thread.
 *
 * That was not a theoretical risk: it is the *actual root cause* underneath a week's worth of bugs
 * this driver shipped as separate, unrelated-looking symptoms — stale session state surviving a
 * reconnect, STALE_FRAME cascades, BAD_DECRYPT, and a broken `runCode` chain. Each was fixed as an
 * individual symptom before this was understood to be one underlying defect: mutable
 * per-connection state with no owner and no expressed lifetime.
 *
 * O.1a made every field read/write atomic and visible across threads (a single monitor guards
 * `activeSession`, `runCode` and the response fingerprint together), and made sure [clear] cannot
 * land *inside* an [encrypt]/[decrypt] call and hand a caller a half-updated view of the session:
 * an operation that starts against an active session either completes fully against that exact
 * session object, or fails cleanly with `"No active session"` — never a silent mix of two
 * sessions' state. All guarded work here ([encrypt], [decrypt], [getKey]) is pure, non-blocking
 * AES-GCM computation via [LumipodOperationalCodec] — never BLE I/O — so holding the monitor across
 * a full method body cannot deadlock against a BLE callback thread waiting on the same lock.
 *
 * ### PLAN O.1b (2026-09-02) — the `object` is gone
 *
 * This class used to be a global `object`; O.1b converts it to an injected `@Singleton class`
 * instead, wired through every call site that used to reach it as a global (~128 touch points,
 * per O.1's cost measurement). The point is not the synchronization above — O.1a already fixed the
 * actual race, and this pass changes no locking, no field, and no method body. The point is that
 * the session's lifetime is now visible in the types: a caller must be handed an instance (by
 * Dagger, scoped `@Singleton` exactly like before at runtime) rather than reaching a mutable global
 * from anywhere in the process. A multi-call sequence at a call site (e.g. `encrypt()` followed by
 * a separate read of [runCode]) is still not atomic *as a whole* — only each individual call into
 * this object is — same as before this pass; O.1b does not change that.
 */
@SingleIn(AppScope::class)
class LumipodOperationalState @Inject constructor() {

    private var backingSession: LumipodSession? = null
    private var backingRunCode: String = "0000"

    // Fingerprint (tag+iv) of the last response frame actually consumed, whether from round-3 of
    // the handshake or an operational command. The transport redelivers the same physical BLE
    // notification a second time ~150-300ms after every response (a harmless artifact within a
    // single command, which already guards against it via rspIndex/completed) -- but a fresh
    // LumipodOperationalCmd instance has no memory of the previous command's exchange, and its
    // port-byte check can't distinguish "genuinely new frame" from "stale redelivery" since every
    // chunk's leading bytes are identical framing, not a real routing tag. AES-GCM's IV is random
    // per encryption, so an exact tag+iv match is a reliable "this is the same physical message
    // I already decoded" signal, cheap to check before every decrypt attempt.
    private var backingLastResponseFingerprint: String? = null

    val activeSession: LumipodSession?
        get() = synchronized(this) { backingSession }

    val runCode: String
        get() = synchronized(this) { backingRunCode }

    val isActive: Boolean
        get() = synchronized(this) { backingSession?.currentStage == LumipodSession.Stage.ACTIVE }

    fun recordResponseFingerprint(tag: String, iv: String) {
        synchronized(this) {
            backingLastResponseFingerprint = "$tag:$iv"
        }
    }

    fun isStaleResponse(tag: String, iv: String): Boolean =
        synchronized(this) { backingLastResponseFingerprint == "$tag:$iv" }

    fun updateRunCode(code: String) {
        synchronized(this) {
            backingRunCode = code
        }
    }

    fun activate(session: LumipodSession) {
        synchronized(this) {
            check(session.currentStage == LumipodSession.Stage.ACTIVE) {
                "Session not active, current=${session.currentStage}"
            }
            backingSession = session
        }
    }

    fun clear() {
        synchronized(this) {
            backingSession = null
            backingRunCode = "0000"
            backingLastResponseFingerprint = null
        }
    }

    fun encrypt(plaintext: ByteArray): EquilCmdModel = synchronized(this) {
        val session = backingSession ?: error("No active session")
        val envelope = LumipodOperationalCodec.buildEnvelope(session, plaintext)
        LumipodOperationalCodec.encrypt(session, envelope)
    }

    fun decrypt(model: EquilCmdModel): ByteArray = synchronized(this) {
        val session = backingSession ?: error("No active session")
        LumipodOperationalCodec.decrypt(session, model)
    }

    fun getKey(): ByteArray = synchronized(this) {
        backingSession?.operationalKey ?: error("No active session")
    }
}
