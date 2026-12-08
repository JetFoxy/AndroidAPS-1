# Native-cadence deltas for SMB — analysis handoff

Date: 2026-12-07 (updated 2026-12-08)
Purpose: hand this document to another agent so it can continue the analysis without re-reading the whole conversation. Everything below is either (a) verified in code with `file:line`, (b) measured by a harness, or (c) explicitly marked as an assumption / external claim.

---

## 0. TL;DR

- `DeltaCalculator` is already cadence-independent: its windows are in minutes and every slope is normalised to mg/dL/5 min. The only 5-minute dependency is the **input series** it is given.
- In merge8 the SMB and the loop gate read `statusData`, a 5-minute series anchored at the newest reading. Autosens reads the fixed `bucketedData` grid and must keep doing so.
- Recommended architecture: a **dedicated native series** for the loop (storage/clone like public_4), whose values are **projected from the already UKF-smoothed observation stream** (not smoothed a second time). `statusData`, AutoISF and autosens stay untouched (the grid itself was later moved to the absolute epoch grid on the research branch, 14.12).
- Guard stays `< 2.0 min`. Against the unsmoothed grid, native cadence improves the 15-minute window (`shortAvgDelta`) but not the 5-minute `delta`. Against the smoothed series that production feeds SMB, the slope-MAE harness favours a split series (raw native for `delta`, smoothed native for `short`/`long`) at 1-3 min - but a predictive metric with a fitted gain (14.8-14.9) finds grid and native arms comparable, while persistence still beats all of them at the unscaled gain (g=1). Neither superiority nor equivalence between grid and native is shown at the fitted gain. No tested estimator variant fixes the delta decisively.
- 2- and 3-minute sensors stay on the grid: the predictive metric gives no support for extending, and the 3-minute deltas are pinned by a test.

---

## 1. Repositories and branches

| Path | Branch | Role |
|---|---|---|
| `~/Projects/Dia/AndroidAPS-merge8` | `4.0-apex-integration` | our fork, production branch - the native series is not there |
| `~/Projects/Dia/AndroidAPS` | `research/ukf-5227` | research checkout: UKF/dataset harnesses and the native series |
| `~/Projects/Dia/AndroidAPS-public_4` | `sync/4.0.1` | external snapshot with `bucketedDataNative` |

Upstream reference: fetch `dev41` from nightscout in the dev41 checkout, then `git show FETCH_HEAD:<path>`.

Datasets live in `~/Downloads/ukf_datasets` (CSV: `index,timestampMs,raw,calibrated,stock,...`, values in mmol/L) with a `metabonet/` subdirectory of real Dexcom G4/G5/G6 traces (5-minute).

---

## 2. Verified code facts (merge8)

### 2.1 The delta estimator

`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPS/DeltaCalculator.kt`

- Guards: `size < 2` → `DeltaResult(0,0,0)` (`:34-36`); empty window → `0` via `average()` (`:85-97`, `:102-105`).
- Reads `.recalculated` and skips values `<= 39` (`:47`, `:51`).
- `minutesAgo = (now.timestamp - then.timestamp)` in minutes; `avgDel = change / minutesAgo * 5` (`:50-52`).
- Windows: last `[2.5, 7.5]`, short `[2.5, 17.5]`, long `[17.5, 42.5]`, break after 42.5 (`:62-82`, `:107-113`).
- Result: `delta = average(lastDeltas)` (or short when empty), `shortAvgDelta`, `longAvgDelta` (`:85-97`).
- **No `filledGap` filter anywhere.**

`core/data/src/commonMain/kotlin/app/aaps/core/data/iob/InMemoryGlucoseValue.kt:44`:
`recalculated = smoothed ?: calibrated ?: value` (`calibratedOrValue` at `:51`).

### 2.2 The series in merge8

`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt`

- `bucketedData` (`:75`) is a fixed 5-minute grid, anchored for the process life (`referenceTime`, `:62`).
- `statusData` (`:79`) = 5-minute buckets starting at the newest reading; built only on the recalculated path and only when different from `bucketedData` (`:486-488`).
- `smoothedReadings` (`:80-82`) = UKF output on the native observation stream; documented as not for dosing.
- `clone()` copies `bucketedData`, `statusData`, `smoothedReadings` (`:84-107`, `:100-102`).
- `lastBg()` = `bucketedData[0]` (`:169-175`); `actualBg()` uses it (`:182-185`); `actualStatusBg()` reads `statusData ?: bucketedData` (`:187-190`).
- Accessors: `getBucketedDataTableCopy()` (`:109`), `getStatusDataCopy()` (`:110`), `statusDataHead(count)` (`:111`).
- `createBucketedData()` (`:388-399`) picks the 5-minute path or the recalculated path and nulls `statusData` first (`:397`).
- `createBucketedDataRecalculated()` (`:437-489`) keeps the anchor, keeps the newest grid point within 30 s (`:465-467`), builds `statusData` from `bucketsDownFrom(readings, lastBg.timestamp)` (`:486-488`).
- `bucketsDownFrom()` (`:499-546`) is an O(n) single sweep, 5-minute step (`:543`), gap threshold `typicalIntervalMs(readings) + 30 s` (`:503`), `filledGap` for a bracket beyond it (`:538-541`).
- `createBucketedData5min()` fills missing points with `filledGap = true` (`:566-617`, `:593`).
- `IRREGULAR_DATA_SEC = 30` (`:46`).

Interface: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/AutosensDataStore.kt` (`:12-34`, `:51-68`).

### 2.3 Smoothing pipeline

`workflow/src/commonMain/kotlin/app/aaps/workflow/PrepareGraphDataRunner.kt`

- `loadBgData()` → `smoothData()` in phase 1 (`:118-128`, `:206-228`).
- `smoothData()` (`:230-277`):
  - grid calibrated with `CalibrationContext.NONE` (`:243`), status with `QUIET` (`:247`);
  - if `smoothing.handlesSourceCadence` and the source supports raw observations and readings exist: calibrate raw observations `QUIET`, `smoothing.smooth(observations)`, then `projectSmoothedOntoGrid(grid/status, observations)` (`:253-268`, `:257-260`);
  - otherwise smooth the grid and `smoothWithoutLearning(status)` (`:270-276`).
- `projectSmoothedOntoGrid()` copies each grid point's `smoothed` from the nearest observation within `toleranceMs` (default 5 min) (`:285-300`).
- Publications go back through the clone (`:831-833`).

`CalibrationContext.NONE` allows side effects, `QUIET` disallows (`core/interfaces/.../calibration/CalibrationContext.kt:23`, `:28-29`). `LinearCalibrationPlugin` writes `calibrated = slope * value + offset` (`plugins/calibration/.../LinearCalibrationPlugin.kt:143-147`); the context only controls side effects (`:115`).

UKF (`plugins/smoothing/src/commonMain/kotlin/app/aaps/plugins/smoothing/UnscentedKalmanFilterPlugin.kt`):
- `handlesSourceCadence = true` (`:129`); `smooth` (`:566-567`), `smoothWithoutLearning` (`:580-601`).
- Segments break when spacing is outside `minSpacingMinutes..60` (`:626-652`, `:636`).
- `minSpacingMinutes` default 2.0 (`:1434`), dense sources 0.5 (`:1452-1469`, `:1478-1513`).
- Forward UKF + backward RTS smoother per segment (documented at `:746-750`); measurement uses `calibratedOrValue` (`:807-809`).

Raw-observation source list: `core/data/.../RawObservationSource.kt:15-32` (Sibionics GS1/GS3/UNKNOWN/NATIVE, AiDex/AidexX, Libre 2, Syai/Ottai).

### 2.4 The loop gate

`workflow/src/commonMain/kotlin/app/aaps/workflow/PostCalculationRunner.kt`

- `invokeLoop()` (`:125-138`): BG = `actualStatusBg()` (`:126`); skip unless a new timestamp (`:128-129`).
- `isLoopRunDue()` (`:157-169`): `ApsLoopInterval` (`:158`, key `core/keys/.../IntKey.kt:312-321`, 1–10, default 5), always true at ≥5 min, otherwise SMB-aware with last bolus (`:160-168`); `READING_JITTER = 30 s` (`:249`).

SMB delivery is separately paced by `SmbIntervalGate` (`core/interfaces/.../aps/SmbIntervalGate.kt:17-29`) at determine-basal (`DetermineBasalSMB.kt:1222-1226`, `DetermineBasalAutoISF.kt:1219-1224`), before queuing (`LoopPlugin.kt:949-957`), and in the queue.

### 2.5 oref's use of the deltas

`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/DetermineBasalSMB.kt` (JS reference: `app/src/androidTest/assets/OpenAPSSMB/determine-basal.js`)

- `minDelta = min(delta, short)`, `minAvgDelta = min(short, long)`, `maxDelta = max(delta, short, long)` (`:355-357`; JS `:271-274`).
- `bgi = -activity * sens * 5` (`:375`); `deviation = 30/5 * (minDelta - bgi)` (`:377`), with negative fallbacks to `minAvgDelta` then `longAvgDelta` (`:378-385`).
- `eventualBG = naive_eventualBG + deviation` (`:397`).
- `ci = uci = minDelta - bgi` (`:485-486`).
- `expectedDelta = bgi + (target - eventualBG)/24` (`:79-84`).
- `insulinReq` from `eventualBG`, with a `minDelta/expectedDelta` correction when barely falling (`:1037-1049`), zero-temp logic (`:1012-1088`), falling-faster branch (`:1092-1112`).
- SMB disabled when `maxDelta > 0.20 * bg` (`:962-966`).
- Sensitivity branch uses `|delta| < 3` and `|short| < 3` (`:775`).
- Kotlin port and JS agree in all these places — **no port bug found**.

### 2.6 Autosens and the grid (do not touch)

`PrepareGraphDataRunner.kt:399`, `:636`: autosens consumes `ads.bucketedData`; index arithmetic `delta = bg - bucketedData[i+1]`, `avgDelta = (bg - bucketedData[i+3])/3` at `:461-465`. `#5066` cache-key stability is why `referenceTime` survives `clone()` (`AutosensDataStoreObject.kt:87-92`).

### 2.7 Other consumers of `statusData`

