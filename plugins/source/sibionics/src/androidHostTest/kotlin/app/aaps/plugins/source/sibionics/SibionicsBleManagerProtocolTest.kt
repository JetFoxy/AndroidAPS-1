package app.aaps.plugins.source.sibionics

import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.File

    private class FakePreferences {
        val store = mutableMapOf<String, String>()

        val prefs: Preferences = mock(Preferences::class.java) { inv ->
            val key = inv.arguments.firstOrNull() as? NonPreferenceKey
            when (inv.method.name) {
                "get" -> {
                    val fallback = key?.javaClass?.methods
                        ?.firstOrNull { it.name == "getDefaultValue" }
                        ?.invoke(key)
                    store[key?.key] ?: fallback?.toString().orEmpty()
                }
                "put" -> {
                    if (key != null) store[key.key] = inv.arguments[1].toString()
                    null
                }
                else -> null
            }
        }
    }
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
        override fun onReadings(values: List<SibionicsBleManager.EmittedReading>) { readings += values }
        override fun onStatus(status: String) { statuses += status }
        override fun onBattery(percent: Int?) = Unit
        override fun onError(message: String) { statuses += "error:$message" }
        override fun onDisconnected() = Unit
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
        f.manager.stop()
    }
}
