package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.source.BgSource
import app.aaps.plugins.source.sibionics.alerts.SibionicsAlertCatalogue
import app.aaps.plugins.source.sibionics.alerts.SibionicsAlertKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class SibionicsAlertCatalogueTest {

    private val activePlugin: ActivePlugin = mock()
    private val catalogue = SibionicsAlertCatalogue(activePlugin)

    @Test
    fun everyKindIsInTheCatalogue() {
        assertEquals(SibionicsAlertKind.entries, catalogue.kinds)
    }

    /** Shown in Settings > Alerts while the driver is the BG source (A8). */
    @Test
    fun theKindsAreInUseWhileSibionicsIsTheBgSource() {
        whenever(activePlugin.activeBgSource).thenReturn(mock<SibionicsPlugin>())
        assertTrue(catalogue.inUse())
    }

    @Test
    fun theKindsAreNotInUseWhileAnotherSourceIsChosen() {
        whenever(activePlugin.activeBgSource).thenReturn(mock<BgSource>())
        assertFalse(catalogue.inUse())
    }
}
