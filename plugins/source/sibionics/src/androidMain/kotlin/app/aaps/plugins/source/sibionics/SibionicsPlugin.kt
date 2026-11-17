package app.aaps.plugins.source.sibionics

import android.content.Context
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.plugins.source.sibionics.keys.SibionicsPluginKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.runBlocking

/** Native Sibionics BG source: owns the driver lifecycle and inserts values into AAPS. */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(550)
@SingleIn(AppScope::class)
@Inject
class SibionicsPlugin(
    private val context: Context,
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    private val prefs: Preferences,
    config: Config,
    private val aapsNotifications: NotificationManager,
    private val persistenceLayer: PersistenceLayer,
    private val activePlugin: ActivePlugin,
) : PluginBaseWithPreferences(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.sibionics))
        .description(TextRef.AndroidRes(R.string.description_source_sibionics))
        .preferencesVisibleInSimpleMode(false),
    SibionicsPluginKey.entries.toList(),
    aapsLogger,
    rh,
    prefs,
    aapsNotifications,
), BgSource {

    private val registry = SibionicsRegistry(prefs)
    private var manager: SibionicsBleManager? = null

    @Volatile
    override var sensorBatteryLevel: Int = 0

    @Volatile
    private var sensorError = false

    override fun hasSensorError(): Boolean = sensorError

    override suspend fun onStart() {
        super.onStart()
        if (!isEnabled()) return
        val record = registry.activeRecord() ?: pairFromPreferences() ?: return
        warnAboutDuplicateSiAppSource()
        val listener = object : SibionicsBleManager.Listener {
            override fun onReadings(readings: List<SibionicsBleManager.EmittedReading>) {
                runBlocking { persistenceLayer.insertCgmSourceData(Sources.Sibionics, buildGlucoseValues(readings), emptyList(), null) }
            }

            override fun onStatus(status: String) {
                aapsLogger.debug(app.aaps.core.interfaces.logging.LTag.BGSOURCE) { "Sibionics: $status" }
            }

            override fun onBattery(percent: Int?) {
                sensorBatteryLevel = percent ?: 0
            }

            override fun onError(message: String) {
                sensorError = true
                aapsNotifications.post(NotificationId.SIBIONICS_SENSOR_ERROR, message)
            }

            override fun onDisconnected() {
                sensorError = true
                aapsNotifications.post(NotificationId.SIBIONICS_SIGNAL_LOST, "Sibionics signal lost")
            }
        }
        manager = SibionicsBleManager.create(context, record, registry, listener).also { it.start() }
    }

    override suspend fun onStop() {
        manager?.stop()
        manager = null
        super.onStop()
    }

    private fun pairFromPreferences(): SibionicsRegistry.SensorRecord? {
        val qr = prefs.get(SibionicsPluginKey.QrPayload)
        val address = prefs.get(SibionicsPluginKey.BleAddress)
        if (qr.isBlank()) return null
        val variant = when (prefs.get(SibionicsPluginKey.Variant)) {
            SibionicsPluginKey.VARIANT_HEMATONIX -> SibionicsConstants.Variant.HEMATONIX
            SibionicsPluginKey.VARIANT_CHINESE -> SibionicsConstants.Variant.CHINESE
            SibionicsPluginKey.VARIANT_SIBIONICS2 -> SibionicsConstants.Variant.SIBIONICS2
            SibionicsPluginKey.VARIANT_GS3 -> SibionicsConstants.Variant.GS3
            else -> SibionicsConstants.Variant.EU
        }
        return registry.addSensorAndStart(qr, address, null, variant, null)
    }

    private fun warnAboutDuplicateSiAppSource() {
        val duplicate = runCatching {
            activePlugin.getPluginsList().any {
                it.isEnabled() && it::class.simpleName?.contains("SiApp", ignoreCase = true) == true ||
                    it.isEnabled() && it::class.simpleName?.contains("Sino", ignoreCase = true) == true
            }
        }.getOrDefault(false)
        if (duplicate) {
            aapsNotifications.post(NotificationId.SIBIONICS_SENSOR_ERROR, context.getString(R.string.sibionics_duplicate_source))
        }
    }

    internal fun buildGlucoseValues(readings: List<SibionicsBleManager.EmittedReading>): List<GV> =
        readings.map { reading ->
            GV(
                timestamp = reading.sampleMs,
                value = reading.glucoseMgdl.toDouble(),
                raw = reading.rawMgdl.toDouble(),
                noise = null,
                trendArrow = TrendArrow.NONE,
                sourceSensor = SourceSensor.SIBIONICS_NATIVE,
            )
        }
}