`GlucoseStatusCalculatorSMB.kt:33` (SMB), `GlucoseStatusCalculatorAutoIsf.kt:41`, `:123` (AutoISF deltas), `TrendCalculatorImpl.kt:24` (trend arrow), `LastBgDataImpl.kt:37`, wear/SMS/Tizen/notification paths, and the gate (`PostCalculationRunner.kt:126`).

---

## 3. Upstream context (external claims from GitHub, not local code)

- **#5066** (loop gaps of hours on 1-minute sources): root cause was cancel-and-replace of the calculation chain plus state lost at the publish boundary. Fix `17dd2bb` kept `referenceTime` across `clone()` for autosens cache keys. MilosKozak's closing comment explicitly says the loop now runs about every 5 minutes on a 1-minute source and that this is the intended behaviour. So the 5-minute cap is a consequence of cache stability, not a physiological requirement.
- **#5101** (follow-ups): unpruned `autosensDataTable`, a second calculation trigger per reading (Nightscout id write-back), per-bucket cost. Pruning (`e50cf65`) and `holdsSameData` (`dbd137f`) are in merge8 (`AutosensDataStoreObject.kt:142`, interface `:85`, `:104`). The real per-bucket cost was later found in DB/TDD work, not `detectSensitivity`.
- **#5148**: side effects of the anchor fix (loop locked to the grid, AutoISF `bgAcceleration` starvation). Proposals: `statusData`, `smoothWithoutLearning`, cadence `min(SMBInterval, 5)`. MilosKozak's stated direction (Oct 2026): absolute 5-minute grid (`epoch mod 5 min`), split the grid from the deltas, keep `statusData`-like fresh series; he rejected loosening `filledGap` (“An interpolated midpoint genuinely is not a sample”).
- **#5087**: the PR that produced `17dd2bb`; closed as superseded.

No local code verifies these claims beyond what is cited in section 2.

### How upstream plans to do the split (MilosKozak, #5148)

- Sep 30, 2026: "I intend to move the bucket grid to absolute time - `epoch mod 5 min`, no anchor at all - and split it from the deltas, which come from new BG as loop parameters." His reasons: the whole anchor-phase bug family disappears; and a grid that does not move between restarts is the precondition for ever storing the precalculated past (cold start is 30-60 s). He added that the `statusData` half - a fresh series for the glucose status, separate from the cached grid - "is the same split and is likely to survive it"; the phase-alignment work underneath will not.
- Oct 16, 2026 (with the temporary re-anchor fix `c270489`): "The planned change for the next cycle is an absolute grid for the cached data, plus fresh readings for the glucose status and the loop." `reAnchorWhenTheNewestReadingsLeftTheGrid` and the tests pinning it in `AutosensDataStoreTest` are to be deleted with the rest of the anchor code.
- Not implemented as of dev41 `e696e600e5` (checked FETCH_HEAD): `AutosensDataStoreObject` still has `referenceTime`, `seedReferenceTime`, `reAnchorWhenTheNewestReadingsLeftTheGrid`; the `AutosensDataStore` interface has only `bucketedData`, no fresh/status series; `GlucoseStatusCalculatorSMB` reads `getBucketedDataTableCopy()`; `PostCalculationRunner.invokeLoop()` gates on `actualBg()`.

---

## 4. Architecture decision (Q1)

### Recommended

1. Add a dedicated native series (`nativeData`, or `bucketedDataNative` as in public_4) to `AutosensDataStore` (`AutosensDataStore.kt:17-34`), guarded by `dataLock`, with a copy accessor and `actualNativeBg()` next to `actualStatusBg()`.
2. Build it in `AutosensDataStoreObject.createBucketedData()` right after the existing bucketing (`:388-399`): detect cadence as the median gap (`public_4:399-413`), and only when `cadence < 2.0` build a regular grid at `round(cadence*60s)` anchored at the newest reading. On `>= 2.0` set it to `null` (NOT share `bucketedData`, unlike public_4:433-435, because in our fork SMB reads `statusData`).
3. Clone it in `clone()` (`:84-107`) next to `:101-102`.
4. In `smoothData()` (`PrepareGraphDataRunner.kt:230-277`) calibrate it `QUIET` and project the already-smoothed observations onto it with `tolerance = step/2` (`projectSmoothedOntoGrid`, `:285-300`). Do **not** run a second learning UKF pass on it.
5. `GlucoseStatusCalculatorSMB` reads `nativeData ?: statusData ?: bucketedData` (`:33`).
6. The gate reads `actualNativeBg() ?: actualStatusBg()` (`PostCalculationRunner.kt:126`).

### Why not option (b), repurposing `statusData`

`statusData` is also read by AutoISF deltas (`GlucoseStatusCalculatorAutoIsf.kt:41`, `:123`), the trend arrow (`TrendCalculatorImpl.kt:24`, `:40-55`) and every `statusDataHead` consumer. Changing its cadence silently changes all of them, against the “AutoISF parabola is stage 2” constraint. It can also be `null`, falling back to `bucketedData` (`:486-488`, `:110`).

### Evaluation of (a), public_4-style

Pros: proven ownership/clone pattern (`public_4:92-113`), clean separation, no effect on autosens. Cons: in public_4 the native series is **not smoothed** in the cadence branch (`public_4 PrepareGraphDataRunner.kt:253-264`), and the 5-minute fallback shares `bucketedData`, which in our fork would regress the newest-anchored SMB series. Both are fixed by the recommended variant above.

### Fallback if projection proves lossy

Smooth the native series itself with `smoothWithoutLearning` (dense profile) and calibrate `QUIET`, exactly like `statusData` today. Costs a second UKF pass and risks nearest-neighbour duplication; validate against the projection with the harness.

---

## 5. Gap policy (Q2)

Current behaviour: `filledGap` points **do** participate in the deltas. Evidence: `DeltaCalculator` has no `filledGap` filter (`:46-84`), and filled points exist in `bucketedData` (`AutosensDataStoreObject.kt:593`, `:538-541`). The harness confirms it numerically: on a 1-minute source the current 5-minute series carries hundreds of `filledGap` points per run (CSV column `gridFilled`). AutoISF by contrast skips them (`GlucoseStatusCalculatorAutoIsf.kt:139`, `:200`).

Options:

1. Exclude `filledGap` inside `DeltaCalculator` — **rejected**: it changes existing 5-minute behaviour on any real gap.
2. Do not interpolate holes wider than `typicalInterval + 30 s` in the native series only — **recommended**: the 5-minute path is untouched by construction (guard `< 2.0`), and the smoother handles a hole up to 60 min as one segment (`UnscentedKalmanFilterPlugin.kt:626-652`).
3. Leave as is — the fallback if the smoother ever needs a fully regular grid across holes.

Numeric illustration (exact `DeltaCalculator` formula, synthetic 1-minute data, 8-minute hole, flat chord): `shortAvgDelta` MAE-like dilution 8.63 → 7.49 (~13 % lower) because each synthetic point contributes `(now − chord)/m × 5`, which shrinks with `m`.

---

## 6. Small-data behaviour (Q3)

- `DeltaResult(0,0,0)` for `< 2` points (`DeltaCalculator.kt:34-36`); empty windows → 0 (`:102-105`). `GlucoseStatusSMB` has no validity flag (`core/interfaces/.../aps/GlucoseStatusSMB.kt:6-13`).
- `GlucoseStatusCalculatorSMB` rejects only empty and old data (`:40`, `:44-56`).
- On a fresh 1-minute series the first window is non-empty after ~3 minutes; `longAvgDelta` after 17.5 minutes. Before that oref receives zeros indistinguishable from “flat”.
- oref consumers: `min/max` (`DetermineBasalSMB.kt:355-357`), deviation (`:377-385`), `eventualBG` (`:397`), `ci` (`:485-486`), SMB brake (`:962`), insulinReq (`:1037-1049`), falling branch (`:1092`).
- `longAvg` holds ~25 points at 1-minute spacing (window 25 min) vs ~5 on the grid. No consumer depends on the count or the dispersion; all use only the averaged value (`DetermineBasalSMB.kt:356-357`, `:383`; `DetermineBasalAutoISF.kt:371-372`, `:423`; `DetermineBasalAMA.kt:184-185`).
- Open question: return `null` from `GlucoseStatusCalculatorSMB` when no window has data, instead of feeding zeros. This changes session-start behaviour and needs its own test.

---

## 7. Loop gate (Q5)

- public_4: `LoopCadence.shouldTrigger` blocks for 270 s unless `nativeCadence` (`LoopCadence.kt:4-12`), behind `BooleanKey.ApsLoopAtNativeCadence` (`public_4 BooleanKey.kt:53-57`, `PostCalculationRunner.kt:107-121`).
- merge8: no toggle; `isLoopRunDue` already implements loop interval + SMB heuristic (`PostCalculationRunner.kt:157-169`).
- Recommendation: **do not port `LoopCadence` or the toggle**. One gate only. On the native path use an effective interval of `min(ApsLoopInterval, ApsMaxSmbFrequency, 5)`; the per-bolus `SmbIntervalGate` remains the delivery pacer at all three sites.
- “No double throttling” holds because `LoopCadence` is not ported. If it were ported while `isLoopRunDue` stays, `ApsLoopInterval` and the 270 s rule would both gate.

---

## 8. Harnesses built

### 8.1 merge8 raw-cadence harness

`plugins/main/src/androidHostTest/kotlin/app/aaps/plugins/main/iob/NativeCadenceDeltaHarnessTest.kt`

- Parses `UKF_DATASETS` CSVs, caps to `NATIVE_DELTA_MAX` (default 3000 samples), detects median cadence, decimates to targets `1,2,3,5` for every whole-number ratio and phase.
- Builds the real `statusData` through `AutosensDataStoreObject.createBucketedData()` and a native regular series via `findNewer/findOlder` + `typicalInterval + 30 s` (holes skipped).
- Runs the real `DeltaCalculator` at every 5-minute decision point and compares to an LS slope of the full-resolution trace (5 min for `delta`, 15 min for `shortAvg`).
- Also contains a hard no-op test: on a clean 5-minute feed the native series equals the 5-minute buckets exactly.
- Command: `./gradlew :plugins:main:testAndroidHostTest --tests 'app.aaps.plugins.main.iob.NativeCadenceDeltaHarnessTest' --configure-on-demand`
- Output: `plugins/main/build/reports/native-delta/native-delta-summary.csv`, `native-delta-estimators.csv`

