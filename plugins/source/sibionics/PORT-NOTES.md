# Sibionics source module — P1 port notes

Licensing/provenance: see `NOTICE` in this directory. This module is derived from JugglucoNG (GPL-3.0), itself a fork of Juggluco (GPL-3.0).

Ported from JugglucoNG: the BLE protocol driver (phases, auth, time sync, data requests, packet parsing) and the algorithm-layer scaffolding around it, including `SibionicsAlgorithmRebuilder`, `SibionicsStartupRecovery` and the replay/observation-cadence tests. The vendor-derived algorithm cores were removed; see "Vendor algorithm removal" below.

Test task used by P1 (`<TEST>`): `:plugins:source:sibionics:jvmTest` (jvm target; corpus lives in `jvmSharedMain`, see build.gradle.kts).

Exclusion log — every JugglucoNG file NOT ported in P1 gets a line here with its reason.
- SibionicsStartupRecovery.kt + SibionicsStartupRecoveryTest.kt — deferred to Task 4 (depends on SibionicsAlgorithmRebuilder/SibionicsAlgorithmContext, algorithm-layer cluster).
- SibionicsObservationCadenceTest.kt — deferred to Task 4 (references SibionicsReplayHarness / sensor-observation types from the algorithm layer).
- SibionicsProbeSensitivityTest.kt — deferred to Task 4/P2 (exercises SibionicsRegistry.buildIdentity gating alongside the decoder). Registry is P2. The decoder was later removed; see "Vendor algorithm removal" below.
- SibionicsSessionRestartPersistenceTest.kt — deferred to P2 (android.content.Context/SharedPreferences registry persistence).
- SibionicsDeviceBindingTest.kt — deferred to P2 (exercises SibionicsRegistry/SensorBluetooth binding, 33 body references).
- SibionicsProbeSensitivityTest.kt — deferred to P2 (SibionicsRegistry.buildIdentity).

Main-corpus files not ported in P1 (by design):
- SibionicsBleManager.kt — P2 (BLE/connection manager over AAPS plumbing).
- SibionicsRegistry.kt — P2 (AAPS Preferences registry).
- SibionicsAdvertisementRecovery.kt — **not ported**. The driver only retries a direct connect; the
  scan-based advertisement recovery from the reference is absent. The dead `shouldUseAdvertisementRecovery`
  policy was removed rather than left as a claim of wired behaviour.
- SibionicsResetReminder.kt — P3 (MainActivity/R/UiRefreshBus UI wiring).
- SibionicsLegacyMigration.kt — dropped entirely (spec: pure Kotlin, no legacy native migration).

Test files not ported:
- SibionicsLegacyMigrationTest.kt / SibionicsLegacyMigrationExtraTests.kt — dropped with the migration subsystem.
- SibionicsManagedSensorIdentityAdapterTests.kt — dropped with the managed-sensor framework (JugglucoNG app concept, not ported).
- SibionicsDeviceBindingTest.kt — P2 (SibionicsRegistry/SensorBluetooth binding).
- SibionicsProbeSensitivityTest.kt — P2 (SibionicsRegistry.buildIdentity).
- SibionicsProbePersistenceTest.kt — P2 (registry persistence).
- SibionicsSessionRestartPersistenceTest.kt — P2 (android.content.Context/SharedPreferences).

## Post-review status (2026-11-18)

Wired in P2/P3 and the review fixes: next-expected cursor semantics (H1), sensor-reset detection (H2), scan permission ordering (H4), background packet dispatcher (M1), signal-lost dismissal (M2), QR photo downsampling (M3).

Landed in P4 (see `docs/superpowers/plans/2026-11-18-sibionics-p4-driver-subsystems.md`):
- CAL-anchor bridge for `*_CALIBRATED` selections and a persisted integrated-calibration baseline.
- `SibionicsAlgorithmRebuilder`/`SibionicsStartupRecovery` on snapshot-restore failure, including a
  journal backfill (`firstMissingIndex` + data-request turn alternation) when the journal has holes.
- Battery service reads with `SibionicsBattery` stabilization and a six-hour periodic refresh.
- `SibionicsResetPolicy`, `SIBIONICS_RESET_REMINDER` (reset/postpone actions), auto-reset days and
  `SIBIONICS_SENSOR_EXPIRED`.

- `SibionicsLog` sink installation at plugin start (forwards the corpus facade to `AAPSLogger` under
  `LTag.BGSOURCE` while the plugin runs).

Landed with the review closeout: sensor-error dismissal on recovery, distinct duplicate-source warning id, failed-connect reporting, pairing-while-running restart (no toggle), stable journal path digest.

## Alerts through the core (2026-12-15)

The five device states raise through `Alerts` as `SibionicsAlertKind`, one kind per title:
link lost = `NOW` (`CONDITION`, resolved by the first reading), sensor expiry = `SOON` (`EVENT`),
the S2 reset reminder = `ACTION` (`EVENT`, its one action sends the reset), and write/setup
failures = `INFO` (`EVENT`). The duplicate-source message stays a plain card. The old Postpone
action has no place: an alert carries one action, and the reset policy reminds again two hours
after a reminder anyway.
- The link alert fires on a sustained absence of readings (about 6 min), not on each Bluetooth
  disconnect: one occurrence per outage, so a brief gap is no alarm and the user's silence holds.

