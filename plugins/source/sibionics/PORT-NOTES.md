# Sibionics source module — P1 port notes

Test task used by P1 (`<TEST>`): `:plugins:source:sibionics:jvmTest` (jvm target; corpus lives in `jvmSharedMain`, see build.gradle.kts).

Exclusion log — every JugglucoNG file NOT ported in P1 gets a line here with its reason.
- SibionicsStartupRecovery.kt + SibionicsStartupRecoveryTest.kt — deferred to Task 4 (depends on SibionicsAlgorithmRebuilder/SibionicsAlgorithmContext, algorithm-layer cluster).
- SibionicsObservationCadenceTest.kt — deferred to Task 4 (references SibionicsReplayHarness / sensor-observation types from the algorithm layer).
- SibionicsProbeSensitivityTest.kt — deferred to Task 4/P2 (exercises SibionicsRegistry.buildIdentity gating alongside the decoder; the decoder itself is covered by the probe TSV replay in the registry tests). Registry is P2.
- SibionicsSessionRestartPersistenceTest.kt — deferred to P2 (android.content.Context/SharedPreferences registry persistence).
- SibionicsDeviceBindingTest.kt — deferred to P2 (exercises SibionicsRegistry/SensorBluetooth binding, 33 body references).
- SibionicsProbeSensitivityTest.kt — deferred to P2 (SibionicsRegistry.buildIdentity).

Main-corpus files not ported in P1 (by design):
- SibionicsBleManager.kt — P2 (BLE/connection manager over AAPS plumbing).
- SibionicsRegistry.kt — P2 (AAPS Preferences registry).
- SibionicsAdvertisementRecovery.kt — P2 (Android BLE scan, androidMain).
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

## Reading-layer fixes (2026-12-01, from the 2026-11-30 CN field log)

The hotfix held on hardware (563 AA55 frames, no storms, the full 4980-record replay fully gated),
but the reading layer poisoned the loop: four warmup placeholder inserts of 1.8 mg/dL
(raw_glucose=1 → 0.1 mmol/L) tripped BgQualityCheck's "doubled values" into LGS for the whole
hour, and the sensor's block resets re-inserted the same indices with changed content.

- **Input floor, deliberate divergence from the reference**: JugglucoNG has NO input floor —
  its `isValidAlgorithmGlucoseMgdl` is ours verbatim (`> 0 && <= max`), `MIN_ALGORITHM_MMOL = 1f`
  only decides whether the exact-core candidate is trusted (below it the driver falls back to
  raw + delta and still emits), the CN record's `status` field is parsed but never used, and the
  adaptive model's output clamp is not the default STOCK path. AAPS doses insulin on the value,
  so `SibionicsConstants.MIN_SAMPLE_MMOL = 1f` (18 mg/dL, under anything a wearable really
  measures) drops placeholder records before the model, the journal or the graph
  (`drop-warmup-<idx>`); the cursor still advances past the minute they occupy.
- **Live high-water mark, ported from the reference** (`lastLiveAlgorithmIndexSeen`): a live
  re-serve of an already-processed index is dropped (`drop-live-behind-<idx>-<mark>`); the mark
  is seeded on exact-state restore and journal rebuild (`lastIndex - 1`), updated on every live
  sample, reset on session restart and rehydration. The stale gate now applies to non-live
  samples only, exactly like the reference's `processEntry`.
- **Forward-only cursor**, like the reference's `advanceLastIndex()` — a live journal-gap page
  behind the cursor no longer rewinds it.
- Known follow-up (not fixed here): the CN history pages' `eventTimeMs` is computed from
  `addTime - numOfUnreceived*60`, which on this firmware yields timestamps ~7.5 days stale for
  real 61-hour history; the poisoned `startTimeMs` is what let repeated live re-serves falsely
  fire `session-restart` (twice in the field log). The reference shares the computation.