Datasets included by default: `aidex.csv`, `libre2.csv`, `sibionics2.csv`, `syai_a.csv`, `libre3_a.csv`, `cgm2min_a.csv`, `ican.csv`, `cgm3min_a.csv`, plus 3 per Dexcom family from `metabonet/` (`NATIVE_DELTA_METABONET_PER_FAMILY`).

Note: real 2- and 3-minute traces **do exist** locally: `cgm2min_a.csv`, `cgm3min_a.csv` and `ican.csv` (3 min). Dexcom G4/G5/G6 traces are all 5-minute.

### 8.2 research UKF-smoothed harness

`~/Projects/Dia/AndroidAPS/plugins/smoothing/src/androidHostTest/kotlin/app/aaps/plugins/smoothing/NativeCadenceDeltaSmoothingHarnessTest.kt`

- Same data/decimation, but compares three inputs: smoothed 5-minute grid, raw native, and native after one fresh UKF pass.
- Command: `./gradlew :plugins:smoothing:testAndroidHostTest --tests 'app.aaps.plugins.smoothing.NativeCadenceDeltaSmoothingHarnessTest' --configure-on-demand`
- Output: `plugins/smoothing/build/reports/native-delta-smoothing/native-delta-smoothing-summary.csv`

---

## 9. Measured results

### 9.1 Raw cadence, no smoothing (MAE vs LS reference, mg/dL/5min)

| Target cadence | delta grid | delta native | shortAvg grid | shortAvg native |
|---|---|---|---|---|
| 1 min | 1.111 | 1.345 | 1.932 | **1.902** |
| 2 min | 1.312 | 1.709 | 1.862 | **1.625** |
| 3 min | 1.634 | 2.286 | 1.585 | **1.510** |
| 5 min (incl. Dexcom) | 1.782 | 1.917 | 1.419 | 1.449 |

Interpretation: native cadence helps the 15-minute window (more points) and hurts the 5-minute window (short, noisy chords). On real 5-minute Dexcom traces the native series equals the grid to three decimals (`shortAvg` 1.355/1.352, 1.122/1.122, 0.787/0.783, 0.630/0.630, 0.862/0.858, 1.071/1.071, 2.218/2.203, 0.591/0.585, 1.631/1.631), i.e. the guard is a genuine no-op there. On the real 2-minute trace native wins both (`delta` 0.576 vs 0.788, `shortAvg` 1.173 vs 1.364); on the real 3-minute trace `shortAvg` wins (0.921 vs 1.031) and `delta` is not measurable (reference window has fewer than 3 points).

### 9.2 UKF-smoothed (research harness) — **superseded, do not use**

> These numbers came from a non-causal replay: the whole series was smoothed and then sliced at the decision time, so the RTS estimate of past points saw hours of future. The causal replay in 14.1-14.2 replaces them. The leak has no known sign, so the direction of the change (short improved, delta did not) is not a contradiction by itself, but it is not attributed either; only the causal numbers are valid.

| Target | delta grid | delta raw | delta UKF | short grid | short raw | short UKF |
|---|---|---|---|---|---|---|
| 1 min | 3.401 | 1.345 | 2.394 | 1.649 | 1.902 | **1.514** |
| 2 min | 3.405 | 1.722 | 2.803 | 1.645 | 1.625 | **1.315** |
| 3 min | 3.450 | 2.326 | 3.081 | 1.480 | 1.510 | **1.227** |
| 5 min | 3.495 | 2.050 | 3.556 | 1.290 | 1.449 | 1.324 |

Caveat: this harness runs a fresh UKF per pass, not the production `smoothData()` cadence branch, and the UKF is an RTS smoother, so slicing a full pass at a decision time is not exactly what production saw. The absolute grid numbers are not comparable with table 9.1; only the relative pattern is meaningful. Pattern: UKF consistently improves `shortAvg` and consistently worsens the short-window `delta`.

### 9.3 Estimator variants on the native series (MAE vs LS reference)

Same sample for every variant, points only in `[2.5, 7.5]` min.

| Variant | 1 min | 2 min | 3 min | 5 min |
|---|---|---|---|---|
| LEGACY_CHORDS | 1.339 | 1.673 | 2.286 | 1.917 |
| MEDIAN_CHORDS | **1.273** | 1.673 | 2.286 | 1.917 |
| SPAN_WEIGHTED | 1.431 | 1.772 | 2.401 | 1.917 |
| EXP_WEIGHTED_LS | 1.584 | 1.858 | 2.549 | 1.917 |
| LS_WITH_NOW | 2.265 | 2.089 | 2.842 | 1.917 |
| LS_WITHOUT_NOW | 4.738 | 5.841 | 4.941 | NaN |
| ENDPOINT_CHORD | 2.376 | 2.298 | 2.842 | 1.917 |
| QUADRATIC_AT_NOW | 4.057 | 3.906 | 2.286 | 1.917 |

Interpretation:

- Least squares is **worse** than the legacy chord average against this reference. The estimator window is shifted (2.5–7.5) relative to the 5-minute reference (0–5), and LS at the edge of a short noisy window has high variance.
- `MEDIAN_CHORDS` is the only non-hurting variant: at 1 min 1.339 → 1.273 (~5 %), and at 2/3/5 min it is **mathematically identical** to legacy because the window holds at most two points (median of two = mean). Per dataset at 1 min it improves 4 of 5 (Libre 3 slightly worse: 1.260 vs 1.238).
- So the estimator is not the lever for 2/3-minute sources; the window content is.

---

## 10. Test plan (Q4)

Existing harnesses:

| Harness | Pin | Acceptance |
|---|---|---|
| `plugins/main/.../AutosensDataStoreTest.kt:1498-1517` | 3-minute no-op: `delta=2.0`, `short=1.72`, `long=1.67` | exact values unchanged; native inactive at 3 and 5 min |
| `AutosensDataStoreTest` (port public_4 `:2134-2250`) | regular native spacing despite backfill; native keeps every minute; cadence median ignores long gaps/dupes; clone independent; 2.0 guard | spacing == cadence ±0.01; 2.0 → grid |
| `AutosensDataStoreStatusDataTest.kt:93-119`, `:215-307` | `statusData`/`bucketedData` unchanged by the native series | all existing tests green unmodified |
| `DeltaCalculatorTest.kt` | estimator maths | ramp/turn/gap cases ≥0.01 |
| `PrepareGraphDataRunnerTest.kt:330-360` | projection onto grid/status | nearest observation wins; tolerance respected |
| `PostCalculationRunnerTest.kt:280-384` | cadence matrix (already covers 1-minute source, interval 1, SMB intervals) | runs per reading at interval 1; SMB delivery still limited |
| `UnscentedKalmanFilterPluginTest.kt` | 1-minute spacing filtered; dense profile | no lag increase |
| `SibionicsReplayHarnessTest.kt:32-51`, `:135-231` | real 1-minute replay | currently prints only; needs an asserting case |
| `implementation/.../GlucoseStatusTestSMB.kt` | SMB calculator | native preferred, status fallback |
| `AutoIsfPipelineSimulationTest` / `FilterComparisonHarnessTest` | full pipeline / filter comparison | **not in merge8**; only in the research checkout |

New cases needed: native hole policy, native clone, native inactive at 2/3/5 min, 5-minute delta regression test, per-dataset estimator check.

---

## 11. Risks and open questions (Q6)

- **Do not touch:** autosens (`PrepareGraphDataRunner.kt:399`, `:461-465`, `:636`), the autosens grid semantics (now on the absolute grid, 14.12), AutoISF parabola (`GlucoseStatusCalculatorAutoIsf.kt:53-59`, `:95-99`, `:139`, `:200`), `#5066` cache keys.
- **Cadence detection by median** can misclassify mixed streams (alternating 1 and 5 min). The `< 2.0` guard does not catch that. Consider requiring a fraction of intervals below 2.5 min as well.
- **Projection duplicates** the nearest smoothed value on sparse stretches; mitigated by hole skipping and `tolerance = step/2`. Re-evaluate with the harness.
- **Second UKF pass** (fallback) risks state/learning contamination; `smoothWithoutLearning` is the only safe method (`UnscentedKalmanFilterPlugin.kt:580-601`).
- **`statusData` fallback:** when the native series is `null`, SMB must fall back to `statusData`, never directly to `bucketedData`.
- **Sibionics timestamps:** V120 entries use `baseEventMs + i*60s` (`SibionicsProtocol.kt:275-281`); Chinese entries are reconstructed from the receipt clock (`:81-88`); only live records may anchor the session start (`SibionicsBleManager.kt:857-870`, commit `266c6f6510`). Clock drift does not accumulate in the row step (each timestamp is re-derived), but it shifts absolute time; `actualStatusBg` has no upper bound (`AutosensDataStoreObject.kt:189`) and the gate skips on `sinceLastRun <= 0` (`PostCalculationRunner.kt:128-129`), so a future-shifted reading can freeze runs. Drift magnitude is unmeasured.
- **Phone measurement:** done later for the production builder - section 15 (Cost): 0.45-0.72 ms p50 for the full 34 h 1-minute pass, so the native row costs a fraction of a millisecond per cycle.
- Harness reference is an LS slope, which somewhat favours LS-like estimators; results should be read as relative.
- Decimation of 1-minute traces does not reproduce a real sensor's noise at 2/3 min; prefer the real `cgm2min`/`cgm3min`/`ican` traces where possible.

---

## 12. Verified in code vs assumption