## Hardware hotfix port (2026-11-25, from 4.0-sibionics-source `2faa265b30`)

The parallel round on this branch already carried the timeouts, the Chinese poll, the handshake
phase gates for `STREAMING` and the emission floor. This port closes the remaining gaps against
the 2026-11-22 field log:

- **Frame-magic dispatch**: AA55 frames route to the Chinese parser regardless of the recorded
  protocol mode (`handlePacket` checks the magic before anything else; V120 parsing stays
  marker-switched). Root cause of the V120-recorded/Chinese-answering session feeding pages to the
  wrong decoder.
- **`REQUESTING_DATA` phase**: a repeated `DATA_REQUESTED` is ignored while a request is pending
  or streaming — only the transition writes. The handshake timeout now also covers
  `REQUESTING_DATA`, so a request that never lands restarts the handshake from auth instead of
  looping. `AUTH_ACCEPTED` outside `AUTHENTICATING` is reported, not acted on.
- **stop() gates**: `handlePacket` and `emitEntries` return when stopped, so a re-pair cannot leak
  late packets into the new manager (the dispatcher's session token covers the transport side).
- **Frame-level `rx` logging** through the `SibionicsLog` facade (installed by the plugin under
  `LTag.BGSOURCE`), so hardware logs show the raw exchange: bytes, protocol mode and phase.
- **Handshake relink**: a link that answers auth but never acks activation is dropped and
  reconnected after two unanswered handshakes, per the acceptance's replace-a-link rule (D4).

## Vendor algorithm removal (2026-12-14)

The vendor-derived exact algorithm cores and the probe-sensitivity decoder were removed from
this module. Glucose now comes from the validated raw sensor value with our own models
(Adaptive, Balanced, Responsive, Adaptive V2). The values can differ from the Sibionics app.

The mode that used to be called "STOCK (vendor app)" is now "RAW sensor value". It passes the
raw value through after a range check. It does not copy the vendor app.

## Lifetime, unpair and stop (2026-12-15)

- The sensor lifetime is reported through `BgSource.sensorLifetimeHours` (whole hours from the variant's memory limit, 0 when unknown); core keeps it.
- Unpair stops the driver, removes the record and the pairing keys, resolves the alerts and removes the Bluetooth bond; when the bond cannot be removed the screen says to forget the device.
- Stop clears the battery and last-reading state, so a reload shows nothing stale from the old link.

## Streaming link replacement (2026-12-15)

- A streaming link that brings no packet for 180 s is replaced (close and reconnect), per the acceptance's link-replacement rule (D4); every packet re-arms the window, journal-gap pages included.

## Setup link replacement (2026-12-15)

- A pending connect is cancelled with disconnect-then-close; the setup backstop also covers a leftover STREAMING phase from the previous link. A connected link that never finishes setup is replaced after the setup timeout (15 s) unless this link delivered a protocol frame; GATT status codes are logged.

## Sensor session reset (2026-12-15)

A sensor-side session reset is detected from a proving page, or after two handshake-complete links with no data page by requesting idx=0 and adopting the page as the new session (warm-up gate applies).

## Limitations

- Adaptive V2 artifact quality flags are not yet derived from raw telemetry. Until live
  acceptance gives us a rule, production always reports clean quality; compression artifacts
  are handled only by the residual-based paths.
- Adaptive V2 was re-justified on the raw baseline, and its sensitivity/bias priors were widened
  because raw values are unnormalised. On the recorded traces the measured numbers moved:
  MARD <9% -> 13.4%, 90% coverage >=0.85 -> 0.804, hypo detection delay <=8 min -> 11 min,
  device-lag bias <=0.25 -> 0.294 mmol/L, calibration anchor move >=0.6 -> 0.595 mmol/L,
  artifact widening >=1.15x -> 1.147x. These are the honest costs of removing the vendor
  normalization. Live fingerstick acceptance has to revalidate them before the mode is
  recommended to anyone.
- A second evaluation drives the recorded raw trace through the production path
  (SibionicsRawV2EvaluationTest, against the recorded vendor-app column as a reference -
  recorded data, not fingerstick truth). After sensor warm-up: V2 MARD 22.4%, raw
  passthrough MARD 20.8%, so V2 adds about 1.5 points on raw input. The raw signal itself
  sits far from the vendor app's display (about 21-23% MARD against it), because the vendor
  algorithm applies a large warm-up and drift compensation. Consequences:
  the RAW default mode is only usable together with AAPS calibration by fingerstick, and
  the V2 90% intervals are badly overconfident on raw input (about 16% coverage instead of
  90%) - the uncertainty model needs recalibration on live data before intervals can be
  trusted.
- During sensor warm-up the raw signal is far from glucose. The vendor app hides its
  values in that window. Readings in the first 120 minutes are still received, journaled
  and fed to the algorithm models, but they are not given to the loop, and the plugin
  screen shows the minutes left. This is the same policy as the accepted Dexcom ONE+/G7
  (PR #5431) and Libre 3 (PR #5446) sources. The 120 minutes is the JugglucoNG constant
  (WARMUP_MINUTES in its AdaptiveV2Observation, CUSTOM_MODEL_WARMUP_INDEX in its
  adaptive model), defined once as `SibionicsConstants.WARM_UP_MINUTES`.
