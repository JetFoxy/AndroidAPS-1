package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.alerts.AlertAction
import app.aaps.core.interfaces.alerts.AlertLifetime
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.sibionics.alerts.SibionicsAlertKind
import app.aaps.plugins.source.sibionics.alerts.SibionicsDeviceAlerts
import kotlin.math.ceil

/**
 * Plugin-side driver listener. It owns the alert lifecycle: a recovered link ends the signal-lost
 * condition instead of leaving it up until the next app start, expiry is announced once, and the
 * reset reminder carries the reset action.
 *
 * The link alert is the connection condition only, not a glucose judgement: the core's BG alarms
 * raise low, high and missed readings for every source (A1b). It is one occurrence per sustained
 * absence of readings, not one per Bluetooth disconnect, so a brief gap is no alarm and the user's
 * silence holds while the same condition lasts.
 */
internal class SibionicsPluginListener(
    private val alerts: SibionicsDeviceAlerts,
    private val resetReminderText: (Int) -> TextRef,
    private val resetNowAction: TextRef,
    private val log: (String) -> Unit,
    private val onValues: (List<SibionicsBleManager.EmittedReading>, () -> Unit) -> Unit,
    private val onBatteryLevel: (Int) -> Unit,
    private val onResetNow: () -> Boolean,
    private val onSessionStarted: (Long) -> Unit = {},
    private val onLinkState: (SibionicsLinkState) -> Unit = {},
    private val onReadingTime: (Long) -> Unit = {},
    private val onWarmUpMinutesLeft: (Int?) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) : SibionicsBleManager.Listener {

    @Volatile
    var sensorError = false
        private set

    @Volatile
    private var sensorExpired = false

    @Volatile
    private var lastReadingAtMs = 0L

    /** Whether the link condition is raised now: one occurrence until a reading ends it. */
    @Volatile
    private var linkRaised = false

    @Volatile
    private var newestSensorIndex = 0

    /** Minutes of warm-up left at the newest sample, or null once the first usable one arrived. */
    @Volatile
    var warmUpMinutesLeft: Int? = null
        private set

    /** A disconnect alone is a reconnect, not a fault; an error needs a sustained silence. */
    fun hasSustainedSilence(): Boolean =
        lastReadingAtMs > 0L && clock() - lastReadingAtMs > 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS

    /**
     * Raises the link condition once the sensor has been silent long enough, and only once per
     * outage: the same ongoing condition is one occurrence, so a silence the user gave it holds
     * until a reading ends it. A condition raised before a restart is still the same occurrence.
     */
    private fun checkLink() {
        if (linkRaised) return
        if (!hasSustainedSilence() && !alerts.isRaised(SibionicsAlertKind.LINK)) return
        linkRaised = true
        alerts.raise(SibionicsAlertKind.LINK, lifetime = AlertLifetime.CONDITION)
    }

    override fun onReadings(readings: List<SibionicsBleManager.EmittedReading>) {
        onReadings(readings) {}
    }

    override fun onReadings(readings: List<SibionicsBleManager.EmittedReading>, onCommitted: () -> Unit) {
        lastReadingAtMs = clock()
        linkRaised = false
        alerts.resolve(SibionicsAlertKind.LINK)
        alerts.resolve(SibionicsAlertKind.ERROR)
        sensorError = false
        onReadingTime(lastReadingAtMs)
        onLinkState(SibionicsLinkState.STREAMING)
        noteWarmUp(readings)
        onValues(readings, onCommitted)
    }

    /**
     * The countdown to the first usable reading. It only moves forward: a journal backfill page
     * carries old indices and must not bring the warm-up line back after it ended.
     */
    private fun noteWarmUp(readings: List<SibionicsBleManager.EmittedReading>) {
        val newest = readings.maxOfOrNull { it.index } ?: return
        if (newest <= newestSensorIndex) return
        newestSensorIndex = newest
        val left = SibionicsConstants.warmUpMinutesLeft(newest).takeIf { it > 0 }
        if (left == warmUpMinutesLeft) return
        warmUpMinutesLeft = left
        onWarmUpMinutesLeft(left)
    }

    override fun onStatus(status: String) {
        log(status)
        SibionicsLinkState.fromStatus(status)?.let {
            onLinkState(it)
            checkLink()
        }
    }

    override fun onBattery(percent: Int?) = percent?.let(onBatteryLevel) ?: Unit

    /** A write or setup step failed: a message to read, and the link alert covers the readings it costs. */
    override fun onError(message: TextRef) {
        sensorError = true
        alerts.raise(SibionicsAlertKind.ERROR, text = message, lifetime = AlertLifetime.EVENT)
    }

    override fun onDisconnected() {
        onLinkState(SibionicsLinkState.LOST)
        checkLink()
    }

    override fun onSensorExpired() {
        if (sensorExpired) return
        sensorExpired = true
        alerts.raise(SibionicsAlertKind.EXPIRED, lifetime = AlertLifetime.EVENT)
    }

    override fun onResetReminder(dueAtMs: Long, hardDeadlineMs: Long, nowMs: Long) {
        val nextDeadline = if (dueAtMs > nowMs) dueAtMs else hardDeadlineMs
        val hours = ceil(((nextDeadline - nowMs).coerceAtLeast(0L)) / 3_600_000.0).toInt()
        alerts.raise(
            SibionicsAlertKind.RESET,
            text = resetReminderText(hours),
            lifetime = AlertLifetime.EVENT,
            action = AlertAction(resetNowAction) { onResetNow() },
        )
    }

    override fun onResetSent() {
        alerts.resolve(SibionicsAlertKind.RESET)
    }

    override fun onSessionStart(startMs: Long) = onSessionStarted(startMs)
}