**Verified in code (merge8 unless stated):**
- Delta windows/normalisation/`.recalculated`/no `filledGap` filter (`DeltaCalculator.kt:33-113`, `InMemoryGlucoseValue.kt:44`).
- `statusData`, `smoothedReadings`, clone, accessors, gate, bucketing and gap rule (`AutosensDataStoreObject.kt:79-111`, `:169-190`, `:388-546`).
- Smoothing cadence branch, calibration contexts, projection (`PrepareGraphDataRunner.kt:230-300`).
- Gate cadence and SMB-aware interval (`PostCalculationRunner.kt:125-169`).
- SMB delivery gates (`SmbIntervalGate.kt:17-29`, `DetermineBasalSMB.kt:1222-1226`, `DetermineBasalAutoISF.kt:1219-1224`, `LoopPlugin.kt:949-957`).
- oref delta consumers and JS/Kotlin parity (`DetermineBasalSMB.kt:79-84`, `:355-397`, `:485-486`, `:962-966`, `:1037-1112`).
- Autosens uses the fixed grid with `i+1`/`i+3` (`PrepareGraphDataRunner.kt:399`, `:461-465`).
- UKF segment/gap/profile behaviour (`UnscentedKalmanFilterPlugin.kt:626-652`, `:1434`, `:1505-1513`).
- public_4 native implementation and its tests (`public_4 AutosensDataStoreObject.kt:76-113`, `:380-484`; `PrepareGraphDataRunner.kt:227-271`; `GlucoseStatusCalculatorSMB.kt:33-36`; `AutosensDataStoreTest.kt:2134-2250`).
- upstream dev41 has no native/status series and gates on `actualBg` only (`dev41 PostCalculationRunner.kt:106-115`, `AutosensDataStoreObject.kt:167`, `Smoothing.kt:5-14`).
- Real dataset cadences: 2 min (`cgm2min_a`), 3 min (`cgm3min_a`, `ican`), 5 min (metabonet Dexcom), 1 min (the rest).

**Assumption / not verified:**
- The Trio 2026-07-17 story and the “2.0 → 1.67” numbers in public_4 comments are author claims; the current test pins 2.0/1.72/1.67.
- UKF-smoothed native numbers come from a harness, not the production `smoothData()` path.
- Projection quality, cadence-misclassification frequency, clock-drift magnitude, and on-device cost of the future builder.
- That changing AutoISF deltas is unacceptable follows from the brief's “AutoISF parabola is stage 2”, not from code.

---

## 13. Suggested next steps

Updated after round 2 (see 14.6); current status in section 19.

1. Delta attenuation on the smoothed series (14.7): the attenuation question is done in section 16. For `delta` the raw series wins; the RTS series stays the input for the 15- and 30-minute averages. The split series itself stays parked on the predictive metric (14.9, reconfirmed in 17).
2. Production-like re-validation of the smoothed-grid baseline: done in section 16 (persistent learner, field R, full store). The 14.1 numbers reproduce, so that comparison does not depend on the fresh-filter setup.
3. 2/3-minute policy: the predictive metric (14.8) gives no support for extending; keep the guard. If the metric is ever revisited, extend deliberately and update the pinned 3-minute test.
4. Estimator: no further work. `MEDIAN_CHORDS` is the only non-hurting variant, and its 5 % gain is not significant at the current dataset count (14.5).
5. Production plan (native field + projection + SMB/gate wiring): done in section 15; the implementation lives on this research branch, not in production.

---

## 14. Review round 2 (2026-12-08)

Five review points were checked. The harnesses changed accordingly; the production code did not.

### 14.1 Point 3: where 3.4 for the smoothed grid comes from

First fix: the smoothing harness originally smoothed the whole series and then sliced it at a decision time, which leaks hours of future into the RTS estimate of past points. It now replays causally: at every decision it takes the series as it existed then (nothing newer, 2 h of history) and smooths it in a fresh pass, like one production cycle. The numbers below are from that causal replay.

| Target | grid raw | grid UKF | native raw | native UKF |
|---|---|---|---|---|
| 1 min | 1.111 | 3.546 | 1.345 | 2.451 |
| 2 min | 1.316 | 3.578 | 1.722 | 3.103 |
| 3 min | 1.648 | 3.644 | 2.326 | 3.431 |
| 5 min | 1.840 | 3.688 | 2.050 | 3.750 |

- The 3.4 is not a slicing artefact: `gridRaw` reproduces section 9.1 at 1 min exactly (1.111) and within ~2% at 2-5 min (the two runs are not the same sample set), and the whole difference is the UKF pass over the 5-minute series.
- It is only partly an R-tuning effect: with `NATIVE_DELTA_UKF_R=4` (light smoothing) the smoothed-grid delta is 2.733 instead of 3.546, still far above 1.111.
- Mechanism, proven by a unit test (`smoothingAttenuatesAStepInTheFiveMinuteDelta`): a 40 mg/dL step on a 5-minute series gives a raw `delta` of 40.00 and a smoothed one of 6.97 (the unit test runs its own filter setup, so it is not directly comparable to the R=25 column of 14.7). The RTS estimate at the older endpoint absorbs the step that happened after it, while the newest endpoint has no future and stays at the forward estimate. The smoothed 5-minute delta is therefore structurally attenuated at real changes.
- Consequence: the statement "native does not help delta" is true only against the unsmoothed grid. Against what production feeds SMB (smoothed `statusData`), raw native is better at 1-3 min. Whether the app-scoped filter's learned R reduces the attenuation in the field is still open; R=4 did not remove it.

### 14.2 Point 2: different series for different windows

These numbers supersede 9.2. The replay is now causal (each decision smooths only the series that existed then, with a 2 h warm-up), so the 9.2 values are invalid rather than a baseline. Why `shortAvg` improved while `delta` barely moved is not attributed; the most likely reason is that the leaked future distorted the many points of the 15-minute window more than the single point of the 5-minute window, but that is a hypothesis, not a measurement.

Combining the best column per window (delta from raw native, short/long from smoothed native):

| Target | delta raw native | shortAvg UKF native | delta smoothed grid | shortAvg smoothed grid |
|---|---|---|---|---|
| 1 min | 1.345 | 1.205 | 3.546 | 1.283 |
| 2 min | 1.722 | 0.938 | 3.578 | 1.288 |
| 3 min | 2.326 | 0.850 | 3.644 | 1.151 |
| 5 min | 2.050 | 0.996 | 3.688 | 0.955 |

The split wins on both windows at 1-3 min against the production-smoothed grid, and is neutral for short at 5 min. Implementation note: `DeltaCalculator` computes all three windows from one list (`DeltaCalculator.kt:46-84`), so this needs either two input lists merged into one `DeltaResult`, or an overload taking a separate short/long series.

### 14.3 Point 1: adaptive window with a minimum point count

Variants `ADAPTIVE_MIN3_CAP12_5` and `ADAPTIVE_MIN3_CAP20` keep the `[2.5, 7.5]` window when it already holds 3 points, otherwise extend it until 3 points or the cap.

| Target | legacy | adaptive cap 12.5 | adaptive cap 20 |
|---|---|---|---|
| 1 min | 1.339 | 1.349 | 1.357 |
| 2 min | 1.673 | 2.524 | 3.064 |
| 3 min | 2.286 | 2.787 | 3.132 |
| 5 min | 1.917 | 2.524 | 3.184 |

Rejected. It is worse at every cadence, and it is **not** a no-op at 5 min: a minimum of 3 points widens the 5-minute window to 10-15 min. Making it a no-op needs the dense gate, which would then exclude the 3-minute source as well. Widening the window adds lag against a recent-trend reference.

### 14.4 Point 4: robust anchor

`ROBUST_ANCHOR_CHORDS` replaces `now` by the median of the readings within 90 s before computing the chords.

| Target | legacy | robust anchor |
|---|---|---|
| 1 min | 1.339 | 1.345 |
| 2 min | 1.673 | 1.673 |
| 3 min | 2.286 | 2.286 |
| 5 min | 1.917 | 1.917 |

No gain at 1 min and mathematically a no-op at 2/3/5 min (only one point within 90 s). Rejected for now.

### 14.5 Point 5: metrics

- The reference does not use future points: `referenceSlope` filters samples to `[decisionTime - window, decisionTime]`, and the series itself is sliced at the decision time.
- Paired per-dataset difference of `MEDIAN_CHORDS - LEGACY_CHORDS` at 1 min: aidex -0.144, libre2 -0.091, libre3 +0.022, sibionics -0.109, syai -0.033. Mean -0.071, 4 of 5 negative. A two-sided sign test with n=5 gives p ~ 0.375: the 5 % win is indistinguishable from noise at this dataset count.
- Proposed next metric (not implemented): predictive error of the estimator, i.e. `|now + delta * (h/5) - actual BG at +h|` for h = 15 and 30 min, compared against the persistence baseline (`delta = 0`), with a paired bootstrap over datasets. That is closer to what oref does with the value than an LS-slope MAE.

### 14.6 Net position after round 2

- Estimator variants are a dead end: median-of-chords is the only non-hurting candidate and it is not significant.
- The split series wins on slope MAE (raw native delta + smoothed native short/long), but the predictive metric (14.8) and its fitted-gain check (14.9) show neither superiority nor equivalence between grid and native; persistence beats every delta arm at the unscaled gain. The split is therefore not a basis for changing the guard.
- The smoothed-grid delta attenuation is a production property worth its own investigation, independent of native cadence.
- 2/3-minute sources: no support for extending the guard from either metric.

### 14.7 Delta attenuation on the smoothed grid (deep dive)

The RTS smoother is asymmetric at the series ends: the newest point gets the forward estimate (no future), the point 5 minutes back is smoothed with the following 5 minutes included. `delta = S(now) - S(5 min ago)` therefore mixes a causal and an acausal estimate. Measured on known shapes, 5-minute series, 40 points, fresh filter, `delta` in mg/dL/5 min:

| Shape | raw | R=1 RTS | R=4 RTS | R=16 RTS | R=25 RTS | R=64 RTS | R=25 causal |
|---|---|---|---|---|---|---|---|
| step +40 at now | 40.00 | 20.66 | 11.91 | 7.24 | 6.34 | 5.04 | 12.77 |
| ramp +1/min | 5.00 | 4.89 | 4.72 | 4.43 | 4.30 | 4.00 | 4.94 |
| V-turn, trough 5 min ago | 5.00 | 4.89 | 4.72 | 4.42 | 4.30 | 4.01 | 4.97 |

- On a step the RTS delta keeps 52 % at R=1, 30 % at R=4, 16 % at R=25 and 13 % at R=64. On a steady ramp it keeps 80-98 %. So the attenuation is severe exactly at abrupt changes and mild on steady trends, and it grows with R.
- "Causal" here means `S_now(series ≤ now) - S_at_t-5(series ≤ t-5)`, i.e. two forward-only passes. It is better than RTS on the step (12.77 vs 6.34 at R=25) but overshoots on a ramp (4.94 vs 4.30, truth 5.00), so it is not a drop-in fix either.
- Aggregate consequence: on real traces the smoothed-grid delta MAE is 3.55 vs 1.11 for the unsmoothed grid (section 14.1), and the effect survives light R.
- What this is not: it is not a defect of the native-cadence change. It is a property of feeding `DeltaCalculator` an RTS-smoothed series, which production does today (`PrepareGraphDataRunner.kt:271`). It matters here because it changes the baseline against which native cadence is judged, and because it argues for the split series: raw native for `delta`, smoothed native for `shortAvgDelta`/`longAvgDelta` (section 14.2).
- Open: the field value of the learned R of the app-scoped filter is unknown; the R sweep covers 1-64 and the attenuation is present at every value.

