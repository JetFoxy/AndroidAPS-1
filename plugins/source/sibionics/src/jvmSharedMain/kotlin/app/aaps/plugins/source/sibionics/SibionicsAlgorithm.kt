package app.aaps.plugins.source.sibionics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import app.aaps.plugins.source.sibionics.GlucoseUncertainty
import app.aaps.plugins.source.sibionics.adaptive2.AdaptiveV2Diagnostics
import app.aaps.plugins.source.sibionics.adaptive2.AdaptiveV2Reference
import app.aaps.plugins.source.sibionics.adaptive2.ProbabilisticGlucoseEstimate
import app.aaps.plugins.source.sibionics.adaptive2.SibionicsAdaptiveV2Context

enum class SibionicsAlgorithmMode {
    LIVE,
    REPLAY,
}

internal data class SibionicsChemicalSignal(
    val mmol: Float,
    val qualityFlags: Int,
)

/**
 * Sensor observation handed to our own models.
 *
 * [calibratedMmol] is the validated raw sensor value; [activeSensitivity] is
 * the configured sensitivity. There is no vendor algorithm in this driver, so
 * nothing here is vendor output — the models that need drift or compensation
 * knowledge estimate it themselves.
 */
internal data class SibionicsSensorObservation(
    /** Validated raw observation in mmol/L. */
    val calibratedMmol: Float,
    /** The uncalibrated signal. Diagnostics only. */
    val chemicalMmol: Float,
    /** Reserved; always zero in synthesized observations. */
    val sensorStateCompensationMmol: Float,
    val qualityFlags: Int,
    /** Configured sensitivity as recorded at pairing. */
    val factorySensitivity: Float,
    /** The sensitivity currently in effect; equals [factorySensitivity]. */
    val activeSensitivity: Float,
    /** Sensor minute index; doubles as sensor age. */
    val sensorAgeMinutes: Int,
    /** Kept for snapshot compatibility; always zero in synthesized observations. */
    val family: Int,
) {
    val isUsable: Boolean
        get() = calibratedMmol.isFinite() && calibratedMmol > 0f &&
            activeSensitivity.isFinite() && activeSensitivity > 0f
}

enum class SibionicsAlgorithmSelection(val storageId: Int) {
    STOCK(0),
    STOCK_CALIBRATED(1),
    STATE_MODEL(2),
    STATE_MODEL_CALIBRATED(3),
    BALANCED_TRACKER(4),
    BALANCED_TRACKER_CALIBRATED(5),
    RESPONSIVE_ESTIMATOR(6),
    RESPONSIVE_ESTIMATOR_CALIBRATED(7),
    ADAPTIVE_V2(8),
    ADAPTIVE_V2_CALIBRATED(9);

    val calibrationEnabled: Boolean get() = storageId and 1 != 0
    val model: SibionicsCustomAlgorithmModel
        get() = SibionicsCustomAlgorithmModel.fromStorage(storageId and MODEL_MASK)
    val customModelEnabled: Boolean get() = model != SibionicsCustomAlgorithmModel.STOCK

    fun withCalibration(enabled: Boolean): SibionicsAlgorithmSelection =
        fromStorage(if (enabled) storageId or CALIBRATION_BIT else storageId and CALIBRATION_BIT.inv())

    fun withModel(model: SibionicsCustomAlgorithmModel): SibionicsAlgorithmSelection =
        fromStorage(model.storageBase or (storageId and CALIBRATION_BIT))

    companion object {
        private const val CALIBRATION_BIT = 1

        /**
         * Model bits of [storageId]. Widened from 6 to 14 when Adaptive V2 was
         * added at base 8; the four legacy ids keep their exact values, so a
         * stored selection made before V2 existed still decodes to the same
         * model.
         */
        const val MODEL_MASK = 14
        val DEFAULT = STOCK_CALIBRATED

        fun fromStorage(value: Int): SibionicsAlgorithmSelection =
            entries.firstOrNull { it.storageId == value } ?: STOCK
    }
}

enum class SibionicsCustomAlgorithmModel(val storageBase: Int) {
    STOCK(0),
    STATE_MODEL(2),
    BALANCED_TRACKER(4),
    RESPONSIVE_ESTIMATOR(6),

    /**
     * Independent probabilistic estimator. Experimental, and deliberately not
     * the default: stock behaviour is unchanged for every existing selection.
     */
    ADAPTIVE_V2(8);

    /** True when the model reports a credible interval alongside its value. */
    val providesUncertainty: Boolean get() = this == ADAPTIVE_V2

