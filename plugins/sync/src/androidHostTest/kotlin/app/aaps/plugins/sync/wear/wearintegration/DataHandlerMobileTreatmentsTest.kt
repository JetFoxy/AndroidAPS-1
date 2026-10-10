package app.aaps.plugins.sync.wear.wearintegration

import app.aaps.core.data.model.TB
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.bolus.BatchExecutor
import app.aaps.core.interfaces.bolus.WizardBolusExecutor
import app.aaps.core.interfaces.bolus.WizardExecutor
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.maintenance.ImportExportPrefs
import app.aaps.core.interfaces.nsclient.ProcessedDeviceStatusData
import app.aaps.core.interfaces.pump.PumpStatusProvider
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.receivers.ReceiverStatusStore
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.TrendCalculator
import app.aaps.core.objects.runningMode.RunningModeGuard
import app.aaps.core.objects.wizard.QuickWizard
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever

/**
 * The wear treatment window used to read the running temp basal once per 5-minute step (~66 DB
 * lookups) and cache-miss the profile at every step because the window started on a fresh
 * millisecond each resend (#5241). Both are fixed by one range query on a 5-minute grid.
 */
class DataHandlerMobileTreatmentsTest : TestBaseWithProfile() {

    @Mock private lateinit var loop: Loop
    @Mock private lateinit var processedDeviceStatusData: ProcessedDeviceStatusData
    @Mock private lateinit var receiverStatusStore: ReceiverStatusStore
    @Mock private lateinit var quickWizard: QuickWizard
    @Mock private lateinit var trendCalculator: TrendCalculator
    @Mock private lateinit var commandQueue: CommandQueue
    @Mock private lateinit var uiInteraction: UiInteraction
    @Mock private lateinit var persistenceLayer: PersistenceLayer
    @Mock private lateinit var importExportPrefs: ImportExportPrefs
    @Mock private lateinit var pumpStatusProvider: PumpStatusProvider
    @Mock private lateinit var runningModeGuard: RunningModeGuard
    @Mock private lateinit var wizardBolusExecutor: WizardBolusExecutor
    @Mock private lateinit var batchExecutor: BatchExecutor
    @Mock private lateinit var wizardExecutor: WizardExecutor

    private lateinit var sut: DataHandlerMobile

    private val noTemps = object : ProcessedTbrEbData.TempBasalsInRange {
        override suspend fun at(timestamp: Long): TB? = null
    }

    @BeforeEach
    fun prepare() {
        sut = DataHandlerMobile(
            context, rxBus, aapsLogger, rh, preferences, config,
            iobCobCalculator, processedTbrEbData, smbGlucoseStatusProvider, profileFunction, profileUtil,
            loop, processedDeviceStatusData, receiverStatusStore, quickWizard, trendCalculator, dateUtil,
            constraintsChecker, activePlugin, commandQueue, fabricPrivacy, uiInteraction,
            persistenceLayer, importExportPrefs, decimalFormatter, pumpStatusProvider,
            ch, runningModeGuard, wizardBolusExecutor, batchExecutor, wizardExecutor
        )
        runBlocking {
            whenever(config.appInitialized).thenReturn(true)
            whenever(profileFunction.getProfile()).thenReturn(effectiveProfile)
            whenever(profileFunction.getProfile(any())).thenReturn(effectiveProfile)
            whenever(processedTbrEbData.getTempBasalsIncludingConvertedExtended(any(), any())).thenReturn(noTemps)
            whenever(persistenceLayer.getBolusesFromTimeIncludingInvalid(any(), any())).thenReturn(emptyList())
            whenever(persistenceLayer.getCarbsFromTimeExpanded(any(), any())).thenReturn(emptyList())
        }
    }

    /** ~66 per-step DB lookups per resend became one range query, with one post-loop "now" read left (#5241). */
    @Test
    fun `temp basals are read once for the whole window`() = runTest {
        sut.sendTreatments()

        verifyBlocking(processedTbrEbData) { getTempBasalsIncludingConvertedExtended(any(), any()) }
        verifyBlocking(processedTbrEbData) { getTempBasalIncludingConvertedExtended(any()) }
    }

    /** getProfile caches by the second; a window starting on a fresh millisecond missed it at every step. */
    @Test
    fun `the window starts on the 5 minute grid`() = runTest {
        sut.sendTreatments()

        val from = argumentCaptor<Long>()
        verifyBlocking(processedTbrEbData) { getTempBasalsIncludingConvertedExtended(from.capture(), any()) }
        assertThat(from.firstValue % (5 * 60 * 1000L)).isEqualTo(0L)
    }
}
