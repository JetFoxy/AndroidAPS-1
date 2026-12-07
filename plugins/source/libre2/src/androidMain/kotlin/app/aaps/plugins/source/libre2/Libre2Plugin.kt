package app.aaps.plugins.source.libre2

import android.content.Context
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * Direct Libre 1/2 reader: BLE streaming only. The ported numeric pipeline has not run on a
 * physical sensor, so this plugin stays experimental until the differential vectors and a hardware
 * run both hold.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(570)
@SingleIn(AppScope::class)
@Inject
class Libre2Plugin(
    private val context: Context,
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    preferences: Preferences,
    notificationManager: NotificationManager,
    private val persistenceLayer: PersistenceLayer,
) : PluginBaseWithPreferences(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.libre2))
        .description(TextRef.AndroidRes(R.string.description_source_libre2))
        .composeContent { _ -> Libre2PluginContent() },
    emptyList(),
    aapsLogger,
    rh,
    preferences,
    notificationManager,
), BgSource {

    // Lazy: a disabled plugin must not start the client's handler thread.
    private val clientDelegate = lazy { Libre2Client(context, aapsLogger, Libre2Store(context), persistenceLayer, preferences) }
    private val client by clientDelegate

    override fun getPreferenceScreenContent(): PreferenceSubScreenDef = PreferenceSubScreenDef(
        key = "bg_source_settings",
        title = pluginDescription.pluginName!!,
        items = listOf(
            BooleanKey.BgSourceUploadToNs,
            BooleanKey.BgSourceCreateSensorChange,
        ),
        icon = pluginDescription.icon,
    )

    override suspend fun onStart() {
        super.onStart()
        if (!isEnabled()) return
        client.start()
    }

    override suspend fun onStop() {
        if (clientDelegate.isInitialized()) client.stop()
        super.onStop()
    }
}
