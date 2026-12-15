package app.aaps.plugins.source.sibionics.alerts

import app.aaps.core.interfaces.alerts.AlertGroup
import app.aaps.core.interfaces.alerts.AlertKind
import app.aaps.core.interfaces.alerts.AlertOrigin
import app.aaps.core.interfaces.alerts.AlertSeverity
import app.aaps.core.interfaces.alerts.DosingEffect
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.sibionics.SibionicsStrings

/**
 * The kinds of the driver's device and error alerts (`docs/cgm-reference/CGM_DRIVER_ACCEPTANCE.md`, A7).
 *
 * One kind per title the user sees. The severity of each follows what its state does to dosing
 * (`DosingEffect`, decided 2026-11-24), and a kind whose effect affects dosing is protected: the user
 * cannot set it to Silent or Off. The glucose alarms have no kind here: AAPS's own BG alarms raise them.
 *
 * [key] is the alert's key inside [SOURCE], and the name its first-seen time is stored under in the
 * driver's registry (A4).
 */
enum class SibionicsAlertKind(
    override val title: TextRef,
    /** What the state shown under this title does to dosing. */
    val effect: DosingEffect,
    /** The key of its alert: one alert of a kind at a time. */
    val key: String,
) : AlertKind {

    /** No readings now: the link is lost or the sensor does not answer. Rings until the link is back. */
    LINK(SibionicsStrings.sibionics_signal_lost, DosingEffect.NOW, "link"),

    /** The sensor is at its end: readings stop soon unless it is replaced. */
    EXPIRED(SibionicsStrings.sibionics_sensor_expired, DosingEffect.SOON, "expired"),

    /** The Sibionics 2 reset window: the user has to reset the transmitter, dosing is not affected yet. */
    RESET(SibionicsStrings.sibionics_reset_reminder_title, DosingEffect.ACTION, "reset"),

    /** A write or setup step failed: a message to read, usually gone with the next try. */
    ERROR(SibionicsStrings.sibionics_sensor_error, DosingEffect.INFO, "error");

    // A getter, not an initializer: the companion is not initialized while the entries are
    override val id: String get() = "$SOURCE.${(title as TextRef.Named).name}"
    override val source: String get() = SOURCE
    override val origin: AlertOrigin get() = AlertOrigin.CGM
    override val isProtected: Boolean = effect.affectsDosing
    override val group: AlertGroup = AlertGroup.of(origin, listOf(effect))

    // The level of its alert is its effect's
    override val levels: Set<AlertSeverity> = setOfNotNull(effect.severity)

    companion object {

        /** The source of every Sibionics alert. */
        const val SOURCE = "sibionics"
    }
}
