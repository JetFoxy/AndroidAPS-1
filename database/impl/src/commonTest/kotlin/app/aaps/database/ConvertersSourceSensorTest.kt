package app.aaps.database

import app.aaps.database.entities.GlucoseValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The `sourceSensor` column holds the entry name. Entries that were merged into one no longer exist
 * under their old name, so reading an old row depends on [LEGACY_SOURCE_SENSOR_NAMES]. Without it
 * those rows would come back as `UNKNOWN`, losing the sensor and also pulling old readings into the
 * flat check.
 *
 * In `commonTest`, so this runs through Kotlin/Native as well as the JVM.
 */
class ConvertersSourceSensorTest {

    private val converters = Converters()

    @Test
    fun `current names read back unchanged`() {
        GlucoseValue.SourceSensor.entries.forEach { entry ->
            assertEquals(entry, converters.toSourceSensor(entry.name), entry.name)
        }
    }

    @Test
    fun `names written before the dexcom entries were merged keep their sensor`() {
        assertEquals(GlucoseValue.SourceSensor.DEXCOM_UNKNOWN, converters.toSourceSensor("DEXCOM_NATIVE_UNKNOWN"))
        assertEquals(GlucoseValue.SourceSensor.DEXCOM_G6, converters.toSourceSensor("DEXCOM_G6_NATIVE"))
        assertEquals(GlucoseValue.SourceSensor.DEXCOM_G6, converters.toSourceSensor("DEXCOM_G6_NATIVE_XDRIP"))
        assertEquals(GlucoseValue.SourceSensor.DEXCOM_G7, converters.toSourceSensor("DEXCOM_G7_NATIVE"))
        assertEquals(GlucoseValue.SourceSensor.DEXCOM_G7, converters.toSourceSensor("DEXCOM_G7_NATIVE_XDRIP"))
        assertEquals(GlucoseValue.SourceSensor.DEXCOM_G7, converters.toSourceSensor("DEXCOM_G7_XDRIP"))
    }

    @Test
    fun `every libre 1 bridge name keeps the libre 1 sensor`() {
        listOf(
            "LIBRE_1_OTHER", "LIBRE_1_NET", "LIBRE_1_BLUE", "LIBRE_1_PL", "LIBRE_1_BLUCON", "LIBRE_1_TOMATO",
            "LIBRE_1_RF", "LIBRE_1_LIMITTER", "LIBRE_1_BUBBLE", "LIBRE_1_ATOM", "LIBRE_1_GLIMP"
        ).forEach { assertEquals(GlucoseValue.SourceSensor.LIBRE_1, converters.toSourceSensor(it), it) }
    }

    @Test
    fun `remaining merged names keep their sensor`() {
        assertEquals(GlucoseValue.SourceSensor.LIBRE_2, converters.toSourceSensor("LIBRE_2_NATIVE"))
        assertEquals(GlucoseValue.SourceSensor.SIBIONIC_UNKNOWN, converters.toSourceSensor("SIBIONIC"))
        assertEquals(GlucoseValue.SourceSensor.SINOCARE, converters.toSourceSensor("SINO"))
    }

    @Test
    fun `no legacy name is also a current name`() {
        val current = GlucoseValue.SourceSensor.entries.map { it.name }.toSet()
        LEGACY_SOURCE_SENSOR_NAMES.keys.forEach { assertTrue(it !in current, it) }
    }

    /**
     * `migration40to41` derives its rewrite directly from [LEGACY_SOURCE_SENSOR_NAMES], so there is no
     * second spelling of the pairs to drift out of agreement. This only pins that the map is non-empty
     * and every value is a real entry, which is what the migration's CASE needs.
     */
    @Test
    fun `the legacy map names only real entries`() {
        assertTrue(LEGACY_SOURCE_SENSOR_NAMES.isNotEmpty())
        val current = GlucoseValue.SourceSensor.entries.toSet()
        LEGACY_SOURCE_SENSOR_NAMES.values.forEach { assertTrue(it in current, it.name) }
    }

    @Test
    fun `an unknown name does not throw`() {
        assertEquals(GlucoseValue.SourceSensor.UNKNOWN, converters.toSourceSensor("SOMETHING_REMOVED_LATER"))
        assertNull(converters.toSourceSensor(null))
    }
}
