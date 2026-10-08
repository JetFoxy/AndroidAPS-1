# One temporal estimator on a minimally-processed sensor observation

**Status:** Phase 0 complete (measured on real data). Phase 1 design pending.

## Problem

AAPS stacks smoothing on top of resampling. A source yields a glucose value,
`createBucketedData()` places it on a fixed 5-minute grid (interpolated points flagged
`filledGap`), calibration is applied, and only then does a smoothing plugin run; APS reads
`recalculated = smoothed ?: calibrated ?: value` (`core/data/.../InMemoryGlucoseValue.kt:44`).

For any source faster than 5 minutes (Sibionics ~1 min, Libre 1-min), most grid points are
interpolations, so the estimator is fed resampled data and cannot undo the phase lag the vendor
filter and the grid already added. AutoISF's `useRawFit` already bypasses the grid for a trusted
fast source, but only for its parabolic fit (`GlucoseStatusCalculatorAutoIsf.kt:82`).

The UKF smoother already estimates `[G, Ġ]` with adaptive R, dynamic process noise, χ² gating and
RTS smoothing (`plugins/smoothing/.../UnscentedKalmanFilterPlugin.kt`). No new estimator is needed.
The change is to give it the right input.

## Boundary

```
sensor -> source-specific chemistry / sensor-state compensation -> observation (glucose scale,
          before vendor history filters + deconvolution + display rounding)
        -> AAPS: ONE temporal estimator -> APS
```

The observation carries `sourceSensor` (already on `InMemoryGlucoseValue:37`) and, where the source
provides it, an uncertainty interval. AAPS does not re-derive the sensor chemistry and does not add
a second temporal stage.

For Sibionics the exact contract is JugglucoNG's `SibionicsSensorObservation.calibratedMmol`
(sensor-state / ESA compensation retained; vendor history filters, 30-tap deconvolution and display
rounding dropped). The vendor code documents that discarding the ESA term biases the signal by
~+1.2 mmol/L (up to +2.8) — which is why a no-ESA approximation is wrong.

## Phase 0 — evidence (real 11-day Sibionics trace)

Method: replay a recorded trace through the actual vendor pipeline to produce the true observation
stream (`calibratedMmol`, 1-minute cadence), feed it into AAPS's existing UKF / exponential /
average smoothers, and compare. 13,789 settled samples (past vendor warm-up).

| metric (mg/dL) | UKF | Avg | Exp |
|---|---|---|---|
| RMSE vs observation | 0.24 | 0.30 | 0.81 |
| MAE vs observation | 0.02 | 0.17 | 0.56 |
| RMSE vs vendor display | 4.62 | 4.67 | 4.97 |

Effective lag vs the observation (first differences, ±25 min): **UKF 0 min, Avg 0 min, Exp +1 min**;
vendor display 0. The observation itself sits 4.61 mg/dL RMSE from the vendor display; UKF tracks it
at 4.62.

Conclusion: an AAPS UKF fed the real observation adds neither lag nor error over the vendor's own
temporal output, while exponential smoothing lags a minute. The cascade fix is viable.

Caveats:
- No ground-truth blood glucose, so the ~4.6 mg/dL observation-to-vendor gap is the vendor's own
  decomposition/deconvolution, not a measured error.
- At 1-minute cadence with Q/R tuned for a 5-minute grid the UKF is nearly transparent (MAE 0.02):
  it does not lag, but it also barely smooths. Retuning per source cadence is the follow-up.

## Plan

- **Phase 0 (done):** offline replay harness proving the boundary, with the observation stream
  exported from the vendor pipeline. Dev-only, no shipped code, skips when data absent.
- **Phase 1 (mechanism done):** the smoothing plugin now selects a tuning profile by
  `sourceSensor` (`UkfProfile`, default = historical constants, so every existing caller is
  unchanged). Turning this on surfaced the real defect: the segment gate rejected spacing below
  2 minutes, so a 1-minute observation was silently un-filtered and fell back to a raw copy. The
  Sibionics profile accepts the 1-minute spacing; Q/R are left at their defaults because widening
  R only moved the estimate further from the vendor output with no measured benefit.
- **Phase 2 (implemented):** the estimator is fed the raw observation stream instead of the
  interpolated grid. In `PrepareGraphDataRunner.smoothData()`, when the source is marked by the new
  `SourceSensor.rawObservationEstimatorSupported()` predicate (Sibionics; a separate predicate so
  the SMB-gating `advancedFilteringSupported` list is untouched), the runner builds observations from
  `bgReadings`, calibrates them quietly, runs the estimator over them, and projects each grid point's
  `.smoothed` from the observation with the nearest timestamp. The grid calibration call is kept
  unchanged, so its side effects fire exactly as before. Every other source keeps the old path.
  `projectSmoothedOntoGrid` is unit-tested in `PrepareGraphDataRunnerTest`.