### 14.8 Predictive metric (NativeCadencePredictiveHarnessTest)

A third harness, contributed from `~/Downloads/NativeCadencePredictiveHarnessTest.kt` and wired into `plugins/smoothing/src/androidHostTest`, measures what oref actually does with the deltas instead of slope accuracy: `pred(h) = now + d × h/5` for `d ∈ {delta, short, min(delta, short)}`, compared with the truth at +15 and +30 minutes and with persistence (`d = 0`). Differences are block-bootstrapped over decisions and macro-averaged over datasets. It now uses the real `DeltaCalculator` (with a parity test against `PortedDeltaCalculator`, 200 random series), the real `statusData`, and the real UKF behind `PRED_SMOOTHER=ukf`.

Result with the real UKF (subset `all`, predictor `DELTA`; 2-3 datasets per target because of the reduced run):

| Target | Persistence MAE h=15 | GRID_UKF MAE | RAW_NATIVE MAE | Target | Persistence h=30 | GRID_UKF | RAW_NATIVE |
|---|---|---|---|---|---|---|---|
| 1 min | 9.10 | 10.40 | 15.57 | 1 min | 14.10 | 18.83 | 29.56 |
| 2 min | 12.65 | 13.59 | 17.49 | 2 min | 16.26 | 20.13 | 28.31 |
| 3 min | 9.19 | 10.10 | 14.29 | 3 min | 14.74 | 18.58 | 27.82 |

The same ordering holds with the stand-in smoother on the full dataset set, and for `SHORT` and `MIN`.

- **The smoothed grid is the best delta-based arm at every cadence** with the extrapolation scale fixed at 1. Native arms are significantly worse than `GRID_UKF` at that scale (bootstrap CIs exclude zero in nearly every row) - but 14.9 shows that after fitting the scale the difference collapses to ≤1 %, so this is a scale effect, not a difference in information.
- **Persistence beats every delta arm**, at both horizons, in 4 or 5 of 5 datasets. Extrapolating a noisy rate by ×3 (h=15) or ×6 (h=30) is worse than assuming no trend.
- The LS-slope advantage and the predictive metric disagree, and 14.9 settles it against the LS reading: after fitting the scale, the grid and native arms are tied, so the apparent predictive superiority of the smoothed grid was shrinkage, not better noise handling. The split-series argument still rests on slope MAE alone and is not confirmed by predictive skill.
- Caveats: this is `DeltaCalculator` accuracy, not the full oref (no IOB/COB in the prediction); the metric is a bare linear extrapolation and is dominated by the `h/5` gain; and only 2-3 datasets per target were used for the UKF run. But the direction is consistent across smoothers, predictors and horizons.

### 14.9 Fitted-gain (LAD) check of the predictive metric

The 14.8 ranking uses an unscaled extrapolation (`g = 1`). Since a noisy rate estimate is expected to lose to persistence at `g = 1`, the harness now also fits the scale: `pred = now + g·d·h/5`, with `g` minimising the LAD objective (weighted median of `-b/x`, `b` = persistence error, `x = signedErr - b`) and leave-one-dataset-out cross-validation. It prints SHORT rows for `GRID_UKF`, `GRID_PROJ`, `SPLIT_NATIVE`, `CAUSAL_NATIVE` and the `moving` subset. Real UKF run, reduced file set, `h = 15`, predictor SHORT, subset `all`:

| Target | Arm | MAE at g=1 | g_LAD | MAE at g | LOO MAE | corr(d, change) |
|---|---|---|---|---|---|---|
| 1 min | GRID_UKF | 10.39 | 0.230 | 9.04 | 8.96 | 0.137 |
| 1 min | GRID_PROJ | 11.58 | 0.178 | 9.01 | 8.95 | 0.131 |
| 1 min | SPLIT_NATIVE | 11.57 | 0.187 | 9.00 | 8.94 | 0.135 |
| 1 min | CAUSAL_NATIVE | 12.12 | 0.167 | 9.04 | 9.02 | 0.124 |
| 2 min | GRID_UKF | 13.60 | 0.261 | 10.70 | 12.43 | 0.137 |
| 2 min | SPLIT_NATIVE | 14.39 | 0.230 | 10.68 | 12.41 | 0.136 |
| 3 min | GRID_UKF | 10.13 | 0.354 | 8.86 | 8.88 | 0.314 |
| 3 min | SPLIT_NATIVE | 11.01 | 0.293 | 8.86 | 8.90 | 0.313 |

Moving subset, SHORT, h=15, LOO MAE: 1 min GRID_UKF 29.60 / SPLIT_NATIVE 39.28 (only 2 datasets, unstable); 2 min 25.79 / 25.91; 3 min 23.46 / 23.11. Stand-in smoother on the full set gives the same picture (e.g. 1 min all: 8.98 / 9.03).

- After fitting the gain the 14.8 gap collapses: LOO differences are ≤0.1 mg/dL (≤1 %) across arms. The "smoothed grid is significantly better" result was mostly the fixed gain acting as shrinkage; the fitted `g` is 0.17-0.35, far from 1.
- The correlation of the predictor with the future change is also similar across arms (0.12-0.31 all, 0.21-0.57 moving), with no consistent winner.
- **A tie is not equivalence.** With `corr` 0.12-0.31 the delta explains at most ~10 % of the variance of the future change (`R² ≤ 0.1`), and with 2-7 datasets there is little power. The honest statement is: **neither superiority nor equivalence is shown.** Claiming equivalence would need a pre-specified tolerance and a confidence interval of the difference that lies inside it; neither exists yet.
- **The signal is small overall.** On the same sample, the best LOO MAE improves on persistence by 1.5 % (1 min: 8.96 vs 9.10), 1.7 % (2 min: 12.43 vs 12.65) and 3.4 % (3 min: 8.88 vs 9.19). The whole delta question is a second-order effect, which is itself a strong argument against building a separate native series for delta quality alone.
- Sample-size caveat: the bootstrap resamples decisions inside a dataset, not datasets. With 2-7 datasets it says nothing about cross-dataset uncertainty, and LOO at 2 datasets is a single split. The 14.5 rejection of a 5 % slope gain and the 14.9 ties should be read with the same scepticism.
- **Not measured here:** the loop-frequency/reactivity benefit discussed in #5148. That is a gate argument, not a delta-accuracy one. merge8 already runs the loop at `ApsLoopInterval` on the newest reading (`PostCalculationRunner.kt:125-169`), so native cadence does not unlock faster runs by itself; whether fresher deltas make those runs better is a separate question this metric does not answer.
- Not yet done: the full AutoISF pipeline metric (eventualBG error or dosing outcomes) with IOB/COB, which would penalise a slope only in the phase where insulin actually moves BG. That is the next step if the predictive question is reopened.

### 14.10 Full AutoISF status pipeline with a native stream (first cut)

A `NATIVE` stream was added to `AutoIsfPipelineSimulationTest` in the research checkout: the status series is the regular native grid at the source cadence, fed through the same smoother as the grid arm, and then into the real `GlucoseStatusCalculatorAutoIsf`. New test `nativeCadenceStatusReport` runs five arms per dataset (`raw_S0`, `grid_newest_5_S0/S3`, `native_S0/S3`) and pairs them on the same decision points.

First result, `native_S3` minus `grid_S3` (median |difference| / p95, mg/dL/5min, and signed bias):

| Dataset (source) | delta | shortAvg | longAvg |
|---|---|---|---|
| aidex (1 min) | bias -0.03, 2.18/8.77 | +0.01, 2.14/8.74 | +0.02, 1.85/8.03 |
| sibionics2 (1 min) | +0.00, 1.96/6.87 | -0.14, 1.89/6.96 | -0.14, 1.42/6.35 |
| libre2 (1 min) | -0.06, 2.11/7.82 | -0.09, 1.98/7.54 | -0.08, 1.73/6.08 |
| syai_a (1 min) | +0.30, 2.22/6.92 | +0.31, 2.28/7.13 | +0.23, 2.64/6.72 |
| ican (3 min) | -0.13, 2.12/6.10 | -0.13, 2.44/6.68 | +0.10, 1.02/4.39 |

Across the 16 datasets the median absolute difference is roughly 1.4-2.8 (delta), 1.5-2.9 (short) and 1.0-2.6 (long), with bias mostly inside ±0.45. So the native stream changes the status by a couple of mg/dL at the median, symmetrically, not by a systematic shift.

- What this does **not** answer: which arm is more accurate. The harness's `raw_S0` reference is not the raw stream: with `S0` (no smoothing) the projection copies nothing, so `raw_S0` receives the same 5-minute grid as `grid_newest_5_S0` (their difference is exactly 0.00 by construction). Pairing against the noncausal Savitzky-Golay reference is the next step.
- Caveat: the AutoISF calculator reads raw readings for the parabola and the status grid for `DeltaCalculator`, so this measures the delta part of the full status, not dosing outcomes (`DetermineBasalAutoISF` is still a mock in the harness).

### 14.11 Accuracy against the noncausal reference in the full AutoISF status

The `nativeCadenceStatusReport` arms are also scored against the centered Savitzky-Golay reference (MAE of delta vs a 5 min reference slope and short vs 15 min, on all points; the reference is built only from reference values). Dexcom G4/G5/G6 metabonet traces are in the run as 5-minute controls.

**Harness bug found and fixed:** the first native runs were computed on 1-2 points per decision. The `nativeSeries` helper walked the observations with `firstOrNull { it.ts >= time }`, and since the list is newest-first that returned the newest reading rather than the one bracketing `time`, so almost every slot was rejected as a hole. With an index-based bracket (`indexOfFirst { it.ts <= time }` plus its predecessor) the series has the full 181 points at 1 min and the UKF pass now visibly changes all of them.

Corrected results (`S0`, no smoother - this isolates cadence; MAE in mg/dL/5 min, all points):

