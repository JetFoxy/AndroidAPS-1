package app.aaps.plugins.aps.openAPSSMB

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.profiling.Profiler
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.plugins.aps.dynamiccr.DynamicCarbRatioCalculator
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class OpenAPSSMBPluginTest : TestBaseWithProfile() {

    @Mock lateinit var constraintChecker: ConstraintsChecker
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var glucoseStatusProvider: GlucoseStatusProvider
    @Mock lateinit var determineBasalSMB: DetermineBasalSMB
    @Mock lateinit var bgQualityCheck: BgQualityCheck
    @Mock lateinit var tddCalculator: TddCalculator
    @Mock lateinit var profiler: Profiler
    private lateinit var openAPSSMBPlugin: OpenAPSSMBPlugin

    @BeforeEach fun prepare() {
        openAPSSMBPlugin = OpenAPSSMBPlugin(
            aapsLogger, rxBus, constraintChecker, rh, profileFunction, profileUtil, config, activePlugin, insulin,
            iobCobCalculator, hardLimits, preferences, dateUtil, processedTbrEbData, persistenceLayer, glucoseStatusProvider,
            tddCalculator, bgQualityCheck, notificationManager, DynamicCarbRatioCalculator(), determineBasalSMB, profiler, GlucoseStatusCalculatorSMB(aapsLogger, iobCobCalculator, dateUtil, decimalFormatter, deltaCalculator), apsResultProvider, ch,
            fabricPrivacy
        )
    }

    @Test
    fun specialEnableConditionTest() {
        assertThat(openAPSSMBPlugin.specialEnableCondition()).isTrue()
    }

    @Test
    fun specialShowInListConditionTest() {
        assertThat(openAPSSMBPlugin.specialShowInListCondition()).isTrue()
    }

    @Test
    fun `invoke uses converted half basal exercise target for smb iob calculation`() = runBlocking {
        val halfBasalExerciseTargetMmol = 6.7
        val expectedHalfBasalExerciseTarget = profileUtil.convertToMgdlDetect(halfBasalExerciseTargetMmol).toInt()
        val glucoseStatus = object : GlucoseStatus {
            override val glucose: Double = 110.0
            override val noise: Double = 0.0
            override val delta: Double = 0.0
            override val shortAvgDelta: Double = 0.0
            override val longAvgDelta: Double = 0.0
            override val date: Long = now
        }

        whenever(preferences.get(StringKey.GeneralUnits)).thenReturn(GlucoseUnit.MMOL.asText)
        whenever(preferences.get(UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget)).thenReturn(halfBasalExerciseTargetMmol)
        whenever(preferences.get(BooleanKey.ApsUseDynamicSensitivity)).thenReturn(false)
        whenever(preferences.get(BooleanKey.ApsUseSmb)).thenReturn(true)
        whenever(preferences.get(BooleanKey.ApsUseAutosens)).thenReturn(false)
        whenever(profileFunction.getProfile()).thenReturn(effectiveProfile)
        whenever(profileFunction.getUnits()).thenReturn(GlucoseUnit.MMOL)
        whenever(glucoseStatusProvider.glucoseStatusData).thenReturn(glucoseStatus)
        whenever(processedTbrEbData.getTempBasalIncludingConvertedExtended(now)).thenReturn(null)
        whenever(persistenceLayer.getTemporaryTargetActiveAt(now)).thenReturn(null)
        whenever(persistenceLayer.getHeartRatesFromTime(any())).thenReturn(emptyList())
        whenever(constraintChecker.isAutosensModeEnabled()).thenReturn(ConstraintObject(false, aapsLogger))
        whenever(constraintChecker.isAdvancedFilteringEnabled()).thenReturn(ConstraintObject(false, aapsLogger))
        whenever(constraintChecker.getMaxIOBAllowed()).thenReturn(ConstraintObject(0.0, aapsLogger))
        whenever(constraintChecker.getMaxBasalAllowed(any())).thenReturn(ConstraintObject(1.0, aapsLogger))
        whenever(constraintChecker.isUAMEnabled()).thenReturn(ConstraintObject(false, aapsLogger))
        whenever(constraintChecker.isSMBModeEnabled(any())).thenAnswer { it.getArgument(0) }
        whenever(iobCobCalculator.calculateIobArrayForSMB(any(), any(), any(), any())).thenReturn(arrayOf(IobTotal(now)))
        whenever(iobCobCalculator.getMealDataWithWaitingForCalculationFinish()).thenReturn(MealData())
        whenever(determineBasalSMB.determine_basal(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(RT())
        whenever(bgQualityCheck.state).thenReturn(BgQualityCheck.State.UNKNOWN)

        openAPSSMBPlugin.invoke("test", tempBasalFallback = false)

        verify(iobCobCalculator).calculateIobArrayForSMB(any<AutosensResult>(), eq(false), eq(expectedHalfBasalExerciseTarget), eq(false))
    }

}
