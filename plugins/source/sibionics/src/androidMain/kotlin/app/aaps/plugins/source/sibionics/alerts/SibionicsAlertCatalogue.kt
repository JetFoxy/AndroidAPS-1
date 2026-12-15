package app.aaps.plugins.source.sibionics.alerts

import app.aaps.core.interfaces.alerts.AlertKind
import app.aaps.core.interfaces.alerts.AlertKindCatalogue
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.sibionics.SibionicsPlugin
import app.aaps.plugins.source.sibionics.SibionicsStrings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding

/** The driver's kinds in the alert settings, shown while Sibionics is the BG source (A8). */
@ContributesIntoSet(AppScope::class, binding = binding<AlertKindCatalogue>())
@Inject
class SibionicsAlertCatalogue(private val activePlugin: ActivePlugin) : AlertKindCatalogue {

    override val title: TextRef = SibionicsStrings.sibionics
    override val kinds: List<AlertKind> = SibionicsAlertKind.entries
    override fun inUse(): Boolean = activePlugin.activeBgSource is SibionicsPlugin
}
