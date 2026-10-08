package app.aaps.plugins.smoothing

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Этап 0b evidence harness (dev-only, no shipped code).
 *
 * Consumes an observation CSV exported by JugglucoNG's real Sibionics pipeline
 * (`SibionicsObservationExportTest` -> `SibionicsReplayHarness.toCsv`). Columns used:
 * `index, timestampMs, raw, calibrated, stock, v2Lower90, v2Upper90`.
 *
 * `calibrated` is the real handoff observation (`SibionicsSensorObservation.calibratedMmol`:
 * sensor-state/ESA compensation retained, vendor history filters + deconvolution dropped) in mmol/L.
 * `stock` is the vendor's own display output, used as the temporal-filter reference. The AAPS
 * estimators are fed `calibrated` and compared against both. This is NOT the no-ESA approximation
 * the earlier capture-trace harness used.
 *
 * Skips when the CSV is absent. Override path with SIBIONICS_OBS_CSV.
 */
internal class SibionicsReplayHarnessTest {

    private val aapsLogger = mock<AAPSLogger>()
    private val rh = mock<ResourceHelper>()
    private val preferences = mock<Preferences>()
    private val persistenceLayer = mock<PersistenceLayer>()

    private data class Sample(
        val index: Int,
        val timestampMs: Long,
        val rawMmol: Double,
        val calibratedMmol: Double,
        val stockMmol: Double,
    )

    private val csvPath = File(
        System.getenv("SIBIONICS_OBS_CSV")
            ?: "/var/folders/wh/0bz40mys3llb9f7smhc16xt00000gn/T/opencode/sibionics_obs.csv"
    )
    private val outPath = File(System.getenv("SIBIONICS_OUT") ?: "build/reports/sibionics-ukf-replay.csv").absoluteFile

    /** Sensor family the CSV was captured for, resolved like the sender's source string. */
    private val source = SourceSensor.fromString(System.getenv("SIBIONICS_SOURCE") ?: "GS1Sb")

    /** SIBIONICS_SWEEP=1 also prints a preset table, to pick a family's [UkfProfile]. */
    private val sweep = System.getenv("SIBIONICS_SWEEP") == "1"

    private val mgdlPerMmol = 18.0182

    /** Vendor warm-up + first clip/ESA stages, same cut as JugglucoNG's RealTraceEvaluationTest. */
    private val settle = 2000

    private fun parse(): List<Sample> {
        val lines = csvPath.readLines()
        val header = lines.first().split(',')
        fun col(name: String) = header.indexOf(name).also {
            require(it >= 0) { "missing column '$name' in $csvPath" }
        }
        val cIndex = col("index")
        val cTs = col("timestampMs")
        val cRaw = col("raw")
        val cCal = col("calibrated")
        val cStock = col("stock")
        return lines.drop(1).mapNotNull { l ->
            val f = l.split(',')
            if (f.size <= cStock) return@mapNotNull null
            val idx = f[cIndex].toIntOrNull() ?: return@mapNotNull null
            if (idx <= settle) return@mapNotNull null
            Sample(
                index = idx,
                timestampMs = f[cTs].toLongOrNull() ?: return@mapNotNull null,
                rawMmol = f[cRaw].toDoubleOrNull() ?: return@mapNotNull null,
                calibratedMmol = f[cCal].toDoubleOrNull() ?: return@mapNotNull null,
                stockMmol = f[cStock].toDoubleOrNull() ?: return@mapNotNull null,
            )
        }
    }

    /** Newest-first list the Smoothing contract expects. */
    private fun roundTrip(
        samples: List<Sample>,
        mgdl: List<Double>,
        source: SourceSensor = SourceSensor.UNKNOWN
    ): MutableList<InMemoryGlucoseValue> =
        mgdl.mapIndexed { i, v ->
            InMemoryGlucoseValue(timestamp = samples[i].timestampMs, value = v, sourceSensor = source)
        }.reversed().toMutableList()

    private fun rmse(a: List<Double>, b: List<Double>): Double =
        sqrt(a.indices.sumOf { (a[it] - b[it]) * (a[it] - b[it]) } / a.size)

    private fun mae(a: List<Double>, b: List<Double>): Double =
        a.indices.sumOf { abs(a[it] - b[it]) } / a.size

