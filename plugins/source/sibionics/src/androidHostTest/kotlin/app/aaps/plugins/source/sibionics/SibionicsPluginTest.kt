package app.aaps.plugins.source.sibionics

import android.content.Context
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.source.sibionics.keys.SibionicsAdvancedBooleanKey
import app.aaps.plugins.source.sibionics.keys.SibionicsAdvancedDoubleKey
import app.aaps.plugins.source.sibionics.keys.SibionicsAdvancedKey
import app.aaps.plugins.source.sibionics.keys.SibionicsPluginKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class SibionicsPluginTest {

    private fun plugin(prefs: FakePreferences): SibionicsPlugin =
        SibionicsPlugin(
            mock(Context::class.java),
            mock(AAPSLogger::class.java),
            mock(TextResolver::class.java),
            prefs.prefs,
            mock(Config::class.java),
            mock(NotificationManager::class.java),
            mock(PersistenceLayer::class.java),
            mock(ActivePlugin::class.java),
        )

    @Test
    fun emittedMgdlValuesReachGlucoseValuesWithoutAnotherConversion() {
        val values = plugin(FakePreferences()).buildGlucoseValues(
            listOf(
                SibionicsBleManager.EmittedReading(
                    1_700_000_000L, 123.4f, 98.7f, 34f, 0f, 2, true,
                    trendArrow = TrendArrow.FORTY_FIVE_UP,
                ),
            ),
        )
        assertEquals(1, values.size)
        assertEquals(123.4, values[0].value, 0.0001)
        assertEquals(98.7, values[0].raw ?: 0.0, 0.0001)
        assertEquals(SourceSensor.SIBIONICS_NATIVE, values[0].sourceSensor)
        assertEquals(TrendArrow.FORTY_FIVE_UP, values[0].trendArrow)
    }

    @Test
    fun advancedSettingsAreAppliedToTheActiveSensor() {
        val prefs = FakePreferences()
        val plugin = plugin(prefs)
        val record = SibionicsRegistry(prefs.prefs).addSensorAndStart(null, "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.EU, "Sibionics2_001")
        prefs.store[SibionicsAdvancedKey.AlgorithmSelection.key] = SibionicsAlgorithmSelection.ADAPTIVE_V2.storageId.toString()
        prefs.store[SibionicsAdvancedKey.SensitivityOverride.key] = "1.73"
        prefs.store[SibionicsAdvancedKey.AutoResetDays.key] = "300"

        plugin.applyAdvancedSettings(record.sensorId)

        val registry = SibionicsRegistry(prefs.prefs)
        assertEquals(SibionicsAlgorithmSelection.ADAPTIVE_V2, registry.loadAlgorithmSelection(record.sensorId))
        assertEquals(1.73f, registry.loadAlgorithmSensitivityOverride(record.sensorId) ?: 0f, 0.0001f)
        assertEquals(300, registry.loadAutoResetDays(record.sensorId))
    }

    @Test
    fun theModelCalibrationAndSensitivityKeysComposeTheSelection() {
        val prefs = FakePreferences()
        val plugin = plugin(prefs)
        val record = SibionicsRegistry(prefs.prefs).addSensorAndStart(null, "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.SIBIONICS2, "Sibionics2_001")
        prefs.store[SibionicsAdvancedKey.AlgorithmModel.key] = SibionicsCustomAlgorithmModel.ADAPTIVE_V2.storageBase.toString()
        prefs.store[SibionicsAdvancedBooleanKey.SensorCalibration.key] = "true"
        prefs.store[SibionicsAdvancedBooleanKey.SensitivityOverrideEnabled.key] = "true"
        prefs.store[SibionicsAdvancedDoubleKey.SensitivityValue.key] = "1.33"

        plugin.applyAdvancedSettings(record.sensorId)

        val registry = SibionicsRegistry(prefs.prefs)
        assertEquals(SibionicsAlgorithmSelection.ADAPTIVE_V2_CALIBRATED, registry.loadAlgorithmSelection(record.sensorId))
        assertEquals(1.33f, registry.loadAlgorithmSensitivityOverride(record.sensorId) ?: 0f, 0.0001f)
    }

    @Test
    fun anOutOfRangeOverrideFallsBackToAuto() {
        val prefs = FakePreferences()
        val plugin = plugin(prefs)
        val record = SibionicsRegistry(prefs.prefs).addSensorAndStart(null, "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.SIBIONICS2, "Sibionics2_001")
        prefs.store[SibionicsAdvancedBooleanKey.SensitivityOverrideEnabled.key] = "true"
        prefs.store[SibionicsAdvancedDoubleKey.SensitivityValue.key] = "3.5"

        plugin.applyAdvancedSettings(record.sensorId)

        assertEquals(null, SibionicsRegistry(prefs.prefs).loadAlgorithmSensitivityOverride(record.sensorId))
    }

    @Test
    fun theLegacySelectionAndSensitivityKeysStillApply() {
        val prefs = FakePreferences()
        val plugin = plugin(prefs)
        val record = SibionicsRegistry(prefs.prefs).addSensorAndStart(null, "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.SIBIONICS2, "Sibionics2_001")
        prefs.store[SibionicsAdvancedKey.AlgorithmSelection.key] = SibionicsAlgorithmSelection.STOCK_CALIBRATED.storageId.toString()
        prefs.store[SibionicsAdvancedKey.SensitivityOverride.key] = "1.73"

        plugin.applyAdvancedSettings(record.sensorId)

        val registry = SibionicsRegistry(prefs.prefs)
        assertEquals(SibionicsAlgorithmSelection.STOCK_CALIBRATED, registry.loadAlgorithmSelection(record.sensorId))
        assertEquals(1.73f, registry.loadAlgorithmSensitivityOverride(record.sensorId) ?: 0f, 0.0001f)
    }

    @Test
    fun defaultAlgorithmSelectionIsStock() {
        val prefs = FakePreferences()
        val record = SibionicsRegistry(prefs.prefs).addSensorAndStart(null, "AA:BB:CC:DD:EE:01", null, SibionicsConstants.Variant.EU, "Sibionics2_001")
        assertEquals(SibionicsAlgorithmSelection.STOCK, SibionicsRegistry(prefs.prefs).loadAlgorithmSelection(record.sensorId))
        assertTrue(SibionicsPluginKey.QrPayload.key == "sibionics_qr_payload")
    }
}