- Across the 15 one-minute datasets of that run native is within about ±0.25 of the grid for both `delta` (e.g. aidex 0.86 vs 0.80, libre2 1.15 vs 1.34, syai 0.50 vs 0.59) and `shortAvgDelta` (aidex 1.55 vs 1.61, sibionics2 1.87 vs 1.87, syai 0.76 vs 0.79). No systematic shift, no clear winner at raw cadence.
- With the UKF (`S3`) the picture separates: native `delta` is better than grid `delta` on every one-minute dataset (aidex 1.82 vs 2.93, sibionics2 2.82 vs 3.85, libre2 1.46 vs 2.61, syai 0.46 vs 1.33), while grid `shortAvgDelta` is mostly better than native (aidex 0.69 vs 1.25, libre2 0.64 vs 1.26). The RTS pass stabilizes the 15 min average but attenuates the 5 min slope (14.7); a native series keeps more independent points for the slope, so the slope improves, but the average loses the smoothing benefit.
- Dexcom 5 min controls: native and grid agree within 0.01 on every metric (G6 delta 4.34/4.35, short 2.36/2.35), as required - the native builder is a no-op at 5 min, and the residual is the phase shift from anchoring at the newest reading.
- `ican` (3 min), after the reference slope was fixed to interpolate between bracketing decision points: `delta` 0.97 native vs 0.75 grid at `S0`, 0.55 vs 1.40 at `S3`; `shortAvg` 1.29 vs 1.06 at `S0`, 1.02 vs 0.40 at `S3`. Same shape as the 1-minute data: native wins the smoothed delta, loses the 15 min average.

The guard conclusion does not change: `< 2.0`. Native at raw cadence is a wash, and the smoothed native arm trades a better delta for a worse short average - not a clear win for 2- and 3-minute sensors yet.

Also checked the causal UKF (`S4`, RTS off) as the "maybe RTS is the problem" arm: the trade-off does not change. On aidex `native_S4` has delta MAE 1.71 vs 1.89 for `grid_S4`, but short 1.49 vs 0.72; the same shape repeats across the one-minute datasets. Neither smoothing mode makes the native arm dominate the grid, so the short/long question for 2-3 min stays open on purpose rather than being decided by one metric.

### 14.12 The absolute grid arm (upstream's planned rework)

