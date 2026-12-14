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

## Validation

- Base: `pr-fork/feature/sibionics-native-source` @ `862b24079e`.
- Commits:
  - `765eda234e` - replace vendor exact cores with a validated raw baseline
  - `97c4e7d294` - drop the QR probe-sensitivity decoder, sensitivity is configured
  - `d66f2e8126` - STOCK mode becomes RAW sensor value, no vendor-app claim
  - `2a5da50544` - NOTICE states no vendor algorithm code ships; schema updated
- Module tests: `:plugins:source:sibionics:jvmTest` 238 passed, 0 failed.
  `:plugins:source:sibionics:testAndroidHostTest` 109 passed, 0 failed.
- App tests: `:app:testFullDebugUnitTest` 155 passed, 1 failed. The failure is
  `ContributedPluginsTest`, which expects every contributed plugin's order key and
  does not find 560 for `SibionicsPlugin`. It fails the same way at the branch
  base. It is not caused by this rework.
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
> Tests: the Sibionics module is green (`jvmTest` 238/0, `testAndroidHostTest`
> 109/0). The app suite is 155/156. The one failure is `ContributedPluginsTest`:
> it expects an order key 560 for `SibionicsPlugin`. It fails the same way at the
> branch base, so it is pre-existing and not from this rework.
> `PreferenceKeySnapshotTest` and `PluginLifetimeWorkScanTest` pass.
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
