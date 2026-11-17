package app.aaps.plugins.source.sibionics

import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class SibionicsRegistryTest {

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

    private val fake = FakePreferences()
    private val registry = SibionicsRegistry(fake.prefs)

    @Test
    fun recordsSurviveARoundTripAndOnlyOneSensorIsActive() {
        val first = registry.addSensorAndStart("06830130000001", "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.SIBIONICS2, "Sibionics_2_001")
        val second = registry.addSensorAndStart("06830130000002", "AA:BB:CC:DD:EE:02", null, SibionicsConstants.Variant.EU, "Sibionics2_002")

        assertEquals(2, registry.persistedRecords().size)
        assertEquals(second.sensorId, registry.activeSensorId())
        assertEquals("AA:BB:CC:DD:EE:01", registry.findRecord(first.sensorId)?.address)

        val restored = SibionicsRegistry(fake.prefs)
        assertEquals(second.sensorId, restored.activeSensorId())
        assertEquals(first.sensorId, restored.findRecord(first.sensorId)?.sensorId)
    }

    @Test
    fun algorithmCheckpointAndLastReadingRoundTrip() {
        val record = registry.addSensorAndStart("06830130000001", "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.EU, "Sibionics2_001")
        val state = byteArrayOf(1, 2, 3, 4, 5)
        registry.saveAlgorithmCheckpoint(record.sensorId, 42, state)
        registry.saveLastReading(record.sensorId, 1_700_000_000_000L, 123.4f, 98.7f)

        assertEquals(42, registry.loadLastIndex(record.sensorId))
        assertTrue(state.contentEquals(registry.loadAlgorithmState(record.sensorId)!!))
        assertEquals(Triple(1_700_000_000_000L, 123.4f, 98.7f), registry.loadLastReading(record.sensorId))
        registry.clearAlgorithmState(record.sensorId)
        assertNull(registry.loadAlgorithmState(record.sensorId))
    }

    @Test
    fun qrGatingAcceptsTheFramedFormatAndRejectsNoise() {
        assertNotNull(registry.buildIdentity("\u001D0106972831641476112602081727080710LT46260201C\u001D21EU2VCZUQPSHD5Q", null, SibionicsConstants.Variant.EU))
        assertTrue(!registry.isSupportedQrPayload("not-a-qr"))
    }

    @Test
    fun sensitivityOverrideAndSelectionRoundTrip() {
        val record = registry.addSensorAndStart("06830130000001", "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.EU, "Sibionics2_001")
        assertEquals(SibionicsAlgorithmSelection.STOCK, registry.loadAlgorithmSelection(record.sensorId))
        registry.saveAlgorithmSelection(record.sensorId, SibionicsAlgorithmSelection.ADAPTIVE_V2)
        registry.saveAlgorithmSensitivityOverride(record.sensorId, 1.73f)
        assertEquals(SibionicsAlgorithmSelection.ADAPTIVE_V2, registry.loadAlgorithmSelection(record.sensorId))
        assertEquals(1.73f, registry.loadAlgorithmSensitivityOverride(record.sensorId)!!, 0.0001f)
    }
}
