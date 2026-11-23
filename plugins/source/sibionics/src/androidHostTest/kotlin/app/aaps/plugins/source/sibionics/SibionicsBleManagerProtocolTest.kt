package app.aaps.plugins.source.sibionics

import app.aaps.core.data.model.TrendArrow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
class SibionicsBleManagerProtocolTest {
    private class FakeOps : SibionicsGattClient.Ops {
        val events = mutableListOf<String>()
        override fun connect(): Boolean { events += "connect"; return true }
        override fun disconnect() { events += "disconnect" }
        override fun discoverServices(): Boolean { events += "discover"; return true }
        override fun enableNotifications(): Boolean { events += "notify"; return true }
        override fun write(bytes: ByteArray): Boolean { events += "write:" + bytes.joinToString(",") { it.toString() }; return true }
        override fun readBattery(): Boolean { events += "battery"; return true }
        override fun close() { events += "close" }
    }

    private class RecordingListener : SibionicsBleManager.Listener {
        val readings = mutableListOf<SibionicsBleManager.EmittedReading>()
        val statuses = mutableListOf<String>()
        val sessionStarts = mutableListOf<Long>()
        override fun onReadings(values: List<SibionicsBleManager.EmittedReading>) { readings += values }
        override fun onStatus(status: String) { statuses += status }
        override fun onBattery(percent: Int?) = Unit
        override fun onError(message: String) { statuses += "error:$message" }
        override fun onDisconnected() = Unit
        override fun onSessionStart(startMs: Long) { sessionStarts += startMs }
    }

    private class Fixture {
        val prefs = FakePreferences()
        val registry = SibionicsRegistry(prefs.prefs)
        val record = registry.addSensorAndStart(null, "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.SIBIONICS2, "Sibionics_2_001")
        val ops = FakeOps()
        val listener = RecordingListener()
        val transport = SibionicsGattClient("SIBI:test", ops, object : SibionicsGattClient.Listener {
            override fun onConnected() = Unit
            override fun onServicesReady() = Unit
            override fun onPacket(bytes: ByteArray) = Unit
            override fun onWriteResult(ok: Boolean) = Unit
            override fun onBattery(percent: Int?) = Unit
            override fun onDisconnected(status: Int) = Unit
        })
        val dir = File(System.getProperty("java.io.tmpdir"), "sibionics-test-" + System.nanoTime()).apply { mkdirs() }
        val manager = SibionicsBleManager(record, registry, transport, listener, dir, post = { it.run() })
    }

