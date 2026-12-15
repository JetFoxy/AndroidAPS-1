package app.aaps.plugins.source.sibionics

import android.os.Looper
import app.aaps.core.keys.interfaces.TextRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/**
 * Stage timeouts, the Chinese poll loop and the unrequested-page counter are timer-driven, so
 * they need a real (Robolectric) main looper to advance instead of the stubbed one the plain
 * host tests get.
 */
@RunWith(RobolectricTestRunner::class)
class SibionicsProtocolTimeoutTest {

    private class FakeOps : SibionicsGattClient.Ops {
        val writes = mutableListOf<ByteArray>()
        val calls = mutableListOf<String>()
        var connects = 0
        var closes = 0
        override fun connect(): Boolean { connects++; calls += "connect"; return true }
        override fun disconnect() { calls += "disconnect" }
        override fun discoverServices(): Boolean = true
        override fun enableNotifications(): Boolean = true
        override fun write(bytes: ByteArray): Boolean { writes += bytes.copyOf(); return true }
        override fun readBattery(): Boolean = true
        override fun close() { closes++; calls += "close" }
    }

    private class RecordingListener : SibionicsBleManager.Listener {
        val readings = mutableListOf<SibionicsBleManager.EmittedReading>()
        val statuses = mutableListOf<String>()
        override fun onReadings(readings: List<SibionicsBleManager.EmittedReading>) {
            this.readings += readings
        }
        override fun onStatus(status: String) { statuses += status }
        override fun onBattery(percent: Int?) = Unit
        override fun onError(message: TextRef) = Unit
        override fun onDisconnected() = Unit
    }