    /** Effective lag (minutes at 1-min samples) behind [ref], first differences, Pearson over ±25. */
    private fun lagBehind(ref: List<Double>, other: List<Double>): Pair<Int, Double> {
        val da = (1 until ref.size).map { ref[it] - ref[it - 1] }
        val db = (1 until other.size).map { other[it] - other[it - 1] }
        var bestShift = 0
        var best = -2.0
        for (s in -25..25) {
            var num = 0.0
            var na = 0.0
            var nb = 0.0
            for (i in 25 until da.size - 25) {
                val j = i + s
                if (j !in db.indices) continue
                val x = da[i]
                val y = db[j]
                if (!x.isFinite() || !y.isFinite()) continue
                num += x * y; na += x * x; nb += y * y
            }
            if (na > 0 && nb > 0) {
                val c = num / sqrt(na * nb)
                if (c > best) {
                    best = c
                    bestShift = s
                }
            }
        }
        return bestShift to best
    }

    @Test
    fun replaySibionicsObservationIntoCandidates() {
        assumeTrue(csvPath.isFile, "Sibionics observation CSV not present: $csvPath")

        val samples = parse()
        assumeTrue(samples.size >= 100, "not enough settled samples: ${samples.size}")

        val calibratedMgdl = samples.map { it.calibratedMmol * mgdlPerMmol }
        val stockMgdl = samples.map { it.stockMmol * mgdlPerMmol }

        val ukf = roundTrip(samples, calibratedMgdl)
        val ukfSib = roundTrip(samples, calibratedMgdl, source)
        val exp = roundTrip(samples, calibratedMgdl)
        val avg = roundTrip(samples, calibratedMgdl)

        UnscentedKalmanFilterPlugin(aapsLogger, rh, preferences, persistenceLayer, mock()).smooth(ukf)
        UnscentedKalmanFilterPlugin(aapsLogger, rh, preferences, persistenceLayer, mock()).smooth(ukfSib)
        ExponentialSmoothingPlugin(aapsLogger, rh, mock()).smooth(exp)
        AvgSmoothingPlugin(aapsLogger, rh, mock()).smooth(avg)

        val n = samples.size
        fun pick(list: MutableList<InMemoryGlucoseValue>, i: Int): Double =
            list[n - 1 - i].smoothed ?: list[n - 1 - i].value

        val ukfMgdl = samples.indices.map { pick(ukf, it) }
        val ukfSibMgdl = samples.indices.map { pick(ukfSib, it) }
        val expMgdl = samples.indices.map { pick(exp, it) }
        val avgMgdl = samples.indices.map { pick(avg, it) }

        outPath.parentFile?.mkdirs()
        fun f(fmt: String, vararg a: Any) = String.format(Locale.US, fmt, *a)
        outPath.bufferedWriter().use { w ->
            w.appendLine("idx,rawMmol,calibratedMmol,stockMmol,ukfMmol,ukfSibMmol,expMmol,avgMmol")
            samples.indices.forEach { i ->
                val s = samples[i]
                fun mmol(v: Double) = f("%.4f", v / mgdlPerMmol)
                w.appendLine(
                    listOf(
                        s.index, f("%.3f", s.rawMmol), f("%.3f", s.calibratedMmol), f("%.3f", s.stockMmol),
                        mmol(ukfMgdl[i]), mmol(ukfSibMgdl[i]), mmol(expMgdl[i]), mmol(avgMgdl[i])
                    ).joinToString(",")
                )
            }
        }

        val (lagUkf, cUkf) = lagBehind(calibratedMgdl, ukfMgdl)
        val (lagUkfSib, cUkfSib) = lagBehind(calibratedMgdl, ukfSibMgdl)
        val (lagExp, cExp) = lagBehind(calibratedMgdl, expMgdl)
        val (lagAvg, cAvg) = lagBehind(calibratedMgdl, avgMgdl)
        val (lagStock, cStock) = lagBehind(calibratedMgdl, stockMgdl)

        val report = """
            |=== Sibionics observation replay into AAPS estimators (Этап 0b) ===
            |csv=$csvPath
            |samples=${samples.size} (index > $settle)  cadence=1 min
            |RMSE vs calibrated obs (mg/dL):  ukf=%.2f  ukfSib=%.2f  exp=%.2f  avg=%.2f
            |MAE  vs calibrated obs (mg/dL):  ukf=%.2f  ukfSib=%.2f  exp=%.2f  avg=%.2f
            |RMSE vs vendor stock   (mg/dL):  calib=%.2f  ukf=%.2f  ukfSib=%.2f  exp=%.2f  avg=%.2f
            |lag vs calibrated (first differences, min; + leads):  stock=%d/%.2f  ukf=%d/%.2f  ukfSib=%d/%.2f  exp=%d/%.2f  avg=%d/%.2f
            |CSV: $outPath
        """.trimMargin()
        println(
            String.format(
                Locale.US, report,
                rmse(ukfMgdl, calibratedMgdl), rmse(ukfSibMgdl, calibratedMgdl), rmse(expMgdl, calibratedMgdl), rmse(avgMgdl, calibratedMgdl),
                mae(ukfMgdl, calibratedMgdl), mae(ukfSibMgdl, calibratedMgdl), mae(expMgdl, calibratedMgdl), mae(avgMgdl, calibratedMgdl),
                rmse(calibratedMgdl, stockMgdl), rmse(ukfMgdl, stockMgdl), rmse(ukfSibMgdl, stockMgdl), rmse(expMgdl, stockMgdl), rmse(avgMgdl, stockMgdl),
                lagStock, cStock, lagUkf, cUkf, lagUkfSib, cUkfSib, lagExp, cExp, lagAvg, cAvg,
            )
        )

        if (sweep) {
            // Tuning table: each candidate runs the same observation stream through a fresh plugin with
            // profileOverride set. Pick by lag (must stay 0) and the smoothing you want, then paste the
            // printed UkfProfile into UKF_PROFILES_BY_SOURCE.
            val candidates = listOf(
                "DEFAULT" to UkfProfile.DEFAULT,
                "freq-only" to UkfProfile(minSpacingMinutes = 0.5, rateInitMinDt = 0.5),
                "freq+Rwide" to UkfProfile(minSpacingMinutes = 0.5, rateInitMinDt = 0.5, rInit = 64.0, rMin = 36.0, rMax = 625.0, rEffMax = 900.0),
                "freq+Rwide+qRate" to UkfProfile(minSpacingMinutes = 0.5, rateInitMinDt = 0.5, qRate = 1.0, rInit = 64.0, rMin = 36.0, rMax = 625.0, rEffMax = 900.0),
            )
            println("=== UKF preset sweep (source=$source) ===")
            candidates.forEach { (label, cand) ->
                val list = roundTrip(samples, calibratedMgdl, source)
                UnscentedKalmanFilterPlugin(aapsLogger, rh, preferences, persistenceLayer, mock())
                    .apply { profileOverride = cand }.smooth(list)
                val out = samples.indices.map { pick(list, it) }
                val (lag, _) = lagBehind(calibratedMgdl, out)
                println(
                    String.format(
                        Locale.US, "%-18s rmseObs=%.2f maeObs=%.2f rmseStock=%.2f lag=%+d  |  %s",
                        label, rmse(out, calibratedMgdl), mae(out, calibratedMgdl), rmse(out, stockMgdl), lag, cand.asCode()
                    )
                )
            }
        }
    }
}

/**
 * Paste-ready constructor for a tuned preset. Fields left at [UkfProfile.DEFAULT] are omitted, so the
 * line can go straight into a family entry in the plugin's `UKF_PROFILES_BY_SOURCE`.
 */
private fun UkfProfile.asCode(): String {
    val d = UkfProfile.DEFAULT
    val parts = buildList {
        if (qGlucose != d.qGlucose) add("qGlucose = $qGlucose")
        if (qRate != d.qRate) add("qRate = $qRate")
        if (rInit != d.rInit) add("rInit = $rInit")
        if (rMin != d.rMin) add("rMin = $rMin")
        if (rMax != d.rMax) add("rMax = $rMax")
        if (rEffMax != d.rEffMax) add("rEffMax = $rEffMax")
        if (minSpacingMinutes != d.minSpacingMinutes) add("minSpacingMinutes = $minSpacingMinutes")
        if (rateInitMinDt != d.rateInitMinDt) add("rateInitMinDt = $rateInitMinDt")
        if (rateInitMaxDt != d.rateInitMaxDt) add("rateInitMaxDt = $rateInitMaxDt")
    }
    return "UkfProfile(" + parts.joinToString(", ") + ")"
}
