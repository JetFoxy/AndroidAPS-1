package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.alerts.Alert
import app.aaps.core.interfaces.alerts.AlertLifetime
import app.aaps.core.interfaces.alerts.AlertSeverity
import app.aaps.core.interfaces.alerts.Alerts
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.source.sibionics.alerts.SibionicsAlertKind
import app.aaps.plugins.source.sibionics.alerts.SibionicsDeviceAlerts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock

class SibionicsPluginListenerTest {

    /** The alert core as the driver sees it: what was raised and ended, and what is active now. */
    private class RecordingAlerts(delegate: Alerts = mock()) : Alerts by delegate {

        val raised = mutableListOf<Alert>()
        val resolved = mutableListOf<Pair<String, String>>()
        val resolvedAll = mutableListOf<String>()
        private val current = MutableStateFlow<List<Alert>>(emptyList())
        override val active: StateFlow<List<Alert>> get() = current

        override fun raise(alert: Alert) {
            raised += alert
            current.value = current.value.filterNot { it.source == alert.source && it.key == alert.key } + alert
        }

        override fun resolve(source: String, key: String) {
            resolved += source to key
            current.value = current.value.filterNot { it.source == source && it.key == key }
        }

        override fun resolveAll(source: String) {
            resolvedAll += source
            current.value = current.value.filterNot { it.source == source }
        }
    }

    private val alerts = RecordingAlerts()
    private val registry = SibionicsRegistry(FakePreferences().prefs)
    private val delivered = mutableListOf<List<SibionicsBleManager.EmittedReading>>()
    private var now = 1_700_000_000_000L
    private var resetNow = 0
    private val sensorId = "SIBI:test"

    private fun listener() = SibionicsPluginListener(
        alerts = SibionicsDeviceAlerts(alerts, registry, { sensorId }, clock = { now }),
        resetReminderText = { hours -> SibionicsStrings.sibionics_reset_reminder_text.withArgs(hours) },
        resetNowAction = SibionicsStrings.sibionics_reset_now,
        log = {},
        onValues = { readings, _ -> delivered += readings },
        onBatteryLevel = {},
        onResetNow = { resetNow++; true },
        clock = { now },
    )

    private fun reading(index: Int): SibionicsBleManager.EmittedReading =
        SibionicsBleManager.EmittedReading(1_700_000_000L, 123.4f, 98.7f, 34f, 0f, index, true)

    @Test
    fun theWarmUpCountdownStopsAtTheFirstUsableReading() {
        val left = mutableListOf<Int?>()
        val l = SibionicsPluginListener(
            alerts = SibionicsDeviceAlerts(alerts, registry, { sensorId }, clock = { now }),
            resetReminderText = { hours -> SibionicsStrings.sibionics_reset_reminder_text.withArgs(hours) },
            resetNowAction = SibionicsStrings.sibionics_reset_now,
            log = {},
            onValues = { readings, _ -> delivered += readings },
            onBatteryLevel = {},
            onResetNow = { true },
            onWarmUpMinutesLeft = { left += it },
            clock = { now },
        )

        l.onReadings(listOf(reading(index = 118)))
        l.onReadings(listOf(reading(index = 119)))
        l.onReadings(listOf(reading(index = 120)))
        // A backfill page of old samples must not bring the countdown back.
        l.onReadings(listOf(reading(index = 60)))

        assertEquals(listOf(2, 1, null), left)
        assertEquals(null, l.warmUpMinutesLeft)
    }

    @Test
    fun aDisconnectBecomesAnErrorOnlyAfterSustainedSilence() {
        val l = listener()
        l.onReadings(listOf(reading(index = 2)))
        l.onDisconnected()

        assertFalse(l.sensorError)
        assertFalse(l.hasSustainedSilence())

        now += 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS + 1L

        assertTrue(l.hasSustainedSilence())
    }

    /** A disconnect alone is a reconnect, not a fault: the readings are still recent. */
    @Test
    fun aDisconnectWithRecentReadingsRaisesNoAlert() {
        val l = listener()
        l.onReadings(listOf(reading(index = 2)))
        now += SibionicsBleManager.STREAMING_TIMEOUT_MS

        l.onDisconnected()

        assertTrue(alerts.raised.isEmpty())
    }

    /** No readings now: the link alert is a condition that rings until the link is back (A3, A9). */
    @Test
    fun sustainedSilenceRaisesTheLinkConditionOnce() {
        val l = listener()
        l.onReadings(listOf(reading(index = 2)))
        now += 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS + 1L

        l.onDisconnected()
        l.onDisconnected()

        val alert = alerts.raised.single()
        assertEquals(SibionicsAlertKind.LINK, alert.kind)
        assertEquals(AlertSeverity.CRITICAL, alert.severity)
        assertEquals(AlertLifetime.CONDITION, alert.lifetime)
        assertTrue(alert.kind.isProtected)
    }