The harness already models the grid upstream plans (Milosh, #5148: `epoch mod 5 min`, no anchor) as `Anchor.ABSOLUTE`, and `nativeCadenceStatusReport` now runs two absolute-grid arms (`grid_absolute_5_S0/S3`) next to the anchor-seeded ones. The glucose status is then computed from that grid, which is the pessimistic reading: it is what happens if the status keeps reading the cached grid after the rework instead of the fresh series the split adds.

Median MAE across the 15 one-minute datasets of that run (all points), anchored grid vs absolute grid:

| arm | delta | shortAvg |
|---|---|---|
| S0 anchored | 0.72 | 1.61 |
| S0 absolute | 2.68 | 1.50 |
| S3 anchored | 2.81 | 0.76 |
| S3 absolute | 3.34 | 1.02 |

The three Dexcom 5 min controls are identical in both arms (0.00 difference), as they must be. The absolute grid is clearly worse for `delta` on fast sources: its newest bucket can sit up to 5 minutes behind the decision time, so the slope is measured at an older time. `shortAvg` is roughly a wash. That is exactly the argument for the split: the absolute grid is a cache/autosens grid, and the glucose status, SMB and the loop trigger must read the fresh series (native or status) rather than the absolute grid. In this fork that fresh series already exists, so the rework is compatible with our design - it would only simplify the grid underneath.

Implemented on `research/ukf-5227`: both bucketing paths now sit on `floorDiv(time, 5 min) * 5 min`, and `referenceTime`, its seeding, re-anchoring and the `gridOffset`/`adjustToReferenceTime` helpers are deleted. The anchor tests were rewritten to the new policy (buckets are epoch-aligned; the newest bucket is never after the newest reading and lags it by less than one step), and `:plugins:main`, `:workflow`, `:plugins:aps`, `:implementation` and the smoothing harness suite are green. `statusData`/`nativeData` are unchanged and still anchored at the newest reading - they are what SMB, AutoISF and the loop trigger read.

### 14.13 What the absolute grid costs the `actualBg` readers

With the absolute grid, `bucketedData[0]` can lag the newest reading by up to one step. Measured on the real traces (`gridHeadFreshnessReport`, median / p95 across decision points, 15 one-minute datasets of that run): the lag is 0.3-4.2 / 1.1-4.9 minutes, with 50-100% of decisions at least 2 minutes stale; the value differs from the fresh series by 0.4-3.2 mg/dL median and up to 16 mg/dL at p95. The anchored grid is 0.0 everywhere, which is the freshness the absolute grid gives up. Dexcom 5 min controls are 0.0 because those traces are already epoch-aligned.

Consequence: every consumer that means "current BG" (bolus wizard, quick wizard, carbs dialog, SMS BG reply, wear wizard, keep-alive status check, treatment sheet) now reads `actualStatusBg()` (`statusData ?: bucketedData`) - the same fresh series SMB, AutoISF and the loop trigger use. The cached grid is left to autosens, COB and the graph.

### 14.14 Two- and three-minute cadence by thinning the one-minute traces

The real 2/3 min evidence was one 2-minute dataset and two 3-minute ones, so the same status comparison was rerun with every 2nd and every 3rd reading of the 16 one-minute traces (`AUTOISF_SIM_DOWNSAMPLE=2|3`). Same harness, same reference, median MAE across datasets (all points):

| arm | 1 min | 2 min | 3 min |
|---|---|---|---|
| S0 grid | 0.72 delta / 1.61 short | 1.48 / 1.67 | 2.25 / 1.84 |
| S0 native | 0.85 / 1.60 | 1.60 / 1.67 | 2.74 / 2.25 |
| S3 grid | 2.81 / 0.76 | 2.34 / 0.66 | 2.04 / 0.77 |
| S3 native | 1.69 / 1.25 | 1.54 / 0.92 | 1.60 / 1.11 |

The trade-off is the same at every cadence: with the UKF the native series has the better `delta` and the worse `shortAvgDelta`; without it they are close, and at 3 min native is slightly worse on both. No cadence shows native dominating both metrics, so the guard stays `< 2.0`. Caveat: the cadence is simulated by thinning real one-minute traces - the values are real, the noise structure of a native 2/3 min sensor is not.

Real 3-minute sessions: two JugglucoNG exports (2026-12-08) yielded 16 three-minute sessions (about 53 days in total, with a 48 h window per dataset). Median MAE with the UKF: grid 1.80 delta / 0.67 short, native 1.19 / 1.08 (native better on delta in 12 of 16 sessions, better on short in 5). Without smoothing: grid 1.67 / 1.49, native 1.98 / 1.81 - native slightly worse on both. Same trade-off as at 1 minute: native wins the smoothed delta, loses the 15 min average. Verdict unchanged: no dominance at 3 minutes, guard stays `< 2.0`. The CSV files stay outside the repo.

### 14.15 Split arms in the full status (delta from one series, averages from the other)

The report also scores the two mixes at the same decision points: delta from the raw arm, short/long from the smoothed one (and the reverse), grouped by cadence.

1-minute (16 datasets), median MAE delta / short:

| arm | delta | short |
|---|---|---|
| grid S0 | 0.66 | 1.80 |
| grid S3 | 3.36 | 0.88 |
| native S0 | 0.70 | 1.79 |
| native S3 | 1.82 | 1.32 |
| raw delta + RTS grid short | 0.70 | 0.88 |

At 1 minute the RTS pass hurts `delta` and helps `shortAvg`, so the mix takes the best of both and Pareto-improves every single arm.

3-minute (17 datasets: `ican` + 16 Juggluco sessions):

| arm | delta | short |
|---|---|---|
| grid S0 | 2.53 | 1.61 |
| grid S3 | 1.69 | 0.57 |
| native S0 | 2.49 | 1.99 |
| native S3 | 1.35 | 1.05 |
| raw delta + RTS grid short | 2.49 | 0.57 |

At 3 minutes RTS helps both windows, so the mix adds nothing over the plain RTS grid, and the native series has the best delta but the worst average. 5-minute controls: native equals grid (S3 0.85 / 0.32 vs S0 1.39 / 0.86).

So the split is an improvement only where RTS attenuates `delta`, which is the 1-minute case; it is not a general fix, and the native series adds nothing to it. The predictive metric stays the gate, and it finds the arms tied after fitting the gain (14.9, 17).

## 15. Production implementation (2026-12-08)

Next-step 5 is done: the native series was implemented on `4.0-apex-integration` (local commits `63071b21a2`..`8767f89161`) and has since been moved to the research branch `research/ukf-5227`, because it is not production-ready material yet. Deliberate decisions:

- **Store**: `AutosensDataStoreObject.buildNativeData()` builds the row inside `createBucketedData()` when the median gap (`typicalIntervalMs`) is below 2 minutes, anchored at the newest reading; holes wider than `typicalInterval + 30 s` are left empty (section 5, option 2). `clone()` carries it; `actualNativeBg()` and `getNativeDataTableCopy()` are pure accessors.
- **Smoothing**: the cadence branch projects the already-smoothed observation stream onto the row with `nativeProjectionToleranceMs` = half the row's own step; a 1-minute source outside the raw-observation list gets `smoothWithoutLearning` (the statusData policy). No second learning pass — the section 4 fallback stays unused for now.
- **Consumers**: SMB (`GlucoseStatusCalculatorSMB`) reads `getNativeDataTableCopy() ?: getStatusDataCopy()`; the gate reads `actualNativeBg() ?: actualStatusBg()`. No `LoopCadence` port, no toggle (section 7): `isLoopRunDue` remains the only pacer.
- **What is deliberately not done**: the split series (raw delta + smoothed short/long) stays parked on the predictive metric (14.6/14.9); the estimator is unchanged (`DeltaCalculator` untouched); autosens, AutoISF parabola and the grid are untouched. Section 6's "return null instead of zeros" question is open on purpose.
- **Tests**: `AutosensDataStoreNativeDataTest` (null at 2/3/5 min; regular minute grid; hole skip; clone independence; pure accessors; a timing reference), `PrepareGraphDataRunnerTest` (projection tolerance), `GlucoseStatusTestSMB` (native precedence, status fallback paths unchanged). All touched module suites green; the `:app` compile gate is blocked by unrelated uncommitted work in this worktree, not by this change.
- **Cost**: the full `createBucketedData` over a 34 h 1-minute window (2040 readings, native row of 2040 points) takes 1.5 ms median on the JVM. On the phone (Xiaomi M2101K7BNY, API 33), measured with the `app_process` + dex harness of `docs/loop-cadence-sweep-phone-benchmark.md` (no APK, no instrumented test): p50 0.52-0.63 ms and p90 0.94-1.52 ms over 5 rounds x 300 cycles, with `native=2040` in the gate. The same pass without a native row is 0.13 ms p50 at 3 min cadence and 0.83-1.06 ms at 5 min, so the native row costs a fraction of a millisecond per loop cycle. Re-run after the absolute grid (which makes the second `statusData` sweep run on every load instead of almost never): 0.45-0.72 ms p50 at 1 min, 0.14-0.15 at 3 min, 0.82-1.45 at 5 min - no change beyond run-to-run noise, the extra sweep is not measurable on this phone.

Relation to 14.11: the status-report harness built its own `nativeSeries` helper; the store builder covered here is pinned by the tests above (full-span row, points resume after a hole). If that harness is revived, build it on `getNativeDataTableCopy()` instead of a local helper.

Open tracks: the upstream proposal (parked) and the split series (parked on the predictive metric). The RTS delta attenuation track is closed in sections 16-18; see section 19 for the handoff.

## 16. Production-faithful replay: RTS attenuation under the real call pattern (2026-12-08)

Next-steps 1-2, measured with `RtsDeltaProductionFaithfulHarnessTest` (opt-in `RTS_PROD_RUN=1`, `:plugins:smoothing`). Section 14.7 used a fresh filter per pass and a fixed R; this replay uses one persistent filter per (dataset, arm) and evolves learned R exactly as the app-scoped instance does.

**Call-pattern model.** Forward replay oldest to newest, one decision every 5 minutes, the store rebuilt at each decision from the readings that existed then (nothing newer leaks), one `UnscentedKalmanFilterPlugin` instance carried across cycles:
- classic path, what `PrepareGraphDataRunner.kt:239-240` calls: `smooth()` on the 5-minute grid (learning), then `smoothWithoutLearning()` on the status series;
- dense path, `PrepareGraphDataRunner.kt:220-236`: `smooth()` on the 1-minute observations, then projection onto the status series (5-minute tolerance) and the native row (half-step tolerance). No second no-learning pass, as in production.
- Store window: the full loaded store (capped at 34 h, the production bound) by default; a 2 h run checks window sensitivity (`RTS_PROD_WINDOW_H`).
- Reference: least squares slope of the full-resolution trace (5 min for `delta`, 15 min for `shortAvg`). Arms: the series production reads (RTS), the same series unsmoothed (raw), and the causal candidate of 14.7 (two forward-only passes, `S(now | <= now) - S(now-5 | <= now-5)`).

**Delta MAE (mg/dL/5 min), 1-minute datasets, full store:**

| Dataset | classic RTS | classic raw | classic causal | dense status | dense native | dense raw | dense causal |
|---|---|---|---|---|---|---|---|
| aidex | 3.54 | 0.78 | 2.48 | 2.55 | 2.59 | 1.08 | 2.57 |
| libre2 | 4.82 | 2.15 | 3.75 | 4.11 | 4.10 | 1.73 | 4.24 |
| libre3_a | 4.39 | 1.38 | 3.38 | 3.05 | 3.04 | 1.25 | 3.02 |
| sibionics2 | 3.62 | 0.99 | 2.56 | 2.56 | 2.59 | 1.33 | 2.55 |
| syai_a | 1.27 | 0.38 | 0.80 | 0.51 | 0.53 | 0.49 | 0.55 |
| 1-min decisions-weighted | 3.55 | 1.15 | 2.62 | 2.58 | 2.60 | 1.18 | 2.61 |

The last row is weighted from the rows above; the run's exact aggregates over available references differ by at most 0.02 because a few decisions fall in data gaps without a reference (dense RTS 2.565, native 2.582, raw 1.179, causal 2.596).

2-3 minute sources (classic): cgm2min RTS 2.60 vs raw 1.33, ican/cgm3min 2.12 vs 1.05.

- The classic 1-minute subtotal reproduces 14.1 for RTS (3.55 vs 3.546); raw is 3.8% higher (1.15 vs 1.111) because this replay rebuilds the store at every decision (the status series is anchored at the decision), while 14.1 sliced a full-store status. The attenuation itself is not an artefact of the fresh-filter setup, and persistence, field R and the full store do not remove it.
- `causal` recovers about a quarter of the RTS loss on the classic grid (3.55 to 2.62) but nothing on the dense path (2.57 to 2.60); it never beats raw.
- `raw` wins `delta` on every dataset, classic and dense. Native raw vs grid raw is a wash (1.18 vs 1.15), consistent with 14.11.
- `shortAvg` goes the other way: RTS is better than raw on every 1-minute dataset in both patterns (e.g. aidex 1.11 vs 2.01 classic, 1.25 vs 2.01 dense; syai 0.44 vs 0.78). The 30-minute average agrees: long MAE RTS 0.46 vs raw 0.49 (classic) and 0.65 vs 0.74 (dense). Smoothing helps the averages and hurts the 5-minute slope, which is exactly the split series of 14.2.

**Field learned R** (read after every decision; the open question of 14.7):
- classic: per-dataset medians 16.0-21.2 (the 5-minute floor is 16), ends 16.0-28.2, excursions up to 169.4 (one G6 trace) and 101.7 (libre3 1-minute).
- dense: medians 1.0-3.2 for aidex/sibionics2/libre3/syai (floor 1.0; syai pinned at the floor), 20.5 for libre2; range 1.0-31.8.

The field R lives at or near the profile floor most of the time. 14.7's sweep covered R 1-64; the classic excursions reach 169.4 and 101.7, beyond it. Since the measured attenuation grows with R, the direction holds above the sweep, but the exact retention there is not measured.

**Window sensitivity.** Full store vs 2 h: on the informative 1-3 minute classic subset RTS is 2.770 in both windows (raw 1.107 vs 1.104); dense 2.565 vs 2.572. The MAE is unchanged; only the R excursions differ (max 169 to 225 classic, 31.8 to 108 dense). The attenuation is a local property of the RTS endpoints, not of the learning history length. The classic all-dataset aggregate is control-dominated (Caveats) and is not used for this check.

**Caveats.** On the 5-minute controls the raw `delta` is the reference chord itself, so their raw MAE is degenerate and the cross-pattern aggregate is dominated by them (22,551 of 29,379 classic decisions); compare per dataset or use the 1-minute subtotal. `ican.csv` and `cgm3min_a.csv` are byte-identical, so their rows are identical by construction. In the dense pattern the RTS arm is the projected 5-minute status while the raw arm is the 1-minute native row, so that contrast mixes smoothing with granularity; the raw-status arm (same 5-minute series as the RTS arm, unsmoothed) reads 1.14 vs 2.57, so the penalty is the smoothing, not the granularity. The reference is a least squares slope over the trace, not the true BG, so all arms share its bias.

**Verdict (next-steps 1-2).** The attenuation is a real production property. For `delta` the answer to "causal or raw" is raw: the causal two-pass helps only the classic grid and never beats the unsmoothed series, while taking `delta` from the raw series (native where it exists, grid otherwise) wins everywhere; the RTS series stays the input for the 15- and 30-minute averages (`shortAvgDelta` and `longAvgDelta` are both better than raw). That is the shape of the split series of 14.2, but it does not un-park the split: the predictive metric (14.8-14.9, reconfirmed in 17) is the gate for changing what the loop consumes, and it showed neither superiority nor equivalence. No production change follows from this replay, and no production code was changed in this track.

## 17. Predictive metric on the production-faithful arms (2026-12-08)

Section 14.9 concluded "neither superiority nor equivalence" from a harness that built a fresh filter per call. This run repeats the predictive metric on the section 16 replay: one persistent filter per (dataset, pattern), field learned R, full store. Same harness (`RtsDeltaProductionFaithfulHarnessTest`); `RTS_PRED_ITERS` sets the bootstrap iterations (2000).

**Metric.** At every decision, `pred(h) = now + d * h / 5` for `d` in {`DELTA`, `SHORT`}; truth is the mean trace value within ±90 s of `now + h`, for h = 15 and 30 min. Subsets: `all`, and `moving` (|truth(15) - now| >= 20 mg/dL). MAE is computed per dataset and macro-averaged. `g` is the LAD-fitted gain (weighted median of `-b/x`, `b` = persistence error, `x` = the arm's contribution), `MAE(g)` is at that gain, `LOO` refits `g` without each dataset and scores the held one. `dP` is the mean absolute-error difference vs persistence at g = 1, with a block (12) bootstrap CI over decisions, macro across datasets.

**Delta, h = 15:**

| Pattern | Subset | Arm | MAE g=1 | g | MAE g | LOO | dP [CI] |
|---|---|---|---|---|---|---|---|
| classic | all | RTS_STATUS | 9.72 | 0.554 | 8.87 | 8.80 | +0.13 [-0.09, +0.33] |
| classic | all | RAW_STATUS | 11.77 | 0.407 | 8.87 | 8.96 | +2.19 [+1.89, +2.47] |
| classic | all | CAUSAL | 10.85 | 0.455 | 8.80 | 8.80 | +1.26 [+1.01, +1.51] |
| classic | moving | RTS_STATUS | 20.46 | 1.132 | 20.72 | 20.25 | -8.43 [-9.05, -7.81] |
| classic | moving | RAW_STATUS | 19.62 | 0.867 | 19.38 | 19.43 | -9.27 [-10.01, -8.51] |
| classic | moving | CAUSAL | 19.42 | 0.905 | 19.70 | 19.37 | -9.47 [-10.13, -8.80] |
| dense | all | RTS_STATUS | 12.74 | 0.154 | 9.00 | 9.07 | +3.57 [+3.04, +4.13] |
| dense | all | RTS_NATIVE | 12.64 | 0.161 | 8.99 | 9.07 | +3.46 [+2.94, +3.99] |
| dense | all | RAW_NATIVE | 14.23 | 0.131 | 9.02 | 9.08 | +5.06 [+4.44, +5.68] |
| dense | all | CAUSAL | 14.71 | 0.115 | 9.03 | 9.08 | +5.55 [+4.89, +6.20] |
| dense | moving | RTS_STATUS | 23.04 | 0.824 | 25.00 | 23.37 | -4.76 [-6.03, -3.49] |
| dense | moving | RAW_NATIVE | 23.47 | 0.732 | 25.11 | 23.41 | -4.33 [-5.87, -2.86] |

Persistence MAE: 9.59 (classic, all), 28.89 (classic, moving), 9.17 (dense, all), 27.80 (dense, moving).

- **The fitted gain is far from 1 again** (0.12-0.55 in `all`), so the g=1 ranking is a shrinkage effect, exactly as in 14.9. At g=1 the smoothed arms look better than raw on the classic grid (9.72 vs 11.77); after fitting they collapse to a tie (LOO 8.80 vs 8.96).
- **No arm wins consistently.** RTS vs raw, LOO: classic all RTS by 0.16, classic moving raw by 0.82, dense all a tie (9.07 vs 9.08), dense moving a tie (23.37 vs 23.41). The causal arm lands in the same band (best in classic all, 8.80; worst in dense moving, 24.44).
- `SHORT` repeats the picture (h=15): classic all LOO RTS 8.86 vs raw 8.79; dense all 9.05 vs 9.02. The moving subset is where every delta-based arm clearly beats persistence (e.g. classic 20.2-20.7 vs 28.9), but that gap is against persistence, not between arms.
- **Verdict.** The production-faithful replay reconfirms 14.9: after fitting the scale the arms are tied within ~0.2 mg/dL (<= 2 %), `g` is 0.1-0.6, and no pre-specified tolerance or cross-dataset CI exists. Neither superiority nor equivalence of the split series is shown, so it stays parked. The 14.9 caveats still apply (bootstrap resamples decisions, not datasets; 5 dense datasets; linear extrapolation only). The full AutoISF pipeline with IOB/COB is run in section 18.

## 18. Closed loop with the full AutoISF pipeline (aaps-insilico, 2026-12-08)

The full-pipeline question, run in `aaps-insilico` (a separate repo): a UVA/Padova-like virtual patient (Visentin 2018 equations) is driven in a closed loop by the real AAPS Kotlin code through a JVM bridge - `UnscentedKalmanFilterPlugin`, `AutosensDataStoreObject`, `GlucoseStatusCalculatorAutoIsf`, the COB/autosens pipeline and `DetermineBasalAutoISF` - so IOB/COB come from the patient model and the recommendations actually move glucose.

**Design.** The bridge was built against this branch at `e974532b46` (a disposable AAPS worktree; the pinned line lacks the `rtsSmoothingEnabled` field). A `SIM_RTS` environment variable read in the bridge's `GlucosePipeline` sets that field by reflection, so the paired arms differ only in the RTS backward sweep: same subject, profile, scenario, noise seed and insulin. 27 eligible subjects; scenarios `fcl-3meals` (24 h, 3 x 50 g, fcl mode) and `announced-snack` (8 h, 2 x 50 g + 20 g snack, announced). Statistics are paired over subjects: mean of off - on, bootstrap CI over subjects, Wilcoxon signed-rank p. The preregistered gate (`docs/ukf-candidates-plan.md`) treats "RTS off" as the candidate against production "on": dTBR <= +0.5 pp, dTIR >= -0.5 pp, dLBGI <= +0.05, insulin-in-fall <= +3 % TDD.

| Metric | fcl-3meals (24 h) off-on [CI] p | announced-snack (8 h) off-on [CI] p |
|---|---|---|
| TIR | +1.07 pp [+0.00, +2.15] p=0.047 | -1.08 pp [-2.20, +0.00] p=0.059 |
| TBR < 70 | -0.82 pp [-1.90, +0.30] p=0.158 | 0 (no events in either arm) |
| TBR < 54 | -0.39 pp [-0.90, -0.01] p=0.074 | 0 |
| LBGI | -0.148 [-0.268, -0.022] p=0.014 | +0.007 [-0.001, +0.018] p=0.267 |
| SMB count | -5.26 [-7.70, -2.89] p=0.0009 | -4.15 [-5.19, -3.18] p<0.001 |
| Total insulin | -0.28 U [-0.50, -0.09] p=0.004 | -0.38 U [-0.63, -0.18] p=0.0002 |
| Insulin while falling | -2.8 pp [-4.5, -1.2] p=0.010 | -3.0 pp [-5.1, -0.8] p=0.023 |

Negative values mean lower with RTS off; for TBR/LBGI/insulin that is the better direction.

- **No consistent glycaemic effect.** TIR moves +1.07 pp toward RTS off in the 24 h scenario and -1.08 pp away from it in the 8 h one, both marginal (p=0.047 / 0.059); LBGI is significant in one and null in the other. With two scenarios the sign of the TIR effect is not established.
- **The consistent effect is insulin exposure.** With RTS on the loop gives 4-5 more SMBs, 0.28-0.38 U more insulin, and 2.8-3.0 pp more of its insulin while glucose is falling, in both scenarios (all p < 0.05). This is the loop-level counterpart of the delta attenuation: the RTS-smoothed slope under-reports falls, so the controller is less held back while glucose descends.
- **Gate.** With RTS off as the candidate, `fcl-3meals` passes all four criteria; `announced-snack` fails the TIR criterion (-1.08 < -0.5) while TBR is zero there, so no hypo exposure exists to weigh. The gate therefore does not establish RTS off as better; it establishes that a benefit of RTS is not demonstrated, while its insulin cost is.
- **Caveats.** The controller is the ported AutoISF factor chain, not full oref dosing; 27 subjects, two scenarios, one paired run each; the 8 h scenario has zero TBR in both arms and says nothing about hypo safety; disabling RTS changes the whole smoothed series (status, averages, delta), not only `delta`; the bridge needed API-drift adaptations for this branch (horizon plugin removed, `autoISF(profile)` signature), made only in the disposable `aaps-insilico` checkout, never in AAPS.
- **Verdict.** The full-pipeline question closes as: no demonstrated glycaemic benefit from RTS, a consistent increase in insulin delivered while falling. That agrees with sections 16-17 on the delta side. It does not by itself justify a production change - the gate is not passed in both scenarios - but it strengthens the case for revisiting which series feeds `delta`, and it is the first loop-level evidence in this document.

## 19. Handoff: state, reproduction, open questions (2026-12-08)

**Where things stand.** The RTS delta attenuation track is closed with a verdict:
- the attenuation is structural and survives the production call pattern, field learned R and the full store (16);
- the predictive metric shows no arm superior or equivalent after fitting the gain (17);
- the closed loop with the full AutoISF pipeline shows no consistent glycaemic benefit from RTS and a consistent insulin cost (18).

The split series (raw `delta` + smoothed `short`/`long`) stays parked on the predictive metric. No production code was changed by this track. The upstream proposal remains parked.

**Artifacts.**
- Harness: `plugins/smoothing/src/androidHostTest/kotlin/app/aaps/plugins/smoothing/RtsDeltaProductionFaithfulHarnessTest.kt`
- Plan: `docs/superpowers/plans/2026-12-08-rts-delta-production-faithful.md`
- Closed-loop scripts (separate repo `aaps-insilico`, uncommitted there): `python/runner/rts_compare.py`, `python/runner/rts_stats.py`, and the `SIM_RTS` switch in `bridge/src/main/kotlin/app/aaps/sim/GlucosePipeline.kt`.
- Earlier harnesses referenced here: `NativeCadenceDeltaSmoothingHarnessTest`, `NativeCadencePredictiveHarnessTest`, `AutoIsfPipelineSimulationTest` (all in `:plugins:smoothing` androidHostTest).

**Reproduction.**

```sh
# Kotlin harness: the synthetic checks always run, the dataset pass is opt-in.
RTS_PROD_RUN=1 ./gradlew :plugins:smoothing:testAndroidHostTest --rerun --configure-on-demand \
  --tests "app.aaps.plugins.smoothing.RtsDeltaProductionFaithfulHarnessTest"
# env: UKF_DATASETS, RTS_PROD_OUT, RTS_PROD_MAX, RTS_PROD_EVAL_STEP_MIN,
#      RTS_PROD_WINDOW_H (default 34 h; 0 = no truncation), RTS_PROD_METABONET_PER_FAMILY,
#      RTS_PRED_ITERS
```

```sh
# Closed loop: needs a sim-bridge classpath built against an AAPS worktree that has
# rtsSmoothingEnabled (this track used a disposable worktree at e974532b46).
cd ~/Projects/Dia/aaps-insilico
SIM_CLASSPATH=<worktree>/sim-bridge/build/sim-classpath.txt \
  .venv/bin/python python/runner/rts_compare.py --limit 30 --scenario fcl-3meals --out out/rts_compare_30.json
SIM_CLASSPATH=<worktree>/sim-bridge/build/sim-classpath.txt \
  .venv/bin/python python/runner/rts_stats.py out/rts_compare_30.json
```

**Traps for the next reader.**
- On 5-minute sources the raw `delta` is the reference chord itself, so the control rows are degenerate for delta MAE (16, Caveats); compare per dataset or use the 1-minute subtotal.
- `ican.csv` and `cgm3min_a.csv` are byte-identical.
- The harness reads `learnedR` and `sessionMeasurementCount` by reflection into private fields; if those fields move, it fails loudly by design.
- A backwards replay would trip the plugin's timestamp reset every cycle and silently degenerate to `rInit`; keep the replay oldest to newest.
- The 1-minute datasets are the only ones that carry dense arms: the native row exists only below 2-minute cadence.
- The `aaps-insilico` bridge needed API-drift adaptations for this AAPS line (no horizon plugin, `autoISF(profile)` signature); they live only in that checkout, never in AAPS.
- The 8 h announced-snack scenario produced zero TBR in both arms: it carries no hypo evidence.

**Open questions.**
- Does a raw-`delta` policy (rather than RTS off) change loop outcomes? The loop experiment toggles the whole RTS sweep, not only `delta`.
- The predictive metric has little power (5 dense datasets, decisions-only bootstrap); claiming equivalence would need a pre-specified tolerance and a cross-dataset CI.
- Full oref dosing outcomes (IOB/COB feeding `DetermineBasalAutoISF` proper, not the ported ISF chain) are still unmeasured.
