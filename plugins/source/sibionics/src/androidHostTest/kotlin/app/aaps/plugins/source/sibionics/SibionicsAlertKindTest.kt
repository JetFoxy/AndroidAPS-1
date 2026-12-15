package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.alerts.AlertGroup
import app.aaps.core.interfaces.alerts.AlertOrigin
import app.aaps.core.interfaces.alerts.DosingEffect
import app.aaps.plugins.source.sibionics.alerts.SibionicsAlertKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsAlertKindTest {

    /** The ids are stored with the user's choice: a renamed id would quietly drop what the user chose for it. */
    @Test
    fun theIdsStayAsTheyAre() {
        assertEquals(
            listOf(
                "sibionics.sibionics_signal_lost",
                "sibionics.sibionics_sensor_expired",
                "sibionics.sibionics_reset_reminder_title",
                "sibionics.sibionics_sensor_error",
            ),
            SibionicsAlertKind.entries.map { it.id },
        )
    }

    /** The keys name the stored raisedAt and the alert: a rename would lose a running condition. */
    @Test
    fun theKeysStayAsTheyAre() {
        assertEquals(listOf("link", "expired", "reset", "error"), SibionicsAlertKind.entries.map { it.key })
    }

    /** What each state does to dosing, as the acceptance decides it (A3). */
    @Test
    fun eachStateHasItsDosingEffect() {
        assertEquals(DosingEffect.NOW, SibionicsAlertKind.LINK.effect)
        assertEquals(DosingEffect.SOON, SibionicsAlertKind.EXPIRED.effect)
        assertEquals(DosingEffect.ACTION, SibionicsAlertKind.RESET.effect)
        assertEquals(DosingEffect.INFO, SibionicsAlertKind.ERROR.effect)
    }

    /** A kind whose state affects dosing always rings: the user cannot set it to Silent or Off (A7). */
    @Test
    fun onlyTheKindsThatAffectDosingAreProtected() {
        assertTrue(SibionicsAlertKind.LINK.isProtected)
        assertTrue(SibionicsAlertKind.EXPIRED.isProtected)
        assertFalse(SibionicsAlertKind.RESET.isProtected)
        assertFalse(SibionicsAlertKind.ERROR.isProtected)
    }

    /** In the settings a kind follows the CGM group of what it does to dosing (A7). */
    @Test
    fun eachKindIsInTheCgmGroupOfItsEffect() {
        SibionicsAlertKind.entries.forEach { kind ->
            assertEquals(AlertGroup.of(AlertOrigin.CGM, listOf(kind.effect)), kind.group, kind.id)
            assertEquals(kind.group.isProtected, kind.isProtected, kind.id)
            assertEquals(setOfNotNull(kind.effect.severity), kind.levels, kind.id)
        }
    }

    @Test
    fun everyKindIsTheDriversOwn() {
        SibionicsAlertKind.entries.forEach {
            assertEquals(SibionicsAlertKind.SOURCE, it.source)
            assertEquals(AlertOrigin.CGM, it.origin)
        }
    }
}
