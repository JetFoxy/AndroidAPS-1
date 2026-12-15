# Sibionics raw rework - December 2026

This is the outcome record for the vendor-core removal on branch `sibionics-raw-rework`
(base `862b24079e` on `pr-fork/feature/sibionics-native-source`). It is written for
PR nightscout/AndroidAPS#5717. It is not a user manual.

## What changed for users

- **"STOCK (vendor app)" is gone.** The mode is now called **"RAW sensor value"**.
  The driver checks that the raw value is in a sane range and passes it through.
  It does not run the vendor app's algorithm.
- **Values can differ from the Sibionics app.** The raw sensor signal is not the
  same as the app's smoothed and compensated display. Expect different numbers,
  and more so when glucose moves fast.
- **Saved settings keep working.** Stored selection ids 0 and 1 decode to the same
  behavior class as before. They are now `RAW` and `RAW_CALIBRATED`. Nobody loses
  their saved choice, and no migration is lost.
- **The first start after the update is a cold start.** The model snapshot format
  moved from v5 to v6. An old checkpoint fails restore cleanly and the model starts
  fresh. It does not throw.
- **Pairing no longer reads sensitivity from the QR probe decoder.** The vendor
  probe-sensitivity code is gone. The sensor short code still selects a default
  sensitivity from the per-sensor-type table, and a manual override always wins.
- **Sensor lifetime display (a separate small change, not part of the vendor-core
  removal, prepared but not yet committed - held for the maintainer's answer on
  official vs memory-limit lifetime):** Hematonix would use the full Sibionics 1
  memory limit of 572 hours minus 19 minutes (about 23 days 19 hours) instead of
  14 days. EU and CN use the same limit. The vendor app stops at 15 days, but the
  sensor memory keeps working. Sibionics 2 is unchanged at 22 days 18 hours 8
  minutes. GS3 shows no end date. At HEAD the reset deadline
  (`SibionicsConstants.expectedLifetimeMs`) and the displayed end date still
  disagree for Hematonix by about 10 days; the displayed end date is what the
  pending change fixes.

## Algorithm modes now available

Under "Sensor algorithm":

- RAW sensor value (default)
- State model (advanced)
- Balanced tracker (advanced)
- Responsive estimator (advanced)
- Adaptive V2 (experimental)

Each selection can also turn on "Sensor integrated calibration" (a separate
switch). Calibrated modes use the sensor's own integrated calibration and must not
be stacked with AAPS linear calibration. With RAW, calibrate in AAPS.

## Expected divergence from the Sibionics app

- The app runs the vendor's own algorithm. We do not. We show the raw value, or our
  own estimate of it.
- Expect differences in level, in timing, and in how fast the value moves. Large
  differences are most likely at warm-up, at rapid changes, and at compression lows.
- We do not claim the values match the app. The app is a sanity check only.
  Acceptance is by fingerstick.

Measured on the recorded raw trace driven through the production path
(`SibionicsRawV2EvaluationTest`, vendor-app column as reference, not fingerstick truth):

- After warm-up, the raw signal itself is about 20.8% MARD away from the vendor app's
  display. The RAW default mode therefore needs AAPS fingerstick calibration to be usable.
- Adaptive V2 on raw adds about 1.5 MARD points over the raw passthrough (22.4%).
- The V2 90% intervals cover only about 16% of the reference on raw input: the
  uncertainty model is calibrated for vendor-normalized input and must be recalibrated
  on live data before intervals can be trusted.