    private class Fixture(
        variant: SibionicsConstants.Variant,
        protocolMode: SibionicsConstants.ProtocolMode?,
        cursor: Int? = null,
        seeded: List<IntRange> = emptyList(),
    ) {
        var nowMs = BASE_SECONDS * 1000L
        val prefs = FakePreferences()
        val registry = SibionicsRegistry(prefs.prefs)
        val record: SibionicsRegistry.SensorRecord
        val ops = FakeOps()
        val listener = RecordingListener()
        val transport: SibionicsGattClient
        val dir = File(System.getProperty("java.io.tmpdir"), "sibionics-timeout-" + System.nanoTime()).apply { mkdirs() }
        val manager: SibionicsBleManager

        init {
            record = registry.addSensorAndStart(null, "AA:BB:CC:DD:EE:02", null, variant, "Sibionics_test_001")
            protocolMode?.let { registry.saveProtocolMode(record.sensorId, it) }
            if (cursor != null) {
                registry.saveStartTimeMs(record.sensorId, BASE_SECONDS * 1000L)
                registry.saveLastIndex(record.sensorId, cursor)
                seedJournal(variant, seeded)
            }
            transport = SibionicsGattClient(record.sensorId, ops, object : SibionicsGattClient.Listener {
                override fun onConnected() = Unit
                override fun onServicesReady() = Unit
                override fun onPacket(bytes: ByteArray) = Unit
                override fun onWriteResult(ok: Boolean) = Unit
                override fun onBattery(percent: Int?) = Unit
                override fun onDisconnected(status: Int) = Unit
            })
            manager = SibionicsBleManager(
                record,
                registry,
                transport,
                listener,
                dir,
                post = { it.run() },
                clock = { nowMs },
            )
            manager.start()
        }

        /** A journal that spans the session start but has a hole, so the backfill fetches the gap. */
        private fun seedJournal(variant: SibionicsConstants.Variant, seeded: List<IntRange>) {
            val journal = SibionicsSampleJournal(
                File(dir, "sibionics-managed/${SibionicsJournalPath.directoryFor(record.sensorId)}/source-samples-v1.bin"),
            )
            seeded.forEach { range ->
                range.forEach { index ->
                    journal.append(
                        SibionicsSourceSample(
                            index = index,
                            timestampMs = BASE_SECONDS * 1000L + index * SibionicsConstants.READING_INTERVAL_MS,
                            rawMmol = 5.5f,
                            temperatureC = 34f,
                            impedance = 0f,
                            variantId = variant.ordinal,
                        ),
                    )
                }
            }
        }

        val sensorId: String
            get() = record.sensorId

        fun ready() {
            transport.onEvent(SibionicsGattClient.Event.ConnectionState(transport.generation, 2))
            transport.onEvent(SibionicsGattClient.Event.Services(0))
            transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))
        }

        fun packet(bytes: ByteArray) {
            transport.onEvent(SibionicsGattClient.Event.Packet(transport.generation, bytes))
        }

        fun page(index: Int, seconds: Long = nowMs / 1000) = packet(v120PageFrame(index, seconds))

        fun pageFrom(baseIndex: Int, count: Int, seconds: Long = nowMs / 1000) =
            packet(v120PageFrame(baseIndex, seconds, count = count))

        fun handshake(code: Int) = packet(v120HandshakeFrame(code))

        fun ack() {
            transport.onEvent(SibionicsGattClient.Event.WriteResult(transport.generation, 0))
        }

        fun disconnect(status: Int = 0) {
            transport.onEvent(SibionicsGattClient.Event.ConnectionState(transport.generation, 0, status))
        }

        fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    @Test
    fun anUnansweredAuthWalksTheVariantKeyGroups() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        assertEquals(1, f.ops.writes.size)
        assertEquals(26, f.ops.writes[0].size)

        f.idle(SibionicsBleManager.AUTH_TIMEOUT_MS + 1)

        assertEquals(2, f.ops.writes.size)
        assertFalse(f.ops.writes[0].contentEquals(f.ops.writes[1]))
    }

    @Test
    fun anUnansweredChineseProbeFallsBackToV120() {
        val f = Fixture(SibionicsConstants.Variant.EU, null)
        f.ready()
        f.ack()
        assertEquals(1, f.ops.writes.size)
        assertEquals(0xAA.toByte(), f.ops.writes[0][0])

        f.idle(SibionicsBleManager.CHINESE_PROBE_TIMEOUT_MS + 1)

        assertEquals(2, f.ops.writes.size)
        assertEquals(26, f.ops.writes[1].size)
        assertEquals(SibionicsConstants.ProtocolMode.V120, f.registry.loadProtocolMode(f.sensorId))
    }

    @Test
    fun aSilentStreamingLinkReconnects() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.page(index = 5)
        assertEquals(1, f.ops.connects)

        f.nowMs += SibionicsBleManager.STREAMING_TIMEOUT_MS + 60_000
        f.idle(SibionicsBleManager.STREAMING_TIMEOUT_MS + 1)

        assertEquals(1, f.ops.closes)
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(2, f.ops.connects)
    }

    /**
     * Live evidence 2026-12-15: the link dropped 7 s after "Streaming" (14:03:26) while the
     * reconnect backoff was already at its 5 min cap, and no "Streaming timeout" ever fired
     * because the disconnect cleared the watchdog and left the phase at STREAMING.
     */
    @Test
    fun aStreamingLinkThatDropsIsStillReplacedAfterTheTimeout() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.page(index = 5)

        f.disconnect()
        f.nowMs += SibionicsBleManager.STREAMING_TIMEOUT_MS + 1
        f.idle(SibionicsBleManager.STREAMING_TIMEOUT_MS + 1)

        assertTrue(f.listener.statuses.contains("Streaming timeout"))
    }

    @Test
    fun aPacketAt170SecondsReArmsTheStreamingWatchdog() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.page(index = 5)

        f.nowMs += 170_000
        f.idle(170_000)
        f.page(index = 6)
        f.nowMs += 10_001
        f.idle(10_001)
        assertFalse(f.listener.statuses.contains("Streaming timeout"))

        f.nowMs += SibionicsBleManager.STREAMING_TIMEOUT_MS
        f.idle(SibionicsBleManager.STREAMING_TIMEOUT_MS + 1)
        assertTrue(f.listener.statuses.contains("Streaming timeout"))
    }

    @Test
    fun aJournalGapPageReArmsTheStreamingWatchdog() {
        val f = Fixture(
            SibionicsConstants.Variant.SIBIONICS2,
            SibionicsConstants.ProtocolMode.V120,
            cursor = 26,
            seeded = listOf(1..10, 20..25),
        )
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        // The gap page is served on the backfill turn: every sample is behind the cursor and is
        // dropped from emission, but the packet still proves that the link works.
        f.pageFrom(baseIndex = 11, count = 4)
        assertTrue(f.listener.readings.isEmpty())

        // A history-only page gets a settle window, then the link is re-established.
        f.nowMs += SibionicsBleManager.JOURNAL_BACKFILL_PAGE_SETTLE_MS + 1
        f.idle(SibionicsBleManager.JOURNAL_BACKFILL_PAGE_SETTLE_MS + 1)
        f.ready()
        f.ack()
        f.handshake(STREAMING_READY)

        f.nowMs += 170_000
        f.idle(170_000)
        f.pageFrom(baseIndex = 15, count = 4)
        f.nowMs += 10_001
        f.idle(10_001)
        assertFalse(f.listener.statuses.contains("Streaming timeout"))

        f.nowMs += SibionicsBleManager.STREAMING_TIMEOUT_MS
        f.idle(SibionicsBleManager.STREAMING_TIMEOUT_MS + 1)
        assertTrue(f.listener.statuses.contains("Streaming timeout"))
    }

    @Test
    fun theStreamingWatchdogDoesNothingOutsideStreaming() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.page(index = 5)

        // A mid-stream auth challenge moves the same link back into the handshake.
        f.packet(AUTH_MARKER)
        f.ack()
        f.handshake(AUTH_ACCEPTED)
        f.ack()

        f.nowMs += SibionicsBleManager.STREAMING_TIMEOUT_MS + 1
        f.idle(SibionicsBleManager.STREAMING_TIMEOUT_MS + 1)

        assertFalse(f.listener.statuses.contains("Streaming timeout"))
    }

    /**
     * Live evidence 2026-12-15, 17:34:01: the GATT link connected but service discovery and the
     * notification setup never completed, and no protocol frame arrived. It recovered only
     * because the phase was still STREAMING and the streaming watchdog fired. The setup timeout
     * used to act only in Phase.IDLE, so the same stall in AUTHENTICATING (the phase a dropped
     * link leaves behind) hung forever.
     */
    @Test
    fun aConnectedLinkThatNeverFinishesSetupIsReplacedWhateverThePhase() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.disconnect()
        val closesBefore = f.ops.closes
        val connectsBefore = f.ops.connects

        // The link comes back, but services and notifications never arrive and the phase is
        // still AUTHENTICATING from the previous link.
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.idle(SibionicsBleManager.SETUP_STAGE_TIMEOUT_MS + 1)

        assertTrue(f.listener.statuses.contains("Setup timeout"))
        assertEquals(closesBefore + 1, f.ops.closes)
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(connectsBefore + 1, f.ops.connects)
    }

    @Test
    fun aConnectAttemptThatTimesOutIsDisconnectedBeforeItIsClosed() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)

        f.idle(SibionicsBleManager.CONNECT_CALLBACK_TIMEOUT_MS + 1)

        assertTrue(f.listener.statuses.contains("connect-callback-timeout"))
        val disconnectAt = f.ops.calls.indexOf("disconnect")
        val closeAt = f.ops.calls.indexOf("close")
        assertTrue("disconnect was not called", disconnectAt >= 0)
        assertTrue("close was not called", closeAt >= 0)
        assertTrue("disconnect must run before close: ${f.ops.calls}", disconnectAt < closeAt)
    }

    /**
     * Live evidence 2026-12-15, 17:34:01: the old streaming link dropped and left the phase at
     * STREAMING. The next link connected but never finished setup, and no protocol frame arrived.
     */
    @Test
    fun aReconnectWithAStaleStreamingPhaseAndNoFrameIsReplacedByTheSetupTimeout() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.page(index = 5)

        f.disconnect()
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        val connectsAfterReconnect = f.ops.connects
        val closesAfterReconnect = f.ops.closes

        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.idle(SibionicsBleManager.SETUP_STAGE_TIMEOUT_MS + 1)

        assertTrue(f.listener.statuses.contains("Setup timeout"))
        assertEquals(closesAfterReconnect + 1, f.ops.closes)
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(connectsAfterReconnect + 1, f.ops.connects)
    }

    @Test
    fun aReconnectWithAStaleStreamingPhaseAndAFrameAtTenSecondsSkipsTheSetupTimeout() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.page(index = 5)

        f.disconnect()
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        val closesAfterReconnect = f.ops.closes

        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.idle(10_000)
        f.page(index = 6)
        f.idle(SibionicsBleManager.SETUP_STAGE_TIMEOUT_MS - 10_000 + 1)

        assertFalse(f.listener.statuses.contains("Setup timeout"))
        assertEquals(closesAfterReconnect, f.ops.closes)
    }

    @Test
    fun aConnectedLinkWithNoServiceSetupIsStillReplaced() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))

        f.idle(SibionicsBleManager.SETUP_STAGE_TIMEOUT_MS + 1)

        assertTrue(f.listener.statuses.contains("Setup timeout"))
        assertEquals(1, f.ops.closes)
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(2, f.ops.connects)
    }

    @Test
    fun aStreamingSessionDoesNotHitTheSetupTimeout() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.page(index = 5)

        f.idle(SibionicsBleManager.SETUP_STAGE_TIMEOUT_MS + 1)

        assertFalse(f.listener.statuses.contains("Setup timeout"))
        assertEquals(0, f.ops.closes)
    }

    @Test
    fun aGattStatusAndALinkDownAreLogged() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)

        f.disconnect(status = 133)
        assertTrue(f.listener.statuses.contains("GATT status 133"))
        assertTrue(f.listener.statuses.contains("Link down"))

        f.disconnect()
        assertEquals(2, f.listener.statuses.count { it == "Link down" })
        assertEquals(1, f.listener.statuses.count { it == "GATT status 133" })
    }

    @Test
    fun repeatedFailedReconnectsBackOffExponentially() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        assertEquals(1, f.ops.connects)

        f.disconnect()
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(2, f.ops.connects)

        f.disconnect()
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(2, f.ops.connects)
        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(3, f.ops.connects)
    }

    @Test
    fun chineseStreamingPollsTheSensorEveryMinute() {
        val f = Fixture(SibionicsConstants.Variant.CHINESE, SibionicsConstants.ProtocolMode.CHINESE)
        f.ready()
        f.ack()
        assertEquals(1, f.ops.writes.size)

        f.packet(chineseDataFrame(index = 3))
        f.transport.onEvent(SibionicsGattClient.Event.Battery(f.transport.generation, 60))
        assertEquals(1, f.ops.writes.size)

        f.idle(SibionicsBleManager.CHINESE_POLL_INTERVAL_MS + 1)

        assertEquals(2, f.ops.writes.size)
    }

    @Test
    fun aPageAheadOfTheCursorIsReRequestedAndEventuallyRehydrates() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.page(index = 10)
        assertEquals(11, f.registry.loadLastIndex(f.sensorId))

        repeat(8) { i ->
            f.page(index = 40 + i)
            if (i < 7) {
                f.idle(SibionicsBleManager.BACKLOG_RECONNECT_DELAY_MS + 1)
                f.ready()
                f.ack()
                f.handshake(DATA_REQUESTED)
                f.ack()
            }
        }

        assertEquals(1, f.registry.loadLastIndex(f.sensorId))
        assertTrue(f.listener.statuses.any { it.startsWith("rehydrate-from-1") })
    }

    @Test
    fun aFirstUnansweredActivationReSendsAuth() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        val writesBefore = f.ops.writes.size

        f.idle(SibionicsBleManager.HANDSHAKE_TIMEOUT_MS + 1)

        assertEquals(writesBefore + 1, f.ops.writes.size)
        assertEquals(26, f.ops.writes.last().size)
        assertEquals(0, f.ops.closes)
        assertTrue(f.listener.statuses.contains("Handshake timeout"))
    }

    @Test
    fun aSecondUnansweredActivationClosesTheLinkAndSchedulesTheReconnect() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        f.idle(SibionicsBleManager.HANDSHAKE_TIMEOUT_MS + 1)
        val writesAfterFirstTimeout = f.ops.writes.size

        // The sensor answers the repeated auth but stays silent to the second activation.
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        f.idle(SibionicsBleManager.HANDSHAKE_TIMEOUT_MS + 1)

        assertEquals(1, f.ops.closes)
        assertEquals(writesAfterFirstTimeout + 1, f.ops.writes.size)
        assertTrue(f.listener.statuses.contains("Handshake timeout (2), relinking"))
        assertEquals(1, f.ops.connects)

        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(2, f.ops.connects)
    }

    @Test
    fun reachingStreamingResetsTheHandshakeFailureCount() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        f.idle(SibionicsBleManager.HANDSHAKE_TIMEOUT_MS + 1) // one failure
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        f.handshake(TIME_SYNC_NEEDED)
        f.ack()
        f.handshake(STREAMING_READY) // streaming resets the count

        // A mid-stream auth challenge puts the same link back into the handshake.
        f.packet(AUTH_MARKER)
        f.ack()
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        f.idle(SibionicsBleManager.HANDSHAKE_TIMEOUT_MS + 1)

        assertEquals(0, f.ops.closes)
        assertTrue(f.listener.statuses.contains("Handshake timeout"))
        assertFalse(f.listener.statuses.contains("Handshake timeout (2), relinking"))
    }

    @Test
    fun afterTheRelinkAFullHandshakeStreamsAgain() {
        val f = Fixture(SibionicsConstants.Variant.EU, SibionicsConstants.ProtocolMode.V120)
        f.ready()
        f.ack()
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        f.idle(SibionicsBleManager.HANDSHAKE_TIMEOUT_MS + 1)
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        f.idle(SibionicsBleManager.HANDSHAKE_TIMEOUT_MS + 1)
        assertEquals(1, f.ops.closes)

        f.idle(SibionicsBleManager.RECONNECT_DELAY_MS + 1)
        assertEquals(2, f.ops.connects)

        f.ready()
        f.ack()
        f.handshake(AUTH_ACCEPTED)
        f.ack()
        f.handshake(DATA_REQUESTED)
        f.ack()
        f.handshake(STREAMING_READY)

        assertTrue(f.listener.statuses.contains("Streaming"))
        f.page(index = 5)
        assertEquals(6, f.registry.loadLastIndex(f.sensorId))
    }

    private companion object {
        const val BASE_SECONDS = 1_700_000_000L
        const val DATA_REQUESTED = 0x03
        const val AUTH_ACCEPTED = 0x01
        const val TIME_SYNC_NEEDED = 0x07
        const val STREAMING_READY = 0x08
        val AUTH_MARKER = byteArrayOf(0x23, 0xF7.toByte(), 0x6F, 0xD9.toByte(), 0xF4.toByte())
    }
}