    private class Session(
        prefs: FakePreferences,
        registry: SibionicsRegistry,
        record: SibionicsRegistry.SensorRecord,
        dir: File,
    ) {
        val ops = FakeOps()
        val listener = RecordingListener()
        val transport = SibionicsGattClient("SIBI:test", ops, object : SibionicsGattClient.Listener {
            override fun onConnected() = Unit
            override fun onServicesReady() = Unit
            override fun onPacket(bytes: ByteArray) = Unit
            override fun onWriteResult(ok: Boolean) = Unit
            override fun onBattery(percent: Int?) = Unit
            override fun onDisconnected(status: Int) = Unit
        })
        val manager = SibionicsBleManager(record, registry, transport, listener, dir, post = { it.run() })

        fun connect() {
            manager.start()
            transport.onEvent(SibionicsGattClient.Event.ConnectionState(transport.generation, 2))
            transport.onEvent(SibionicsGattClient.Event.Services(0))
            transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))
            transport.onEvent(SibionicsGattClient.Event.WriteResult(0))
        }
    }

    private fun v120Frame(index: Int, seconds: Long, rawGlucose: Int = 100): ByteArray {
        val plain = ByteArray(18)
        plain[0] = 17
        plain[1] = 0x08
        plain[2] = 1
        plain[3] = (index and 0xFF).toByte()
        plain[4] = ((index shr 8) and 0xFF).toByte()
        for (i in 0..3) plain[5 + i] = (seconds shr (8 * i)).toByte()
        plain[13] = (rawGlucose and 0xFF).toByte()
        plain[14] = ((rawGlucose shr 8) and 0xFF).toByte()
        plain[15] = 0x20
        plain[17] = SibionicsProtocol.checksum(plain, 17)
        return SibionicsProtocol.encrypt(plain)
    }

    private fun streamingReady(): ByteArray {
        val plain = ByteArray(5)
        plain[0] = 4
        plain[1] = SibionicsProtocol.ResponseType.STREAMING_READY.code.toByte()
        plain[4] = SibionicsProtocol.checksum(plain, 4)
        return SibionicsProtocol.encrypt(plain)
    }

    private fun handshake(code: Int): ByteArray {
        val plain = ByteArray(5)
        plain[0] = 4
        plain[1] = code.toByte()
        plain[4] = SibionicsProtocol.checksum(plain, 4)
        return SibionicsProtocol.encrypt(plain)
    }

    @Test
    fun reconnectRequestsAndEmitsTheReadingAtTheSavedCursor() {
        val f = Fixture()
        f.manager.start()
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.transport.onEvent(SibionicsGattClient.Event.Services(0))
        f.transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))
        val baseSeconds = 1_700_000_000L
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(5, baseSeconds)))
        assertEquals(1, f.listener.readings.size)
        assertEquals(6, f.registry.loadLastIndex(f.record.sensorId))
        f.manager.stop()

        val s2 = Session(f.prefs, f.registry, f.record, f.dir)
        s2.connect()
        s2.transport.onEvent(
            SibionicsGattClient.Event.Packet(
                s2.transport.generation,
                handshake(SibionicsProtocol.ResponseType.DATA_REQUESTED.code),
            ),
        )
        val request = SibionicsProtocol.buildDataRequestPacket(6)
        assertTrue("request for the saved cursor missing: " + s2.ops.events, s2.ops.events.any { it == "write:" + request.joinToString(",") { b -> b.toString() } })
        s2.transport.onEvent(SibionicsGattClient.Event.Packet(s2.transport.generation, streamingReady()))

        s2.transport.onEvent(SibionicsGattClient.Event.Packet(s2.transport.generation, v120Frame(6, baseSeconds + 60)))
        s2.transport.onEvent(SibionicsGattClient.Event.Packet(s2.transport.generation, v120Frame(6, baseSeconds + 60)))
        assertTrue("statuses=" + s2.listener.statuses, s2.listener.readings.isNotEmpty())
        assertEquals(1, s2.listener.readings.size)
        assertEquals(6, s2.listener.readings[0].index)
        s2.manager.stop()
    }

    @Test
    fun confirmedIndexRestartStartsANewSession() {
        val f = Fixture()
        f.manager.start()
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.transport.onEvent(SibionicsGattClient.Event.Services(0))
        f.transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))
        val baseSeconds = 1_700_000_000L
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(49, baseSeconds)))
        assertEquals(1, f.listener.readings.size)
        assertEquals(50, f.registry.loadLastIndex(f.record.sensorId))
        val previousStart = f.registry.loadStartTimeMs(f.record.sensorId)
        assertTrue(previousStart > 0L)

        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(1, baseSeconds + 49 * 60L)))

        assertTrue("statuses=" + f.listener.statuses, f.listener.readings.size == 2)
        assertEquals(1, f.listener.readings[1].index)
        assertEquals(2, f.registry.loadLastIndex(f.record.sensorId))
        assertTrue(f.registry.loadStartTimeMs(f.record.sensorId) > previousStart)
        assertEquals(2, f.listener.sessionStarts.size)
        assertTrue(f.listener.sessionStarts[1] > f.listener.sessionStarts[0])
        f.manager.stop()
    }

    @Test
    fun midSessionRestartPageIsSetAsideAndCursorReset() {
        val f = Fixture()
        f.manager.start()
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.transport.onEvent(SibionicsGattClient.Event.Services(0))
        f.transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))
        val baseSeconds = 1_700_000_000L
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(99, baseSeconds)))
        assertEquals(1, f.listener.readings.size)
        assertEquals(100, f.registry.loadLastIndex(f.record.sensorId))

        // A stale cursor is answered with the restarted sensor's current record: idx 60 implies a
        // session that began after everything already held, so it proves a restart without a live idx<=1.
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(60, baseSeconds + 6_000L)))

        assertEquals("statuses=" + f.listener.statuses, 1, f.listener.readings.size)
        assertEquals(0, f.registry.loadLastIndex(f.record.sensorId))
        assertTrue(f.listener.statuses.any { it.startsWith("session-restart-") })

        // The rest of the old link keeps arriving until the reconnect; none of it may leak into the new session.
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(61, baseSeconds + 6_060L)))
        assertEquals(1, f.listener.readings.size)
        assertTrue(f.listener.statuses.any { it == "drop-restart-download-pending" })
        f.manager.stop()
    }

    @Test
    fun v120HandshakeSendsTheVariantAuthPacket() {
        val f = Fixture()
        f.manager.start()
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.transport.onEvent(SibionicsGattClient.Event.Services(0))
        f.transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))

        val key = SibionicsProtocol.deriveSessionKey(SibionicsConstants.Variant.SIBIONICS2)
        val expected = SibionicsProtocol.buildAuthPacket(SibionicsConstants.macBytes("AA:BB:CC:DD:EE:01"), key!!)
        assertTrue(f.ops.events.any { it == "write:" + expected.joinToString(",") { b -> b.toString() } })
        f.manager.stop()
    }

    @Test
    fun v120MarkerSwitchesChineseStartToV120() {
        val prefs = FakePreferences()
        val registry = SibionicsRegistry(prefs.prefs)
        val record = registry.addSensorAndStart(null, "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.EU, "Sibionics2_001")
        val ops = FakeOps()
        val transport = SibionicsGattClient("SIBI:test", ops, object : SibionicsGattClient.Listener {
            override fun onConnected() = Unit
            override fun onServicesReady() = Unit
            override fun onPacket(bytes: ByteArray) = Unit
            override fun onWriteResult(ok: Boolean) = Unit
            override fun onBattery(percent: Int?) = Unit
            override fun onDisconnected(status: Int) = Unit
        })
        val dir = File(System.getProperty("java.io.tmpdir"), "sibionics-test-" + System.nanoTime()).apply { mkdirs() }
        val manager = SibionicsBleManager(record, registry, transport, RecordingListener(), dir, post = { it.run() })
        manager.start()
        transport.onEvent(SibionicsGattClient.Event.ConnectionState(transport.generation, 2))
        // The EU variant starts with the Chinese probe; a V120 marker must flip the parser.
        transport.onEvent(SibionicsGattClient.Event.Packet(transport.generation, byteArrayOf(0x23, 0xF7.toByte(), 0x6F, 0xD9.toByte(), 0xF4.toByte())))
        assertEquals(SibionicsConstants.ProtocolMode.V120, registry.loadProtocolMode(record.sensorId))
        manager.stop()
    }

    @Test
    fun duplicateHandshakeFramesDoNotRestartTheRequestLoop() {
        val f = Fixture()
        f.manager.start()
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.transport.onEvent(SibionicsGattClient.Event.Services(0))
        f.transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))
        val writesAfterHandshake = f.ops.events.count { it.startsWith("write:") }

        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, streamingReady()))
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, streamingReady()))
        f.transport.onEvent(
            SibionicsGattClient.Event.Packet(
                f.transport.generation,
                handshake(SibionicsProtocol.ResponseType.DATA_REQUESTED.code),
            ),
        )

        assertEquals(writesAfterHandshake, f.ops.events.count { it.startsWith("write:") })
        assertEquals(1, f.listener.statuses.count { it == "Streaming" })
        f.manager.stop()
    }

    @Test
    fun readingsCarryTheTrendArrow() {
        val f = Fixture()
        f.manager.start()
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.transport.onEvent(SibionicsGattClient.Event.Services(0))
        f.transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))
        val baseSeconds = 1_700_000_000L

        // First sample: no rate yet, the transmitter flags (0x20 -> STABLE) decide.
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(5, baseSeconds, rawGlucose = 100)))
        assertEquals(TrendArrow.FLAT, f.listener.readings[0].trendArrow)

        // +1.0 mmol/L per minute = +18 mg/dL/min.
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(6, baseSeconds + 60, rawGlucose = 110)))
        assertEquals(TrendArrow.DOUBLE_UP, f.listener.readings[1].trendArrow)

        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, v120Frame(7, baseSeconds + 120, rawGlucose = 110)))
        assertEquals(TrendArrow.FLAT, f.listener.readings[2].trendArrow)
        f.manager.stop()
    }

    @Test
    fun readingsCarryANoiseEstimate() {
        val f = Fixture()
        f.manager.start()
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.transport.onEvent(SibionicsGattClient.Event.Services(0))
        f.transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))
        val baseSeconds = 1_700_000_000L

        repeat(10) { i ->
            f.transport.onEvent(
                SibionicsGattClient.Event.Packet(
                    f.transport.generation,
                    v120Frame(5 + i, baseSeconds + i * 60L, rawGlucose = if (i % 2 == 0) 100 else 110),
                ),
            )
        }

        val last = f.listener.readings.last()
        assertTrue("noise=${last.noise}", last.noise != null && last.noise!! >= 1.0)
        assertTrue("sigma=${last.noiseSigma}", last.noiseSigma != null && last.noiseSigma!! > 0.0)
        f.manager.stop()
    }

    @Test
    fun v120DataFrameProducesAnMgdlReading() {
        val f = Fixture()
        f.manager.start()
        f.transport.onEvent(SibionicsGattClient.Event.ConnectionState(f.transport.generation, 2))
        f.transport.onEvent(SibionicsGattClient.Event.Services(0))
        f.transport.onEvent(SibionicsGattClient.Event.NotificationsEnabled(0))

        val plain = ByteArray(18)
        plain[0] = 17
        plain[1] = 0x08
        plain[2] = 1 // count
        plain[3] = 2; plain[4] = 0 // index 2
        val seconds = 1_700_000_000L
        for (i in 0..3) plain[5 + i] = (seconds shr (8 * i)).toByte() // timestamp seconds
        plain[9] = 0; plain[10] = 0       // temperature 0.0 C
        plain[11] = 0; plain[12] = 0      // impedance
        plain[13] = 100; plain[14] = 0    // raw glucose 10.0 mmol/L
        plain[15] = 0x20                  // trend flags
        plain[16] = 0                     // reindex: live
        val sum = (0..16).sumOf { plain[it].toInt() and 0xFF }
        plain[17] = ((-sum) and 0xFF).toByte()
        val parsed = SibionicsProtocol.parseV120(SibionicsProtocol.encrypt(plain))
        assertTrue("frame parsed as $parsed", parsed is SibionicsProtocol.ParseResult.V120Data)
        f.transport.onEvent(SibionicsGattClient.Event.Packet(f.transport.generation, SibionicsProtocol.encrypt(plain)))

        assertTrue("statuses=" + f.listener.statuses, f.listener.readings.isNotEmpty())
        assertEquals(1, f.listener.readings.size)
        assertEquals(2, f.listener.readings[0].index)
        assertTrue(f.listener.readings[0].glucoseMgdl > 0f)
        assertEquals(180f, f.listener.readings[0].rawMgdl, 0.001f)
        assertEquals(seconds * 1000L - 2 * 60_000L, f.listener.sessionStarts.single())
        f.manager.stop()
    }
}