- During warm-up the raw signal is far from glucose (MARD 60% in the recorded trace).
  The vendor app hides values in that window. Readings in the first 120 minutes are still
  received, journaled and fed to the models, but they are not given to the loop, and the
  plugin screen shows the minutes left. This is the same policy as the accepted
  Dexcom ONE+/G7 (PR #5431) and Libre 3 (PR #5446) sources. The window is the JugglucoNG
  constant (WARMUP_MINUTES = 120, CUSTOM_MODEL_WARMUP_INDEX = 120), defined once as
  `SibionicsConstants.WARM_UP_MINUTES`.

Adaptive V2 was also re-justified on the raw baseline, and its priors are now
wider: raw values are unnormalised, so the filter no longer leans on the
vendor's normalisation. The cost is measurable on the recorded traces: MARD
13.4% (was under 9%), 90% interval coverage 0.804 (was at least 0.85), hypo
detection delay 11 minutes (was at most 8), device-lag bias 0.294 mmol/L (was
at most 0.25), calibration anchor move 0.595 mmol/L (was at least 0.6), and
artifact widening 1.147x (was at least 1.15x). These are the honest costs of
removing the vendor normalization, and live fingerstick acceptance has to
revalidate them before Adaptive V2 is recommended to anyone.

## Validation

- Base: `pr-fork/feature/sibionics-native-source` @ `862b24079e`.
- Commits:
  - `765eda234e` - replace vendor exact cores with a validated raw baseline
  - `97c4e7d294` - drop the QR probe-sensitivity decoder, sensitivity is configured
  - `d66f2e8126` - STOCK mode becomes RAW sensor value, no vendor-app claim
  - `2a5da50544` - NOTICE states no vendor algorithm code ships; schema updated
- Module tests: `:plugins:source:sibionics:jvmTest` 246 passed, 0 failed.
  `:plugins:source:sibionics:testAndroidHostTest` 109 passed, 0 failed.
- Alerts (2026-12-15): the five device states raise through the alert core
  (`SibionicsAlertKind`, catalogue bound in DI; link lost NOW/CONDITION, sensor
  expiry SOON/EVENT, reset reminder ACTION/EVENT, write failures INFO/EVENT,
  duplicate source stays a plain card). Suites after the change: `jvmTest`
  252 passed, 0 failed; `testAndroidHostTest` 115 passed, 0 failed.
- App tests: `:app:testFullDebugUnitTest` 155 passed, 1 failed. The failure is
  `ContributedPluginsTest`, which expects every contributed plugin's order key and
  did not find 560 for `SibionicsPlugin`. It fails the same way at the branch
  base. It is not caused by this rework. Fixed on this branch: 560 is now in the
  test's expected key list, so the app suite is green here.
- `PreferenceKeySnapshotTest` 2/2 and `PluginLifetimeWorkScanTest` 4/4 pass.
  `app/src/testFull/resources/prefs-schema.txt` is unchanged.
- Vendor-code gate: the grep for the old identifiers (`SibionicsExactV`,
  `ExactV115G`, `ProbeSensitivity`, `v116a`, `fVar`, `DAT_`, `ALGORITHM V1.1.`,
  `sBorrow`) finds nothing in the module's Kotlin source. Run it
  case-insensitively (`grep -rni`) because the old labels were mixed case
  (`V116A` next to `v116a`). The recorded sensor packets kept on purpose are the
  two sanctioned trace fixtures (`sibionics_v116a_device_trace.csv`,
  `sibionics_v116a_real_events.csv`) used by the Adaptive V2 tests, plus the
  renamed raw replay (`sibionics_raw_replay.csv`). They are not vendor code.

## Draft PR reply

> Hi Milos,
>
> I reworked the Sibionics driver in #5717. The vendor-derived algorithm code is
> gone: the exact V115G and V116A cores and the QR probe-sensitivity decoder are
> deleted, not renamed. What is left is a validated raw baseline plus our own
> models (State model, Balanced tracker, Responsive estimator, Adaptive V2).
>
> Commits (base `862b24079e` on `pr-fork/feature/sibionics-native-source`):
> - `765eda234e` - replace vendor exact cores with a validated raw baseline
> - `97c4e7d294` - drop the QR probe-sensitivity decoder, sensitivity is configured
> - `d66f2e8126` - STOCK mode becomes RAW sensor value, no vendor-app claim
> - `2a5da50544` - NOTICE states no vendor algorithm code ships; schema updated
>
> Tests: the Sibionics module is green (`jvmTest` 246/0, `testAndroidHostTest`
> 109/0). The app suite was 155/156 at the branch base: `ContributedPluginsTest`
> expected an order key 560 for `SibionicsPlugin` and the port never added it.
> This branch adds 560 to the expected list, so the app suite is green here.
> `PreferenceKeySnapshotTest` and `PluginLifetimeWorkScanTest` pass.
>
> One honest cost to flag: Adaptive V2's priors had to be widened on the raw
> baseline, because raw values are unnormalised. On the recorded traces the
> measured numbers moved: MARD from under 9% to 13.4%, 90% interval coverage
> from at least 0.85 to 0.804, hypo detection delay from at most 8 to 11
> minutes, device-lag bias from at most 0.25 to 0.294 mmol/L, calibration
> anchor move from at least 0.6 to 0.595 mmol/L, and artifact widening from
> at least 1.15x to 1.147x. These are the honest costs of removing the vendor
> normalization; live fingerstick acceptance has to revalidate them before
> the mode is recommended.
>
> Validation plan (as posted in my earlier reply): offline replay of recorded
> sessions with plausibility gates, live fingerstick acceptance on Sibionics 1 CN,
> Sibionics 2 Eco and Hematonix sensors, and CI coverage of the module. The vendor
> app readings are only a sanity column, not a requirement.
>
> The "STOCK (vendor app)" mode is now "RAW sensor value". Values can differ from
> the Sibionics app. Old saved selections still decode to the same behavior. The
> first run after the update cold-starts once because the snapshot format is now
> v6.
>
> Best,
> [name]

## Session state 2026-12-16 (pickup notes for the next session)

Branch `sibionics-raw-rework`, tip `f2312e5081`, pushed to pr-fork. Everything below is verified by live phone logs unless marked otherwise.

### Field validation (real sensor, real phone)

- Alert stack: one LINK raise per >=360 s silence, resolved by the first reading, user silence holds, re-raise on app start keeps the same occurrence. Verified across three log captures.
- Recovery layers, each with its log marker: connect backoff 8 s..300 s cap; `Handshake timeout (2), relinking` (auth ok, activation silent); `Streaming timeout` 180 s (link up, no packets); `Setup timeout` 15 s (connected, no frame yet - covers a stale STREAMING phase via `frameReceivedThisLink`); pending connects cancelled with disconnect-then-close (fixed the 93-minute no-callback BT wedge class; precedent: `AndroidBleCentral.release()`).
- Sensor-side session reset (memory cleared by the vendor app behind the driver's back): the sensor refuses the dead cursor and serves zero pages; after 2 zero-data links the driver probes idx 0, adopts the new session (cursor/journal/checkpoint wiped, warm-up gate applied). Upstream JugglucoNG has the same blind spot (its detection is page-based, and there are no pages); our fallback route is documented in PORT-NOTES.
- Data integrity across all captures: no duplicates, no future timestamps, backfills complete.

### Open decisions (do not lose these)

1. **Warm-up gate on a session reset of a KNOWN sensor** — user challenged it: the insertion site is old, there is no physiological warm-up; JugglucoNG emits immediately (its WARMUP_MINUTES only inflates noise). Agreed proposal, NOT yet implemented: gate only on a fresh pairing, emit immediately when a reset session is adopted on an already-known sensor identity. One small fix + two tests.
2. **`SibionicsSensorLife` pair uncommitted in the worktree** (Hematonix -> shared 572 h minus 19 min limit): field-proven (sensor died at day 23 pre-reset), held for Milos's answer on official-15-days vs memory-limit policy (asked in PR, unanswered).
3. **Milos pending**: lifetime policy + re-review of the rework branch. PR comments are deliberately short now (user preference): announce once, let commits speak.
4. **CGM acceptance**: audit vs upstream `CGM_DRIVER_ACCEPTANCE.md` done (5 PASS / 16 PARTIAL / 24 FAIL); B1/D6/D9, alarms section, B7/B6 (sensorLifetimeHours, GS3 invented expiry removed), D7 unpair, warm-up policy all DONE. Named exceptions for E1-E6/S1-S9/K1-K3 go into the PR body at merge time.
5. Fingerstick acceptance on a healthy sensor still to run (the Hematonix memory keeps being reset; works via JugglucoNG concurrently).

### Build/install for field testing

Release APK: `./gradlew :app:assembleFullRelease --no-daemon` + the four `-Pandroid.injected.signing.*` properties (values in the user's memory, not here). Install with `adb install -r -d` (versionCode 1500 < the store's 2000; DB schema identical). Logcat: `adb logcat -G 16M` first, capture in the background, the app rotates a small buffer in minutes. Hand log zips to a subagent with the failure-shape taxonomy and redaction rules.
