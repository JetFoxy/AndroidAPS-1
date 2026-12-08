# Proposal: an absolute bucket grid, and a fresh series for the glucose status and the loop

Status: analysis and prototype, not a PR. The measurements are in `analysis.md`; the method is in
`methods.md`.

## Summary

1. Make the cached 5-minute bucket grid absolute: `bucket = floorDiv(epoch, 5 min) * 5 min`. Delete
   the anchor machinery (`referenceTime`, phase seeding, re-anchoring).
2. Feed the glucose status, SMB and the loop trigger from a fresh series anchored at the newest
   reading, not from the cached grid.
3. For sub-two-minute sources, optionally feed SMB and the loop trigger from a native series at the
   source's own cadence, so deltas are measured over the sensor's minutes instead of 5-minute chords.

The first two parts are the solid proposal. The third is a separate, guarded experiment.

## Problem

The 5-minute grid is anchored to the sensor phase, and the anchor is kept for the life of the
process so that autosens cache keys stay stable (issue #5066). Every symptom in #5148 follows from
that one design: the grid chases the sensor, the newest bucket can lag the newest reading, buckets
come out as interpolations flagged `filledGap`, AutoISF's parabola starves, and the loop is paced by
the grid phase. Each symptom was patched separately (seeding, re-anchoring, a sign fix); an absolute
grid deletes the category instead of patching it.

## Evidence

Measured on real traces with the production classes (details in `analysis.md`):

- **Absolute grid alone is worse for the status.** When the glucose status reads the absolute grid
  instead of a series anchored at the newest reading, median delta MAE across 15 one-minute
  datasets is 2.68 (S0) / 3.34 (S3) mg/dL per 5 min against 0.72 / 2.81 for the anchored grid. The
  newest absolute bucket can sit up to 5 minutes behind the decision time, so the slope is
  measured at an older time. This is why the grid change and the fresh series must land together.
- **What the fresh series buys.** `bucketedData[0]` lags the newest reading by a median of 2.5
  minutes (p95 4.8) on 1-minute sources; the value differs from the fresh series by 1.8 mg/dL
  median and up to 16 mg/dL at p95. Every consumer that means "current BG" now reads the fresh
  series in our fork.
- **RTS attenuation is real.** Under the production call pattern (persistent filter, field R, full
  store) the smoothed-grid delta MAE is 3.55 against 1.15 for the raw series (1-minute datasets,
  weighted). The smoothed series is better for the 15- and 30-minute averages (e.g. aidex short
  1.11 vs 2.01). A predictive metric with a fitted gain then finds the arms tied within ~2 %, so
  the split-series gain is not proven; the attenuation itself is.
- **Native cadence is a wash at one minute.** With smoothing, the native series has the better
  delta and the worse 15-minute average; without, the arms are close. No arm dominates. The guard
  for 2/3-minute sources stays at `< 2 min`.
- **Cost on the phone** (Xiaomi Redmi Note 10S, `app_process` harness, no APK): the full 34 h
  one-minute bucketing pass takes 0.45-0.72 ms p50. The extra status sweep that the absolute grid
  makes run on every load is not measurable above run-to-run noise.

## What is implemented

On the fork `JetFoxy/AAPS_fork`, branch `research/ukf-5227`:

- absolute grid in both bucketing paths, anchor code deleted;
- `statusData` and `nativeData` (sub-two-minute guard) with projection from the smoothed
  observation stream;
- SMB reads `nativeData ?: statusData`, the loop trigger reads
  `actualNativeBg() ?: actualStatusBg()`;
- current-BG consumers (bolus wizard, quick wizard, carbs dialog, treatment sheet, SMS reply,
  wear and Tizen pushes, keep-alive check) read the fresh series;
- host test suites for the touched modules are green.

## What we do not propose

- Changing the delta estimator.
- Lowering the sub-two-minute guard for the native series.
- Changing the RTS smoothing until the predictive question is settled with a pre-specified
  tolerance.
- Moving the overview graph off the grid (it displays the grid on purpose).

## Open questions

- The exact shape of the fresh series upstream wants ("fresh readings ... as loop parameters").
  Our native series is one concrete answer; the simplest upstream version may be the newest
  reading only.
- Whether the loop cadence should follow the SMB interval on fast sources (`min(SMBInterval, 5)`),
  which is a policy decision separate from this proposal.
- Whether a split series (raw delta, smoothed averages) is worth it; the predictive metric does
  not show a difference yet.
