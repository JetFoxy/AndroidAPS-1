package app.aaps.plugins.source.sibionics

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Measures Adaptive V2 on the recorded raw trace through the production path.
 *
 * Every row is fed to [SibionicsAlgorithmContext.process] with the Adaptive V2
 * selection, exactly as the driver calls it in live mode. The estimator is not
 * driven directly, so this measures the path that actually ships after the
 * rework.
 *
 * The reference is the vendor app's recorded `exact_mmol` column from the same
 * trace. That is recorded data from the vendor app, not the vendor's code, and
 * it is not fingerstick truth. It is good enough to compare V2 against its own
 * raw input, but live fingerstick checks are the real arbiter of accuracy.
 */
class SibionicsRawV2EvaluationTest {

    private data class TraceRow(
        val index: Int,
        val rawMmol: Float,
        val temperatureC: Float,
        val referenceMmol: Float,
    )

    private data class Sample(
        val index: Int,
        val rawMmol: Float,
        val referenceMmol: Float,
        val v2Mmol: Float,
        val lower90Mmol: Float,
        val upper90Mmol: Float,
        val usableInterval: Boolean,
    )

    private data class Accuracy(
        val n: Int,
        val mae: Double,
        val rmse: Double,
        val mardPercent: Double,
        val mardN: Int,
        val excludedBelowFloor: Int,
    )

