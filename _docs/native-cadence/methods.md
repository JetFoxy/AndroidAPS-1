# Native-cadence research: methods

This folder collects the analysis of the 5-minute bucket grid in AndroidAPS and the proposal
for an absolute grid plus a fresh series for the glucose status and the loop. This file
describes how the numbers in `analysis.md` were produced, so the claims can be read with the
right confidence.

## Question

On CGM sources that report faster than every 5 minutes, the loop and SMB consume a 5-minute
bucket grid that is anchored to the sensor phase. The grid phase is kept for the life of the
process (for autosens cache stability, issue #5066), which produces the family of symptoms in
#5148. Two questions follow:

1. Is a series at the source's own cadence better than the 5-minute grid for the values the
   loop consumes (`delta`, `shortAvgDelta`, `longAvgDelta`)?
2. What is the right architecture: keep the grid for the cache, and feed the status and the
   loop from a fresh series?

## Data

All traces are real CGM recordings, stored outside the repository (they are not
redistributable):

- 1-minute: 16 series (AiDex, Libre 2, Sibionics GS3 including two replays of the same trace, Sibionics SI App, Syai, 8 Libre 3 sessions, one JugglucoNG session).
- 2-minute: one trace.
- 3-minute: two traces (one of them byte-identical to the other) plus 16 sessions from two
  JugglucoNG exports in December 2026, about 53 days in total.
- 5-minute: Dexcom G4, G5 and G6 traces from the MetaBoNet population data, used as controls.

Values are in mg/dL. Session names carry no sensor serial in any published table; serials
were replaced with neutral labels.

## Instruments

The experiments run the real production classes on the JVM (host tests), not re-implementations:

- `AutosensDataStoreObject` (bucketing, status series, native series),
- `UnscentedKalmanFilterPlugin` (the production smoother, including RTS smoothing and
  `smoothWithoutLearning`),
- `DeltaCalculator` (the production delta estimator),
- `GlucoseStatusCalculatorSMB` / `GlucoseStatusCalculatorAutoIsf` (the production status).

Arms compared per decision point:

- the 5-minute grid as production builds it (anchored at the newest reading, and the absolute
  epoch grid for the planned rework),
- a native series at the source's median cadence,
- unsmoothed vs UKF-smoothed variants.

Reference for accuracy: a centered Savitzky-Golay trace (noncausal) and a least-squares slope
over the full-resolution trace, at the same decision times. Only reference values are used to
build the reference slope, never an arm's own output.

## Metrics

- Slope MAE of `delta` (5 min window) and `shortAvgDelta` (15 min) against the reference.
- A predictive metric closer to what the loop does with the values:
  `pred(h) = now + d * h / 5` for h = 15 and 30 minutes, against the trace at `now + h`, with
  persistence (`d = 0`) as the baseline. A LAD-fitted gain `g` and leave-one-dataset-out
  cross-validation check whether the ranking is a scale effect, and a block bootstrap over
  decisions gives confidence intervals. The predictive metric is the gate for changing what
  the loop consumes.
- Cadence experiments thin the real 1-minute traces to simulate 2- and 3-minute sources. The
  values are real, the noise structure of a native 2/3-minute sensor is not.

## Phone measurements

The on-device numbers use an `app_process` harness: the compiled classes are dexed and run
from `/data/local/tmp` on a Xiaomi Redmi Note 10S (Android 13), with no APK installed and no
instrumented test. One persistent store per session, 30 untimed warm-up cycles, 300 timed
cycles, 5 rounds with different window offsets. This measures CPU time, not battery.

## Closed loop

The full-pipeline check runs in a separate repository (`aaps-insilico`): a UVA/Padova-like
virtual patient is driven in closed loop by the real AAPS Kotlin code through a JVM bridge, so
IOB/COB come from the patient model and the recommendations actually move glucose. Paired
RTS-on/off arms over 27 subjects, bootstrap CI over subjects and Wilcoxon signed-rank tests.

## Reproducibility

The harness sources are on the fork `JetFoxy/AAPS_fork`, branch `research/ukf-5227`. The
datasets are local only, so the numbers cannot be re-run from this repository alone; this
folder is the analysis record, not a runnable test suite.

## Known limits

- The reference is a least-squares slope over a noisy trace, not true BG; all arms share its
  bias.
- The predictive metric is a bare linear extrapolation, not the full oref prediction with
  IOB/COB.
- Bootstrap resamples decisions inside a dataset, not datasets; with a handful of datasets it
  says nothing about cross-dataset uncertainty.
- Host JVM timings differ from the phone; the phone numbers above are the ones to quote.
- Thinned 2/3-minute cadence is not a real sensor's noise structure; the real 3-minute
  sessions are the strongest evidence there.
