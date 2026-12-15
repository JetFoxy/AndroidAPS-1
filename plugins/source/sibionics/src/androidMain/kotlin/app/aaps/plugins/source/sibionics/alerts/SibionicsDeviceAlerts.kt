package app.aaps.plugins.source.sibionics.alerts

import app.aaps.core.interfaces.alerts.Alert
import app.aaps.core.interfaces.alerts.AlertAction
import app.aaps.core.interfaces.alerts.AlertLifetime
import app.aaps.core.interfaces.alerts.Alerts
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.sibionics.SibionicsRegistry

/**
 * Raises and resolves the driver's alerts through [Alerts], the one way to the user (`_docs/CGM_DESIGN.md`, section 5).
 *
 * The time an alert was first seen is kept in [registry] per sensor and key (A4): a repeated raise keeps it, so the
 * same occurrence does not ring again and a silence the user gave it still holds, also after a restart. It is cleared
 * when the condition is over, so a new occurrence has a new time and rings at once.
 */
internal class SibionicsDeviceAlerts(
    private val alerts: Alerts,
    private val registry: SibionicsRegistry,
    private val sensorId: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    fun raise(
        kind: SibionicsAlertKind,
        text: TextRef? = null,
        lifetime: AlertLifetime,
        action: AlertAction? = null,
    ) {
        val sensorId = sensorId() ?: return
        val severity = kind.effect.severity ?: return
        alerts.raise(
            Alert(
                kind = kind,
                key = kind.key,
                severity = severity,
                title = kind.title,
                text = text,
                raisedAt = registry.alertRaisedAt(sensorId, kind.key, clock()),
                action = action,
                lifetime = lifetime,
            ),
        )
    }

    /** The condition is over, or its event was answered: the alert ends and a later one is a new occurrence. */
    fun resolve(kind: SibionicsAlertKind) {
        sensorId()?.let { registry.clearAlertRaisedAt(it, kind.key) }
        alerts.resolve(SibionicsAlertKind.SOURCE, kind.key)
    }

    /** Whether the condition of [kind] is raised now, also from before a restart: its occurrence is not over. */
    fun isRaised(kind: SibionicsAlertKind): Boolean {
        val sensorId = sensorId() ?: return false
        return registry.loadAlertRaisedAt(sensorId, kind.key) != null
    }

    /**
     * The driver stopped or another source was chosen: every alert of it ends (A6). The stored times stay, so a start
     * that finds the same condition again raises it with the same time and a silence still holds.
     */
    fun resolveAll() = alerts.resolveAll(SibionicsAlertKind.SOURCE)
}
