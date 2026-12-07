package app.aaps.plugins.source.libre2

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.io.IOException

internal enum class Libre2Status {
    STOPPED, CONNECTING, STREAMING, ERROR
}

/**
 * Owns the BLE link and the saved decoder state. Every state transition and every frame runs on
 * [handler]; only the glucose write leaves that thread.
 */
internal class Libre2Client(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
    private val store: Libre2Store,
    private val persistenceLayer: PersistenceLayer,
    private val preferences: Preferences,
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    private val handlerThread = HandlerThread("Libre2Client").apply { start() }
    private val handler = Handler(handlerThread.looper)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val reconnect = Runnable { connect() }

    private var session: Libre2BleSession? = null
    private var state: ByteArray? = null
    private var pairing: Libre2Pairing? = null
    private var enabled = false
    private var closedAt = 0L
    private var lastEmittedMinute = -1
    private var needsPairing = false
    private var loginFailures = 0

    @Volatile
    var status: Libre2Status = Libre2Status.STOPPED
        private set

    fun start() = handler.post {
        if (enabled) return@post
        enabled = true
        needsPairing = false
        Libre2Provisioning.submitted = { adopt(it) }
        pairing = store.pairing()
        state = store.loadState()
        connect()
    }

    fun stop() = handler.post {
        enabled = false
        loginFailures = 0
        Libre2Provisioning.submitted = null
        handler.removeCallbacks(reconnect)
        close()
        status = Libre2Status.STOPPED
    }

    /** A sensor was just provisioned over NFC; take it over without waiting for a plugin restart. */
    private fun adopt(provisioned: Libre2Provisioned) = handler.post {
        val adopted = Libre2Pairing(
            uid = provisioned.uid,
            patchInfo = provisioned.patchInfo,
            auth = provisioned.auth,
            generation2 = provisioned.generation2,
            enabledAtSeconds = provisioned.enabledAtSeconds,
            sensorStartSeconds = provisioned.sensorStartSeconds,
            address = provisioned.address,
        )
        store.savePairing(adopted)
        store.saveState(provisioned.state)
        store.resetUnlockCounter()
        needsPairing = false
        loginFailures = 0
        pairing = adopted
        state = provisioned.state
        lastEmittedMinute = -1
        handler.removeCallbacks(reconnect)
        close()
        if (enabled) connect()
    }

    fun reconnectNow() = handler.post {
        needsPairing = false
        handler.removeCallbacks(reconnect)
        close()
        if (enabled) connect()
    }

    fun clearPairing() = handler.post {
        close()
        store.clearPairing()
        store.clearState()
        pairing = null
        state = null
    }

    private fun connect() {
        if (!enabled) return
        if (needsPairing) {
            status = Libre2Status.STOPPED
            return
        }
        // A link we closed ourselves must wait: the radio keeps the old one for a moment.
        // The hold is checked before close() so a retry cannot re-arm it and loop forever.
        val since = closedAt
        if (since != 0L && SystemClock.elapsedRealtime() - since < RECONNECT_MIN_MS) {
            handler.postDelayed(reconnect, RECONNECT_MIN_MS - (SystemClock.elapsedRealtime() - since))
            return
        }
        closedAt = 0
        close()
        val current = pairing ?: run {
            aapsLogger.error(LTag.BGSOURCE, "Libre2 has no paired sensor")
            status = Libre2Status.STOPPED
            return
        }
        status = Libre2Status.CONNECTING
        session = Libre2BleSession(
            context = context,
            handler = handler,
            pairing = current,
            reserveCounter = { store.nextUnlockCounter() },
            random = { secureRandom.nextBytes(it) },
            onConnected = {
                loginFailures = 0
                status = Libre2Status.STREAMING
            },
            onFrame = ::frame,
            onFailure = ::failed,
            onPairingLost = ::pairingLost,
            onAuthRejected = {
                // Two consecutive refusals mean the stored login record is stale, not the radio.
                if (++loginFailures >= LOGIN_FAILURE_LIMIT) {
                    pairingLost()
                } else {
                    failed(IOException("Libre2 sensor refused the login record"))
                }
            },
            onLinkEnd = { reason, packets, elapsed ->
                aapsLogger.info(LTag.BGSOURCE, "Libre2 link ended: $reason, $packets frames in ${elapsed}ms")
            },
            onStage = { stage, code, elapsed -> aapsLogger.debug(LTag.BGSOURCE, "Libre2 $stage status=$code at ${elapsed}ms") },
        ).also {
            runCatching { it.connect() }.onFailure(::failed)
        }
    }

    private fun close() {
        val hadSession = session != null
        session?.close()
        session = null
        // Only a link that existed starts the hold; a connect attempt that never came up may
        // retry at once, and a retry must not re-arm the hold by closing again.
        if (hadSession) closedAt = SystemClock.elapsedRealtime()
    }

    private fun pairingLost() {
        needsPairing = true
        status = Libre2Status.STOPPED
        aapsLogger.warn(LTag.BGSOURCE, "Libre2 sensor rejected the login record; scan it again to pair")
    }

    private fun failed(error: Throwable) {
        aapsLogger.error(LTag.BGSOURCE, "Libre2 link failed: ${error.message}")
        status = Libre2Status.ERROR
        close()
        if (enabled) handler.postDelayed(reconnect, RETRY_MS)
    }

    private fun frame(frame: ByteArray, decrypted: Boolean) {
        val current = pairing ?: return
        val previous = state
        if (previous == null) {
            aapsLogger.warn(LTag.BGSOURCE, "Libre2 frame arrived before the sensor state was built; scan the sensor")
            return
        }
        val timestamp = (System.currentTimeMillis() / 1000L - Libre2Gen1Crypto.EPOCH_OFFSET_SECONDS).toInt()
        val result = if (decrypted) {
            Libre2BleProcessing.processActiveBlePlain(frame, previous, timestamp)
        } else {
            Libre2BleProcessing.processActiveBleEu(current.uid, current.patchInfo, frame, previous, timestamp)
        }
        if (!result.accepted) {
            if (result.pastWear) aapsLogger.warn(LTag.BGSOURCE, "Libre2 sensor is past the end of wear")
            return
        }
        state = result.state
        store.saveState(result.state)
        val numeric = result.numeric ?: return
        if (numeric.quality != 0 || numeric.glucose <= 0) return
        if (numeric.state.minute == lastEmittedMinute) return
        lastEmittedMinute = numeric.state.minute
        // Sensor time, not the phone clock: start + minute, in the algorithm's 2010 epoch.
        val sensorMillis = (current.sensorStartSeconds + numeric.state.minute * 60L + Libre2Gen1Crypto.EPOCH_OFFSET_SECONDS) * 1000L
        val readingTimestamp = sensorMillis.takeIf { it in 1..System.currentTimeMillis() + 60_000L } ?: System.currentTimeMillis()
        emit(GV(
            timestamp = readingTimestamp,
            value = numeric.glucose.toDouble(),
            raw = null,
            noise = null,
            trendArrow = trend(numeric.arrow),
            sourceSensor = SourceSensor.LIBRE_2,
        ))
    }

    private fun emit(glucose: GV) = scope.launch {
        runCatching { persistenceLayer.insertCgmSourceData(Sources.BG, listOf(glucose), emptyList(), sensorInsertion()) }
            .onFailure { aapsLogger.error(LTag.BGSOURCE, "Libre2 glucose persistence failed", it) }
    }

    /** The sensor start as wall time, only when the user wants a sensor-change record created. */
    private fun sensorInsertion(): Long? {
        if (!preferences.get(BooleanKey.BgSourceCreateSensorChange)) return null
        val start = pairing?.sensorStartSeconds ?: return null
        if (start <= 0) return null
        val millis = (start + Libre2Gen1Crypto.EPOCH_OFFSET_SECONDS) * 1000L
        val now = System.currentTimeMillis()
        return millis.takeIf { it <= now && now - it <= 30L * 24 * 60 * 60 * 1000 }
    }

    private fun trend(arrow: Int): TrendArrow = when (arrow) {
        1 -> TrendArrow.DOUBLE_DOWN
        2 -> TrendArrow.SINGLE_DOWN
        3 -> TrendArrow.FLAT
        4 -> TrendArrow.SINGLE_UP
        5 -> TrendArrow.DOUBLE_UP
        else -> TrendArrow.NONE
    }

    companion object {
        private const val RETRY_MS = 10_000L
        private const val LOGIN_FAILURE_LIMIT = 2
        private const val RECONNECT_MIN_MS = 5_000L
    }
}