    @Test
    fun readingsEndTheLinkCondition() {
        val l = listener()
        l.onReadings(listOf(reading(index = 2)))
        now += 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS + 1L
        l.onDisconnected()

        l.onReadings(listOf(reading(index = 3)))

        assertTrue(alerts.active.value.isEmpty())
        assertTrue(alerts.resolved.any { it == SibionicsAlertKind.SOURCE to SibionicsAlertKind.LINK.key })
        assertEquals(2, delivered.size)
    }

    /** One ongoing outage is one occurrence: a silence the user gave it holds, and the next one rings (A4). */
    @Test
    fun repeatedStatusCallbacksDuringOneOutageRaiseOnce() {
        val l = listener()
        l.onReadings(listOf(reading(index = 2)))
        now += 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS + 1L

        l.onStatus("Streaming timeout")
        l.onDisconnected()
        l.onStatus("connect-callback-timeout")
        l.onDisconnected()

        assertEquals(1, alerts.raised.size)
        assertEquals(SibionicsAlertKind.LINK, alerts.raised.single().kind)
    }

    /** A recovered link ends the occurrence: a later outage is a new one and is not swallowed (A4). */
    @Test
    fun aSecondOutageAfterRecoveryStartsANewOccurrence() {
        val l = listener()
        l.onReadings(listOf(reading(index = 2)))
        now += 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS + 1L
        l.onDisconnected()
        val first = alerts.raised.single().raisedAt
        l.onReadings(listOf(reading(index = 3)))
        now += 2L * SibionicsBleManager.STREAMING_TIMEOUT_MS + 1L

        l.onDisconnected()

        assertEquals(2, alerts.raised.size)
        assertTrue(alerts.raised.last().raisedAt > first)
    }

    /** After a restart the store still has the time, so the alert comes back with it, not with the call time (A4). */
    @Test
    fun afterARestartTheLinkIsRaisedAgainWithTheStoredTime() {
        val lostAt = now - 10 * 60_000L
        registry.alertRaisedAt(sensorId, SibionicsAlertKind.LINK.key, lostAt)

        listener().onDisconnected()

        assertEquals(lostAt, alerts.raised.single().raisedAt)
    }

    /** The sensor is at its end: one warning event, announced once. */
    @Test
    fun expiryIsAWarningEventRaisedOnce() {
        val l = listener()
        l.onSensorExpired()
        l.onSensorExpired()

        val alert = alerts.raised.single()
        assertEquals(SibionicsAlertKind.EXPIRED, alert.kind)
        assertEquals(AlertSeverity.WARNING, alert.severity)
        assertEquals(AlertLifetime.EVENT, alert.lifetime)
    }

    /** Something to do, dosing not affected by the reminder: an action event, carrying the reset step (A5). */
    @Test
    fun theResetReminderIsAnActionEventWithTheResetAction() {
        listener().onResetReminder(
            dueAtMs = now + 2 * 3_600_000L,
            hardDeadlineMs = now + 10 * 3_600_000L,
            nowMs = now,
        )

        val alert = alerts.raised.single()
        assertEquals(SibionicsAlertKind.RESET, alert.kind)
        assertEquals(AlertSeverity.WARNING, alert.severity)
        assertEquals(AlertLifetime.EVENT, alert.lifetime)
        assertEquals(SibionicsStrings.sibionics_reset_reminder_text.withArgs(2), alert.text)
        assertEquals(SibionicsStrings.sibionics_reset_now, alert.action?.label)
        assertEquals(true, runBlocking { alert.action?.run?.invoke() })
        assertEquals(1, resetNow)
    }

    @Test
    fun aSentResetEndsTheReminder() {
        val l = listener()
        l.onResetReminder(dueAtMs = now + 2 * 3_600_000L, hardDeadlineMs = now + 10 * 3_600_000L, nowMs = now)

        l.onResetSent()

        assertEquals(listOf(SibionicsAlertKind.SOURCE to SibionicsAlertKind.RESET.key), alerts.resolved)
        assertTrue(alerts.active.value.isEmpty())
    }

    /** A write or setup failure is a message to read: an info event with the driver's text (A3, A10). */
    @Test
    fun aWriteFailureIsAnInfoEventWithItsMessage() {
        listener().onError(SibionicsStrings.sibionics_write_failed)

        val alert = alerts.raised.single()
        assertEquals(SibionicsAlertKind.ERROR, alert.kind)
        assertEquals(AlertSeverity.INFO, alert.severity)
        assertEquals(AlertLifetime.EVENT, alert.lifetime)
        assertEquals(SibionicsStrings.sibionics_write_failed, alert.text)
        assertFalse(alert.kind.isProtected)
    }

    /** The error flag marks the data as untrusted (A1b: the core's stale-data rule is the missed-readings alarm). */
    @Test
    fun anErrorMarksTheDataUntrustedUntilReadings() {
        val l = listener()
        l.onError(SibionicsStrings.sibionics_write_failed)
        assertTrue(l.sensorError)

        l.onReadings(listOf(reading(index = 2)))

        assertFalse(l.sensorError)
    }
}