    private fun trace(): List<TraceRow> =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(TRACE_RESOURCE)) {
            "missing replay fixture $TRACE_RESOURCE"
        }.bufferedReader().readLines()
            .drop(1)
            .mapNotNull { line ->
                val fields = line.split(',')
                if (fields.size < REFERENCE_COLUMN + 1) return@mapNotNull null
                val index = fields[0].toIntOrNull() ?: return@mapNotNull null
                val raw = fields[1].toFloatOrNull() ?: return@mapNotNull null
                val temperature = fields[2].toFloatOrNull() ?: return@mapNotNull null
                val reference = fields[REFERENCE_COLUMN].toFloatOrNull() ?: Float.NaN
                TraceRow(index, raw, temperature, reference)
            }

    private fun replay(rows: List<TraceRow>): List<Sample> {
        val context = SibionicsAlgorithmContext("raw-v2-evaluation").apply {
            configure(
                "code", SENSITIVITY, SibionicsConstants.Variant.CHINESE,
                SibionicsAlgorithmSelection.ADAPTIVE_V2,
            )
        }
        return rows.map { row ->
            val v2 = context.process(
                rawMmol = row.rawMmol,
                temperatureC = row.temperatureC,
                index = row.index,
                mode = SibionicsAlgorithmMode.LIVE,
            )
            val estimate = context.latestProbabilisticEstimate()?.takeIf { it.isUsable }
            Sample(
                index = row.index,
                rawMmol = row.rawMmol,
                referenceMmol = row.referenceMmol,
                v2Mmol = v2,
                lower90Mmol = estimate?.lower90Mmol ?: Float.NaN,
                upper90Mmol = estimate?.upper90Mmol ?: Float.NaN,
                usableInterval = estimate != null,
            )
        }
    }

    private fun accuracy(values: List<Float>, references: List<Float>): Accuracy {
        val paired = values.zip(references).filter { (value, reference) ->
            value.isFinite() && reference.isFinite() && reference > 0f
        }
        val errors = paired.map { (value, reference) -> abs((value - reference).toDouble()) }
        val mardRows = paired.filter { (_, reference) -> reference >= MARD_FLOOR_MMOL }
        val mardErrors = mardRows.map { (value, reference) ->
            abs((value - reference).toDouble()) / reference
        }
        return Accuracy(
            n = paired.size,
            mae = errors.average(),
            rmse = sqrt(paired.sumOf { (value, reference) ->
                val error = (value - reference).toDouble()
                error * error
            } / paired.size),
            mardPercent = 100.0 * mardErrors.average(),
            mardN = mardRows.size,
            excludedBelowFloor = paired.size - mardRows.size,
        )
    }

    private fun report(label: String, samples: List<Sample>) {
        var usableIntervals = 0
        var insideIntervals = 0
        var widthSum = 0.0
        var widthCount = 0
        samples.forEach { sample ->
            if (sample.usableInterval) {
                usableIntervals++
                widthSum += (sample.upper90Mmol - sample.lower90Mmol).toDouble()
                widthCount++
                val reference = sample.referenceMmol
                if (reference.isFinite() && reference > 0f &&
                    reference >= sample.lower90Mmol && reference <= sample.upper90Mmol
                ) {
                    insideIntervals++
                }
            }
        }

        val references = samples.map { it.referenceMmol }
        val v2 = accuracy(samples.map { it.v2Mmol }, references)
        val raw = accuracy(samples.map { it.rawMmol }, references)
        val referenceRows = references.count { it.isFinite() && it > 0f }
        val droppedReferenceRows = references.count { it.isFinite() && it <= 0f }
        val usableFraction = usableIntervals.toDouble() / samples.size
        val coverage = if (referenceRows == 0) Double.NaN else insideIntervals.toDouble() / referenceRows
        val meanWidth = if (widthCount == 0) Double.NaN else widthSum / widthCount

        println(
            "$label rows=%d reference=exact_mmol (col %d) referenceRows=%d droppedNonPositive=%d"
                .format(samples.size, REFERENCE_COLUMN, referenceRows, droppedReferenceRows)
        )
        println(
            ("$label V2-on-raw      n=%d MAE=%.3f mmol/L RMSE=%.3f mmol/L " +
                "MARD=%.2f%% (n=%d, excluded below %.1f mmol/L=%d)")
                .format(v2.n, v2.mae, v2.rmse, v2.mardPercent, v2.mardN, MARD_FLOOR_MMOL, v2.excludedBelowFloor)
        )
        println(
            ("$label raw-passthrough n=%d MAE=%.3f mmol/L RMSE=%.3f mmol/L " +
                "MARD=%.2f%% (n=%d, excluded below %.1f mmol/L=%d)")
                .format(raw.n, raw.mae, raw.rmse, raw.mardPercent, raw.mardN, MARD_FLOOR_MMOL, raw.excludedBelowFloor)
        )
        println(
            ("$label interval       coverage=%.1f%% (%d/%d references inside) " +
                "meanWidth=%.3f mmol/L usableRows=%d/%d (%.1f%%)")
                .format(100.0 * coverage, insideIntervals, referenceRows, meanWidth,
                    usableIntervals, samples.size, 100.0 * usableFraction)
        )
    }

    @Test
    fun adaptiveV2OnRawThroughTheProductionPath() {
        val samples = replay(trace())
        assertTrue("empty trace", samples.isNotEmpty())

        report("RAW-V2 all", samples)
        report("RAW-V2 warm-up", samples.filter { it.index <= WARM_UP_INDEX })
        report("RAW-V2 after warm-up", samples.filter { it.index > WARM_UP_INDEX })

        val usableFraction = samples.count { it.usableInterval }.toDouble() / samples.size

        samples.forEach { sample ->
            assertTrue(
                "index ${sample.index}: emitted value is not finite: ${sample.v2Mmol}",
                sample.v2Mmol.isFinite(),
            )
            assertTrue(
                "index ${sample.index}: emitted value out of range: ${sample.v2Mmol}",
                sample.v2Mmol in 0f..SibionicsConstants.MAX_ALGORITHM_GLUCOSE_MMOL,
            )
        }
        assertTrue(
            "only %.1f%% of rows produced a usable interval".format(100.0 * usableFraction),
            usableFraction >= MIN_USABLE_INTERVAL_FRACTION,
        )
        // The MARD guard runs on the after-warm-up rows only. During warm-up the raw
        // signal is known to sit far from glucose while the wound settles, so a
        // comparison there measures the sensor, not the estimator. The warm-up rows
        // are still replayed and printed above.
        val settled = samples.filter { it.index > WARM_UP_INDEX }
        val settledReferences = settled.map { it.referenceMmol }
        val v2 = accuracy(settled.map { it.v2Mmol }, settledReferences)
        val raw = accuracy(settled.map { it.rawMmol }, settledReferences)
        assertTrue(
            ("V2 MARD %.2f%% exceeds raw passthrough MARD %.2f%% by more than %.1f points")
                .format(v2.mardPercent, raw.mardPercent, MAX_MARD_REGRESSION_POINTS),
            v2.mardPercent <= raw.mardPercent + MAX_MARD_REGRESSION_POINTS,
        )
    }

    private companion object {
        const val TRACE_RESOURCE = "sibionics_raw_replay.csv"

        /** `index,raw_mmol,temperature_c,vendor_mmol,exact_mmol` */
        const val REFERENCE_COLUMN = 4
        const val SENSITIVITY = 1.27f
        const val MARD_FLOOR_MMOL = 3.9f
        const val MIN_USABLE_INTERVAL_FRACTION = 0.9
        const val MAX_MARD_REGRESSION_POINTS = 2.0
        const val WARM_UP_INDEX = 2_000
    }
}