private fun v120PageFrame(index: Int, seconds: Long, rawGlucose: Int = 100, count: Int = 1): ByteArray {
    val length = 9 + count * 8
    val plain = ByteArray(length + 1)
    plain[0] = length.toByte()
    plain[1] = 0x08
    plain[2] = count.toByte()
    plain[3] = (index and 0xFF).toByte()
    plain[4] = ((index shr 8) and 0xFF).toByte()
    for (i in 0..3) plain[5 + i] = (seconds shr (8 * i)).toByte()
    for (i in 0 until count) {
        val o = 9 + i * 8
        plain[o + 4] = (rawGlucose and 0xFF).toByte()
        plain[o + 5] = ((rawGlucose shr 8) and 0xFF).toByte()
        plain[o + 6] = 0x20
    }
    plain[length] = SibionicsProtocol.checksum(plain, length)
    return SibionicsProtocol.encrypt(plain)
}

private fun v120HandshakeFrame(code: Int): ByteArray {
    val plain = ByteArray(5)
    plain[0] = 4
    plain[1] = code.toByte()
    plain[4] = SibionicsProtocol.checksum(plain, 4)
    return SibionicsProtocol.encrypt(plain)
}

private fun chineseDataFrame(index: Int, rawGlucose: Int = 100): ByteArray {
    val frame = ByteArray(19)
    frame[0] = 0xAA.toByte()
    frame[1] = 0x55.toByte()
    frame[2] = 0x09
    frame[3] = 1
    fun put(offset: Int, value: Int) {
        frame[offset] = ((value shr 8) and 0xFF).toByte()
        frame[offset + 1] = (value and 0xFF).toByte()
    }
    put(4, index)
    put(6, 250)
    put(8, 500)
    put(10, rawGlucose)
    put(12, 0)
    put(14, 0)
    put(16, 0)
    frame[18] = SibionicsProtocol.checksum(frame, 18)
    return frame
}