- **Phase 3:** surface uncertainty to APS only if a consumer exists (otherwise YAGNI).

### Phase 2 decisions

The gate is a new predicate, not `advancedFilteringSupported` — that list also gates SMB and
AutoISF's raw fit and is owned elsewhere, so it is left alone. The grid's calibration call is kept
so its side effects are unchanged; the observation stream is calibrated separately and quietly.

### Phase 1 measurement (same real corpus)

With the source profile active, the UKF now filters the 1-minute observation: MAE vs the
observation rises from 0.02 (raw fallback) to 0.80 mg/dL and the effective lag stays 0 minutes.
The exponential smoother still lags 1 minute. So the mechanism gives smoothing without the phase
lag, but only once the observation reaches the estimator (Phase 2).

## Artifacts

- Vendor-side export: `SibionicsObservationExportTest.kt` (JugglucoNG fork, branch
  `sibionics-obs-export`) writing `SibionicsReplayHarness.toCsv(replay(fixture, sensitivity=1.4))`.
- AAPS-side harness: `plugins/smoothing/src/androidHostTest/.../SibionicsReplayHarnessTest.kt`
  (reads the observation CSV via `SIBIONICS_OBS_CSV`).

## Sensor-family tooling

UKF tuning is data-driven: `UnscentedKalmanFilterPlugin.UKF_PROFILES_BY_SOURCE` maps a `SourceSensor`
to a named `UkfProfile`; anything unmapped gets `UkfProfile.DEFAULT`. To add a family, define one
`UkfProfile` and add its source entries to that map — nothing else changes.

To tune a family, reuse the replay harness:

```
# 1. Export the family's observation CSV from the vendor pipeline (JugglucoNG toCsv).
SIBIONICS_OBS_CSV=/path/family.csv \
  ./gradlew --configure-on-demand :plugins:smoothing:testAndroidHostTest \
    --tests '*SibionicsReplayHarnessTest' --rerun

# 2. Sweep candidate presets on the same CSV; prints rmse/lag + a paste-ready UkfProfile(...).
SIBIONICS_OBS_CSV=/path/family.csv SIBIONICS_SWEEP=1 SIBIONICS_SOURCE=GS1Sb \
  ./gradlew --configure-on-demand :plugins:smoothing:testAndroidHostTest \
    --tests '*SibionicsReplayHarnessTest' --rerun
```

`SIBIONICS_SOURCE` selects the family (resolved like the sender's string), `SIBIONICS_SWEEP=1` prints
the preset table, and the harness skips cleanly when no CSV is present. Tuning is driven by
`profileOverride`, an internal test-only hook, so production never sees a swept value.

First application beyond Sibionics: **AiDex**. A Juggluco log (`trace.log.txt`, ~7 days, 1-minute
`aidexProcessData glucose=`) extracted to `aidex_obs.csv`, replayed with `SIBIONICS_SOURCE=AidexX`.
Only the 1-minute spacing gate mattered — `DEFAULT` silently fell back to raw at 1-minute spacing,
while `AIDEX_PROFILE = UkfProfile(minSpacingMinutes = 0.5, rateInitMinDt = 0.5)` filters with 0 lag.
The trace carries no separate vendor temporal reference, so R/Q stay at their defaults. `AIDEX` and
`AIDEX_X` are also added to `RAW_OBSERVATION_SOURCES` so the 1-minute stream reaches the estimator.

## Decision recorded

The 1-minute observation reaches AAPS through the existing xDrip bridge
(`BgEstimate`/`Raw` -> `GV.value`/`GV.raw`); no dedicated source plugin is added. The sensor is
identified by the name the sender writes into the broadcast, which the SourceSensor port (Milos,
upstream 211d098) maps to `SIBIONIC_GS1` / `SIBIONIC_GS3` / `SIBIONIC_UNKNOWN`. The Phase 1 tuning
therefore lives in the smoothing plugin, and Phase 2's `rawObservationEstimatorSupported()` gate
matches those entries.

JugglucoNG #578 is merged: each sensor now names itself (`GS1Sb`, `AidexX`, `Ottai`, `iCan`,
`Anytime`, `MQ`, `CareSenseAir`, ...), and `Libre2` is only the fallback / an explicit opt-in. Those
names are exactly what the AAPS port already recognises, so the raw-observation path is active for
Sibionics over both the native and the managed driver. Nightscout followers are deliberately left
`UNKNOWN`.

