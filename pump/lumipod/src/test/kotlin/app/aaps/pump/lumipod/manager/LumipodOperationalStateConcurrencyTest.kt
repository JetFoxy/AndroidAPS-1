package app.aaps.pump.lumipod.manager

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * PLAN O.1a: [LumipodOperationalState] used to have no synchronization at all while being written
 * from four call sites across BLE callback threads, CommandQueue workers and the fill session's
 * worker (see the class's own kdoc for the bug history this caused). These tests would fail
 * against the pre-O.1a implementation and pass against the guarded one.
 *
 * PLAN O.1b (2026-09-02) converted the holder from a global `object` to an injected `@Singleton
 * class` -- a mechanical change with no locking or behavioural difference, so every test below
 * still exercises the exact same guarded code, just against a locally-constructed [state] instead
 * of reaching a global. [`two independently constructed instances never share session state`]
 * is the one test that is new here: it is the direct proof of what O.1b actually bought (the
 * lifetime is now visible in the types, not a process-wide global) -- it would have been
 * meaningless to write against the old `object`, since there could only ever be one instance.
 */
class LumipodOperationalStateConcurrencyTest {

    private val state = LumipodOperationalState()

    private fun buildActiveSession(): LumipodSession {
        val session = LumipodSession()
        session.buildRound1Request(ByteArray(LumipodSession.IDENTITY_LENGTH) { 0x41 })
        session.consumeRound1Response(ByteArray(64) { it.toByte() })
        session.buildRound2Request()
        session.consumeRound2Response(ByteArray(0))
        session.buildRound3Request()
        session.consumeRound3Response(ByteArray(36) { (it + 1).toByte() })
        return session
    }

    /**
     * Directly proves mutual exclusion: while any guarded operation holds the object's monitor,
     * [state.clear] must not be able to run concurrently. Against the
     * pre-O.1a object (no monitor taken anywhere), `clear()` would return immediately regardless
     * of the externally-held lock; against the guarded object it blocks until released.
     */
    @Test
    fun `clear cannot execute while another guarded operation holds the state monitor`() {
        state.clear()
        state.activate(buildActiveSession())

        val holderEntered = CountDownLatch(1)
        val holderMayRelease = CountDownLatch(1)
        val clearReturned = CountDownLatch(1)

        val holder = thread(start = true) {
            synchronized(state) {
                holderEntered.countDown()
                holderMayRelease.await(2, TimeUnit.SECONDS)
            }
        }
        assertTrue(holderEntered.await(2, TimeUnit.SECONDS), "holder never entered the monitor")

        val clearer = thread(start = true) {
            state.clear()
            clearReturned.countDown()
        }

        // Give clear() every chance to (wrongly) race ahead while the monitor is held elsewhere.
        assertFalse(
            clearReturned.await(200, TimeUnit.MILLISECONDS),
            "clear() must not complete while another operation holds the state monitor"
        )

        holderMayRelease.countDown()
        assertTrue(clearReturned.await(2, TimeUnit.SECONDS), "clear() must complete promptly once the monitor is released")
        holder.join(2000)
        clearer.join(2000)

        assertFalse(state.isActive)
    }

    /**
     * Concurrent `clear()` against an in-flight `encrypt()`/`decrypt()` cycle (the PLAN O.1a
     * acceptance test): an operation that starts against an active session must either complete
     * fully against that session, or fail cleanly with "No active session" -- never decrypt
     * against a torn or mismatched key, and never throw anything other than the expected
     * `IllegalStateException`.
     */
    @Test
    fun `concurrent clear cannot leave an in-flight encrypt-decrypt cycle with a torn or mixed session`() {
        val iterations = 500
        val plaintext = ByteArray(16) { it.toByte() }
        val anomalies = Collections.synchronizedList(mutableListOf<String>())

        repeat(iterations) { i ->
            state.clear()
            state.activate(buildActiveSession())

            val clearer = thread(start = true) { state.clear() }
            val worker = thread(start = true) {
                try {
                    val model = state.encrypt(plaintext)
                    try {
                        // decrypt() returns the raw AES-GCM plaintext, which is
                        // [seq][3B marker] + payload -- LumipodOperationalCodec.buildEnvelope's
                        // header, never stripped by decrypt() itself (unchanged existing
                        // behaviour). Only the tail must match what encrypt() was given.
                        val decrypted = state.decrypt(model)
                        val tail = decrypted.copyOfRange(decrypted.size - plaintext.size, decrypted.size)
                        if (decrypted.size != plaintext.size + 4 || !tail.contentEquals(plaintext)) {
                            anomalies.add("iteration $i: decrypted content did not match what was encrypted")
                        }
                    } catch (e: IllegalStateException) {
                        // Clean failure: clear() won the race between encrypt() and decrypt(). Acceptable.
                    }
                } catch (e: IllegalStateException) {
                    // Clean failure: clear() won the race before encrypt() even started. Acceptable.
                } catch (e: Exception) {
                    anomalies.add("iteration $i: unexpected ${e::class.simpleName}: ${e.message}")
                }
            }
            clearer.join(2000)
            worker.join(2000)
        }

        assertTrue(anomalies.isEmpty(), "unexpected anomalies: $anomalies")
    }

    /**
     * Concurrent `updateRunCode()`/`recordResponseFingerprint()` from multiple threads: every
     * value ever observed must be one of the exact, complete strings a thread actually wrote --
     * never a corrupted hybrid of two different writers' values.
     */
    @Test
    fun `concurrent updateRunCode and recordResponseFingerprint from multiple threads never observe a corrupted value`() {
        state.clear()
        state.activate(buildActiveSession())

        val threadCount = 8
        val itersPerThread = 200
        val ready = CountDownLatch(threadCount)
        val go = CountDownLatch(1)
        val done = CountDownLatch(threadCount)
        val anomalies = Collections.synchronizedList(mutableListOf<String>())
        val validRunCodes = (0 until threadCount).flatMap { t -> (0 until itersPerThread).map { i -> "T${t}I$i" } }.toSet()

        repeat(threadCount) { t ->
            thread(start = true) {
                ready.countDown()
                go.await(2, TimeUnit.SECONDS)
                repeat(itersPerThread) { i ->
                    val code = "T${t}I$i"
                    state.updateRunCode(code)
                    state.recordResponseFingerprint("tag-$code", "iv-$code")
                    val observed = state.runCode
                    if (observed !in validRunCodes) {
                        anomalies.add("saw corrupted runCode: '$observed'")
                    }
                }
                done.countDown()
            }
        }

        assertTrue(ready.await(2, TimeUnit.SECONDS), "worker threads never became ready")
        go.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS), "worker threads never finished")

        assertTrue(anomalies.isEmpty(), "unexpected anomalies: $anomalies")
        assertTrue(state.runCode in validRunCodes, "final runCode must be a well-formed value some thread wrote")
    }

    /**
     * PLAN O.1b's actual point, proven directly: [LumipodOperationalState] is no longer a process-
     * wide global. Two independently constructed instances (as Dagger would hand to two different
     * commands only if something were ever wired wrong, or as this test constructs deliberately)
     * must not be able to see or clear each other's session -- activating one and clearing the
     * other must leave the first one's session untouched. Against the pre-O.1b `object`, this
     * test would have been meaningless: there was only ever one instance to construct.
     */
    @Test
    fun `two independently constructed instances never share session state`() {
        val other = LumipodOperationalState()

        state.clear()
        state.activate(buildActiveSession())
        other.clear()

        assertTrue(state.isActive, "activating one instance must not be undone by clearing an unrelated one")
        assertFalse(other.isActive, "a freshly cleared instance must not inherit another instance's session")
    }
}
