# Sibionics — review fixes (H1, H2, H4, M1–M3)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (inline, user-chosen) or superpowers:subagent-driven-development.

**Goal:** Resolve the blocking/medium findings of `docs/sibionics-branch-review-2026-11-18.md` on branch `4.0-sibionics-source` without changing P1/P2/P3 scope. H3 (driver subsystems: CAL anchors, rebuilder, battery, reset policy, log sink, journal backfill) is deferred to a separate P4 plan.

**Source of truth for each finding:** review file above + JugglucoNG reference (`/Users/jetcat/Projects/Dia/JugglucoNG/Common/src/main/java/tk/glucodata/drivers/sibionics/`).

## Global Constraints

- Working dir `/Users/jetcat/Projects/Dia/AndroidAPS-sibionics`, branch `4.0-sibionics-source`.
- RED→GREEN per task; commit per task (`allCommitted` gate blocks full app builds with a dirty tree).
- Test tasks: `:plugins:source:sibionics:jvmTest` + `:plugins:source:sibionics:testAndroidHostTest`; app graph: `:app:compileFullDebugKotlin`; prefs snapshot: `:app:testFullDebugUnitTest --tests '*PreferenceKeySnapshotTest*'`.
- No new module dependencies.

## Task 0 — H1: next-expected cursor semantics

Finding: port mixes highest-seen and next-expected cursor semantics; one reading lost per reconnect.

Reference semantics (JugglucoNG): `lastIndex` is **next expected**; request = exact cursor (`nextDataRequestIndex`); non-live gate `index < lastIndex` (`:1674`); advance `lastIndex = index + 1` (`:2160`); checkpoint saves `lastIndex` (`:2016`).

Files: `SibionicsBleManager.kt`, `SibionicsBleManagerProtocolTest.kt`.

- [x] RED: test `reconnectRequestsAndEmitsTheReadingAtTheSavedCursor` — session A emits idx 5 (checkpoint 6); new manager on same registry: STREAMING_READY writes `buildDataRequestPacket(6)`; delivering idx 6 emits once; duplicate idx 6 is dropped.
- [x] GREEN: `buildDataRequestPacket(lastIndex)`; gate `sample.index < lastIndex`; advance `lastIndex = sample.index + 1`; save checkpoint `lastIndex` (drop `+1`).
- [x] `mark `lastIndex` / `lastSeenMs` @Volatile` if accessed cross-thread.
- [x] Run both test tasks; commit.

## Task 1 — H2: wire sensor-reset detection

Finding: `SibionicsSessionPolicy` restart rules ported + tested but never called; after a reset every sample is dropped forever.

Reference: `checkSessionRestart` → `restartedSessionStartMs(...)`; on restart `resetForSensorRestart()` (algorithm.reset, journal.clear, lastIndex=0, startTimeMs=0, …); mid-session page → reconnect after 1.5 s to download from idx 0 (`shouldDownloadRestartedSessionFromStart`).

Files: `SibionicsBleManager.kt`, `SibionicsBleManagerProtocolTest.kt`.

- [x] RED: test `confirmedIndexRestartStartsANewSession` — checkpoint at 50 (via emitted idx 49), then deliver live idx 1; expect the idx-1 reading emitted, `registry.loadLastIndex == 2`, `loadStartTimeMs` rebased, next data request from a fresh cursor.
- [x] GREEN: per-batch `checkSessionRestart` before emission; on restart reset algorithm/journal/cursor/start time, persist checkpoint 0, and if the page starts mid-session schedule reconnect (1.5 s) instead of emitting.
- [x] Track `lastSeenMs` from emitted samples for the policy.
- [x] Run both test tasks; commit.

## Task 2 — H4: permission before scan

Finding: `scanning = true` runs before the `BLUETOOTH_SCAN` grant → `startScan` SecurityException on Android 12+.

Files: `SibionicsSetupActivity.kt`.

- [x] GREEN: on S+ always launch the permission contract and set `scanning = true` only in the granted callback; pre-S set it directly. Denied → status text, no scan. Re-tapping still works after denial.
- [x] Compile app graph (`:app:compileFullDebugKotlin`); commit.

## Task 3 — M1: background dispatcher

Finding: default `post` is the main looper; `emitEntries` does `fd.sync()`, a large Base64 checkpoint and `runBlocking { insertCgmSourceData }` on the main thread.

Files: `SibionicsBleManager.kt`.

- [x] GREEN: `HandlerThread("sibionics-ble")` created only when no `post` is injected; handler/dispatcher/reconnect delays run on it; `stop()` quits the thread. Keep `post` param for tests.
- [x] Cross-thread fields (`lastIndex`, `phase`, `lastSeenMs`, `stopped`) `@Volatile`.
- [x] Run both test tasks; commit.

## Task 4 — M2: notification lifecycle

Finding: `SIBIONICS_SIGNAL_LOST` never dismissed; connect failure silent.

Files: `SibionicsPlugin.kt` (extract an internal listener), test.

- [x] RED: listener test — `onReadings` calls `dismiss(SIBIONICS_SIGNAL_LOST)`; `onDisconnected` posts it; `onError` posts `SIBIONICS_SENSOR_ERROR`.
- [x] GREEN: extract `SibionicsPluginListener` (internal, injected NotificationManager) used by `onStart`; dismiss signal-lost + clear `sensorError` on readings.
- [x] Run tests; commit.

## Task 5 — M3: QR gallery downsampling

Finding: full-size photo decode → OOM risk.

Files: `SibionicsQrDecoder.kt` (pure `sampleSizeFor`), `SibionicsSetupActivity.kt`, test.

- [x] RED: `sampleSizeFor` test — 4000×3000 → 2 for maxSide 2048; 1000×800 → 1.
- [x] GREEN: bounds-only first pass, compute `inSampleSize`, second decode, then pixel decode.
- [x] Run tests; commit.

## Final verification

- [x] `:plugins:source:sibionics:jvmTest` (275), `testAndroidHostTest`, `:app:compileFullDebugKotlin`, prefs snapshot.
- [x] Update `PORT-NOTES.md` deferred list (H1/H2/M1–M3 done; H3 → P4).
- [x] Write `docs/superpowers/plans/2026-11-18-sibionics-p4-driver-subsystems.md` covering H3.
- [x] Self-review diff; report branch state; physical verification still pending (unchanged).

## Closeout after re-review (2026-11-18)

- [x] Dismiss `SIBIONICS_SENSOR_ERROR` as well as `SIBIONICS_SIGNAL_LOST` when readings resume; separate `SIBIONICS_DUPLICATE_SOURCE` id so the source-conflict warning cannot overwrite a real error (predicate extracted to `SibionicsSourceConflict`, tested).
- [x] Report failed connects: `SibionicsGattClient.Listener.onError` default method, `connectGatt == null` → plugin error notification (tested).
- [x] M4: pairing while running — `SibionicsPairingRequest.submit` invokes the plugin's registered callback, so the driver restarts without a source toggle; pending pairing still survives an inactive plugin (tested).
- [x] M5: duplicate-source-warning test and plugin-registration test (Metro `@IntKey(560)` + `@ContributesIntoMap`, runtime-visible).
- [x] LOW: journal directory key switched to a stable 24-hex SHA-256 digest, accepted by `SibionicsSourceJournalBackup.isJournalPath` (tested); `isEnabled()` duplication removed by the predicate extraction.