    companion object {
        fun fromStorage(value: Int): SibionicsCustomAlgorithmModel =
            entries.firstOrNull { it.storageBase == value } ?: STOCK
    }
}

/**
 * Driver-facing Sibionics algorithm.
 *
 * Every valid one-minute packet produces a value. The stock baseline is the
 * validated raw sensor value; our own models consume it unchanged.
 */
class SibionicsAlgorithmContext(
    private val sensorId: String,
) {
    private var configuredSensitivity = 1.27f
    private val adaptiveCore = SibionicsAdaptiveAlgorithmContext()
    private val balancedCore = SibionicsBalancedAlgorithmContext()
    private val responsiveCore = SibionicsResponsiveAlgorithmContext()
    private val adaptiveV2Core = SibionicsAdaptiveV2Context()
    private var latestV2Estimate: ProbabilisticGlucoseEstimate? = null
    private var lastRawMmol = Float.NaN
    private var lastIndex = -1

    /**
     * Adaptive V1 run in parallel purely to give the diagnostics trace a
     * comparison column. Created only while tracing is enabled, advanced with
     * the same prepared measurement, and never consulted for the emitted value.
     */
    private var shadowV1: SibionicsAdaptiveAlgorithmContext? = null
    private var latestShadowV1Mmol = Float.NaN
    private var selection = SibionicsAlgorithmSelection.STOCK

    fun configure(
        @Suppress("unused") shortCode: String,
        sensitivity: Float,
        @Suppress("UNUSED_PARAMETER") variant: SibionicsConstants.Variant = SibionicsConstants.Variant.CHINESE,
        selection: SibionicsAlgorithmSelection = SibionicsAlgorithmSelection.STOCK,
    ) {
        adaptiveCore.configure(sensitivity)
        balancedCore.configure(sensitivity)
        responsiveCore.configure(sensitivity)
        adaptiveV2Core.configure(sensitivity)
        configuredSensitivity = sensitivity
        shadowV1 = null
        this.selection = selection
    }

    fun setSelection(selection: SibionicsAlgorithmSelection) {
        if (this.selection == selection) return
        this.selection = selection
        resetCustomModels()
    }

    fun reset() {
        adaptiveCore.reset()
        balancedCore.reset()
        responsiveCore.reset()
        adaptiveV2Core.reset()
        latestV2Estimate = null
        shadowV1 = null
        latestShadowV1Mmol = Float.NaN
        lastRawMmol = Float.NaN
        lastIndex = -1
    }

    /**
     * Posterior of the most recent Adaptive V2 sample, or null for every other
     * model. Callers use this for uncertainty display and probability queries;
     * it is never required to produce a glucose value.
     */
    fun latestProbabilisticEstimate(): ProbabilisticGlucoseEstimate? =
        latestV2Estimate.takeIf { selection.model == SibionicsCustomAlgorithmModel.ADAPTIVE_V2 }

    /** Generic uncertainty for the most recent sample, in mmol/L. */
    fun latestUncertaintyMmol(): GlucoseUncertainty? =
        latestProbabilisticEstimate()?.takeIf { it.isUsable }?.let {
            GlucoseUncertainty(
                lower = it.lower90Mmol,
                upper = it.upper90Mmol,
                intervalMass = GlucoseUncertainty.DEFAULT_INTERVAL_MASS,
                confidence = it.confidence,
                artifactProbability = it.artifactProbability,
            )
        }

    /** Posterior P(glucose < threshold) for the most recent Adaptive V2 sample. */
    fun probabilityBelowMmol(thresholdMmol: Float): Float =
        if (selection.model == SibionicsCustomAlgorithmModel.ADAPTIVE_V2) {
            adaptiveV2Core.probabilityBelow(thresholdMmol)
        } else {
            Float.NaN
        }

    /**
     * How far the fingerstick references folded into the last sample moved
     * Adaptive V2's level, mmol/L; zero for other models and for a sample with
     * no reference. A replay reads it to blend the correction into the minutes
     * before the stick.
     */
    fun latestReferenceShiftMmol(): Float =
        if (selection.model == SibionicsCustomAlgorithmModel.ADAPTIVE_V2) {
            adaptiveV2Core.latestReferenceShiftMmol()
        } else {
            0f
        }

    /** Enables the Adaptive V2 developer trace, retaining at most [capacity] rows. */
    fun enableV2Diagnostics(capacity: Int) = adaptiveV2Core.enableDiagnostics(capacity)

    fun v2Diagnostics(): List<AdaptiveV2Diagnostics> = adaptiveV2Core.diagnostics()

    fun v2DiagnosticsCsv(): String = adaptiveV2Core.diagnosticsCsv()

    fun process(
        rawMmol: Float,
        temperatureC: Float,
        index: Int,
        mode: SibionicsAlgorithmMode,
        impedance: Float = Float.NaN,
        eventTimeMs: Long = 0L,
        calibrationAnchors: List<SibionicsCalibrationAnchor> = emptyList(),
    ): Float {
        val stock = processStock(rawMmol, temperatureC, index, mode)
        if (!stock.isFinite()) return Float.NaN
        val measurement = if (selection.calibrationEnabled) {
            adaptiveCore.applyIntegratedCalibration(stock, eventTimeMs, calibrationAnchors)
        } else {
            stock
        }
        return processPreparedMeasurement(
            stockMmol = stock,
            measurementMmol = measurement,
            rawMmol = rawMmol,
            temperatureC = temperatureC,
            index = index,
            impedance = impedance,
            eventTimeMs = eventTimeMs,
            // Adaptive V2 consumes anchors as direct observations of its own
            // glucose state, so it needs them unmapped — the stock-calibrated
            // `measurement` above is not a calibration path it can use.
            calibrationAnchors = calibrationAnchors,
        )
    }

    fun calibrationEnabled(): Boolean = selection.calibrationEnabled

    /**
     * Applies the integrated calibration used by the `*_CALIBRATED` selections to an already
     * prepared stock value. STOCK returns the value untouched: user calibration belongs to AAPS's
     * linear calibration there, and stacking both would correct twice.
     */
    fun applyIntegratedCalibration(
        stockMmol: Float,
        eventTimeMs: Long,
        anchors: List<SibionicsCalibrationAnchor>,
    ): Float =
        if (selection.calibrationEnabled) {
            adaptiveCore.applyIntegratedCalibration(stockMmol, eventTimeMs, anchors)
        } else {
            stockMmol
        }

    /** Returns the validated raw value; no vendor algorithm is involved. */
    fun processStock(
        rawMmol: Float,
        @Suppress("UNUSED_PARAMETER") temperatureC: Float,
        index: Int,
        @Suppress("UNUSED_PARAMETER") mode: SibionicsAlgorithmMode,
    ): Float {
        if (!rawMmol.isFinite() || rawMmol <= 0f || rawMmol > MAX_VALID_MMOL) return Float.NaN
        lastRawMmol = rawMmol
        lastIndex = index
        return nativeRound(rawMmol)
    }

    /**
     * Feeds a prepared measurement through the optional adaptive state model.
     */
    internal fun processPreparedMeasurement(
        stockMmol: Float,
        measurementMmol: Float,
        rawMmol: Float,
        temperatureC: Float,
        index: Int,
        impedance: Float = Float.NaN,
        eventTimeMs: Long = 0L,
        chemicalSignal: SibionicsChemicalSignal? = null,
        calibrationAnchors: List<SibionicsCalibrationAnchor> = emptyList(),
        sensorObservation: SibionicsSensorObservation? = null,
    ): Float {
        if (!stockMmol.isFinite() || stockMmol <= 0f) return Float.NaN
        val measurement = measurementMmol.takeIf { it.isFinite() && it > 0f } ?: stockMmol
        if (selection.model != SibionicsCustomAlgorithmModel.ADAPTIVE_V2) latestV2Estimate = null
        return when (selection.model) {
            SibionicsCustomAlgorithmModel.STOCK -> nativeRound(measurement)
            SibionicsCustomAlgorithmModel.STATE_MODEL -> adaptiveCore.process(
                stockMmol = measurement,
                vendorStockMmol = stockMmol,
                rawMmol = rawMmol,
                chemicalMmol = chemicalSignal?.mmol ?: rawMmol,
                chemicalQualityFlags = chemicalSignal?.qualityFlags ?: 0,
                temperatureC = temperatureC,
                impedance = impedance,
                index = index,
                eventTimeMs = eventTimeMs,
                anchors = emptyList(),
            )
            SibionicsCustomAlgorithmModel.BALANCED_TRACKER -> balancedCore.process(
                stockMmol = measurement,
                rawMmol = rawMmol,
                temperatureC = temperatureC,
                impedance = impedance,
                index = index,
                eventTimeMs = eventTimeMs,
                anchors = emptyList(),
            )
            SibionicsCustomAlgorithmModel.RESPONSIVE_ESTIMATOR -> responsiveCore.process(
                stockMmol = measurement,
                rawMmol = rawMmol,
                temperatureC = temperatureC,
                impedance = impedance,
                index = index,
                eventTimeMs = eventTimeMs,
                anchors = emptyList(),
            )
            SibionicsCustomAlgorithmModel.ADAPTIVE_V2 -> processAdaptiveV2(
                measurement = measurement,
                stockMmol = stockMmol,
                observation = sensorObservation ?: latestSensorObservation(),
                temperatureC = temperatureC,
                impedance = impedance,
                index = index,
                eventTimeMs = eventTimeMs,
                calibrationAnchors = calibrationAnchors,
            )
        }
    }

    /**
     * Adaptive V2 path.
     *
     * The observation is synthesized from the raw value and the configured
     * sensitivity. [stockMmol] is forwarded solely as a diagnostics comparison
     * column, and [measurement] is used only as a catastrophic fallback when
     * there is no usable observation at all — a fallback that is emitted to
     * the app and deliberately never fed back into the estimator's state.
     */
    private fun processAdaptiveV2(
        measurement: Float,
        stockMmol: Float,
        observation: SibionicsSensorObservation?,
        temperatureC: Float,
        impedance: Float,
        index: Int,
        eventTimeMs: Long,
        calibrationAnchors: List<SibionicsCalibrationAnchor>,
    ): Float {
        if (observation == null || !observation.isUsable) {
            latestV2Estimate = null
            return nativeRound(measurement)
        }
        val references = if (selection.calibrationEnabled) {
            calibrationAnchors.mapNotNull { anchor ->
                anchor.referenceMmol
                    .takeIf { it.isFinite() && it in 1f..35f }
                    ?.let { AdaptiveV2Reference(it, anchor.timestampMs) }
            }
        } else {
            emptyList()
        }
        val estimate = adaptiveV2Core.process(
            observation = observation,
            temperatureC = temperatureC,
            impedance = impedance,
            eventTimeMs = eventTimeMs,
            references = references,
            stockComparisonMmol = stockMmol,
            adaptiveV1ComparisonMmol = latestShadowV1Mmol,
        )
        latestV2Estimate = estimate
        traceAdaptiveV2(observation, measurement, stockMmol, temperatureC, impedance, index, eventTimeMs)
        if (estimate == null || !estimate.isUsable) return nativeRound(measurement)
        return estimate.glucoseMmol
    }

    /**
     * Emits one diagnostics row, and advances the shadow V1 that supplies its
     * comparison column.
     *
     * Both are gated on the trace flag: the shadow context is not even created
     * until someone is capturing, so normal operation pays nothing.
     */
    private fun traceAdaptiveV2(
        observation: SibionicsSensorObservation,
        measurement: Float,
        stockMmol: Float,
        temperatureC: Float,
        impedance: Float,
        index: Int,
        eventTimeMs: Long,
    ) {
        if (!SibionicsAdaptiveV2Trace.enabled) {
            shadowV1 = null
            latestShadowV1Mmol = Float.NaN
            return
        }
        val shadow = shadowV1 ?: SibionicsAdaptiveAlgorithmContext()
            .also { it.configure(configuredSensitivity); shadowV1 = it }
        latestShadowV1Mmol = shadow.process(
            stockMmol = measurement,
            vendorStockMmol = stockMmol,
            rawMmol = Float.NaN,
            chemicalMmol = Float.NaN,
            chemicalQualityFlags = observation.qualityFlags,
            temperatureC = temperatureC,
            impedance = impedance,
            index = index,
            eventTimeMs = eventTimeMs,
            anchors = emptyList(),
        )
        SibionicsAdaptiveV2Trace.log(
            sensorSerial = sensorId,
            observation = observation,
            diagnostics = adaptiveV2Core.latestDiagnostics(),
            stockMmol = stockMmol,
            adaptiveV1Mmol = latestShadowV1Mmol,
        )
    }

    internal fun latestChemicalSignal(): SibionicsChemicalSignal? = null

    /** Synthesized observation of the last validated raw sample. */
    internal fun latestSensorObservation(): SibionicsSensorObservation? {
        if (!lastRawMmol.isFinite() || lastRawMmol <= 0f || lastIndex < 0) return null
        return SibionicsSensorObservation(
            calibratedMmol = lastRawMmol,
            chemicalMmol = lastRawMmol,
            sensorStateCompensationMmol = 0f,
            qualityFlags = 0,
            factorySensitivity = configuredSensitivity,
            activeSensitivity = configuredSensitivity,
            sensorAgeMinutes = lastIndex,
            family = 0,
        )
    }

    /** Last one-minute input represented by the active custom-model snapshot. */
    internal fun customContinuationIndex(): Int? = when (selection.model) {
        SibionicsCustomAlgorithmModel.STOCK -> null
        SibionicsCustomAlgorithmModel.STATE_MODEL -> adaptiveCore.continuationIndex()
        SibionicsCustomAlgorithmModel.BALANCED_TRACKER -> balancedCore.continuationIndex()
        SibionicsCustomAlgorithmModel.RESPONSIVE_ESTIMATOR -> responsiveCore.continuationIndex()
        SibionicsCustomAlgorithmModel.ADAPTIVE_V2 -> adaptiveV2Core.continuationIndex()
    }

    internal fun hasExactContinuation(nextIndex: Int): Boolean =
        !selection.customModelEnabled || customContinuationIndex() == nextIndex - 1

    fun snapshot(): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { output ->
            output.writeInt(SNAPSHOT_MAGIC)
            output.writeInt(SNAPSHOT_VERSION)
            output.writeInt(selection.model.storageBase)
            val customState = activeCustomSnapshot()
            output.writeInt(customState.size)
            output.write(customState)
        }
        bytes.toByteArray()
    }

    fun restore(snapshot: ByteArray?): Boolean {
        if (snapshot == null || snapshot.isEmpty()) return false

        val restored = runCatching {
            DataInputStream(ByteArrayInputStream(snapshot)).use { input ->
                val magic = input.readInt()
                if (magic != SNAPSHOT_MAGIC) return@use false
                val version = input.readInt()
                if (version != SNAPSHOT_VERSION) return@use false

                val savedModel = SibionicsCustomAlgorithmModel.fromStorage(input.readInt())
                val customSize = input.readInt()
                if (customSize !in 1..MAX_ADAPTIVE_SNAPSHOT_BYTES) return@use false
                val customState = ByteArray(customSize)
                input.readFully(customState)
                if (savedModel == selection.model) {
                    if (!restoreActiveCustomSnapshot(customState)) return@use false
                } else {
                    // Rebuilds intentionally transfer the fully advanced stock
                    // baseline from a temporary stock context, then replay
                    // prepared measurements through the newly selected custom
                    // model. A model mismatch invalidates only custom state.
                    resetCustomModels()
                }
                if (input.available() != 0) return@use false
                true
            }
        }.getOrDefault(false)

        if (!restored) reset()
        return restored
    }

    internal fun resetCustomModels() {
        adaptiveCore.reset()
        balancedCore.reset()
        responsiveCore.reset()
        adaptiveV2Core.reset()
        latestV2Estimate = null
    }

    private fun activeCustomSnapshot(): ByteArray = when (selection.model) {
        SibionicsCustomAlgorithmModel.STOCK -> ByteArray(1)
        SibionicsCustomAlgorithmModel.STATE_MODEL -> adaptiveCore.snapshot()
        SibionicsCustomAlgorithmModel.BALANCED_TRACKER -> balancedCore.snapshot()
        SibionicsCustomAlgorithmModel.RESPONSIVE_ESTIMATOR -> responsiveCore.snapshot()
        SibionicsCustomAlgorithmModel.ADAPTIVE_V2 -> adaptiveV2Core.snapshot()
    }

    private fun restoreActiveCustomSnapshot(snapshot: ByteArray): Boolean = when (selection.model) {
        SibionicsCustomAlgorithmModel.STOCK -> snapshot.size == 1
        SibionicsCustomAlgorithmModel.STATE_MODEL -> adaptiveCore.restore(snapshot)
        SibionicsCustomAlgorithmModel.BALANCED_TRACKER -> balancedCore.restore(snapshot)
        SibionicsCustomAlgorithmModel.RESPONSIVE_ESTIMATOR -> responsiveCore.restore(snapshot)
        SibionicsCustomAlgorithmModel.ADAPTIVE_V2 -> adaptiveV2Core.restore(snapshot)
    }

    private fun nativeRound(value: Float): Float {
        if (!value.isFinite()) return Float.NaN
        val scaled = value * 10f
        val rounded = if (value >= 0f) scaled + 0.5f else scaled
        return rounded.toInt() / 10f
    }

    private companion object {
        private const val SNAPSHOT_MAGIC = 0x5349_4234
        private const val SNAPSHOT_VERSION = 6
        private const val MAX_ADAPTIVE_SNAPSHOT_BYTES = 16 * 1024
        private const val MAX_VALID_MMOL = 35f
    }
}
