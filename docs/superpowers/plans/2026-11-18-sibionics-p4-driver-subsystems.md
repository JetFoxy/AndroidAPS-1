# Sibionics — P4: driver subsystems (review H3)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Connect the ported-but-unreachable driver subsystems from review finding H3 (`docs/sibionics-branch-review-2026-11-18.md`), so calibrated selections emit calibrated values, recovered restores rebuild instead of resetting, the battery is reported, and a worn-out sensor surfaces as such.

**Architecture:** All changes stay inside `plugins/source/sibionics` (androidMain wiring + jvmSharedMain where the ported logic already lives). No new modules, no new user-facing preference semantics.

**Spec:** `docs/superpowers/specs/2026-11-17-sibionics-native-source-design.md`. P1–P3 + review fixes are committed on `4.0-sibionics-source`.

## Global Constraints

- Reference: `/Users/jetcat/Projects/Dia/JugglucoNG/Common/src/main/java/tk/glucodata/drivers/sibionics/` (read-only).
- RED→GREEN per task, commit per task; full gates: `jvmTest`, `testAndroidHostTest`, `:app:compileFullDebugKotlin`, prefs snapshot.
- `*_CALIBRATED` selections must not stack with AAPS `LinearCalibrationPlugin` — keep the no-stacking warning and document the policy in the preference subtitle.
- Physical verification on Sibionics 2 / GS1 Chinese / EU-Hematonix remains the release gate.

## Review Focus

- **Double calibration** — anchors from AAPS CAL records + AAPS linear calibration would correct twice. Verify the selected mode and the warning text.
- **Anchor time base** — anchors are session-relative (`sessionStart = startTimeMs`), not wall-clock arbitrary; wrong basis silently shifts every calibrated value.
- **Rebuild vs reset on restore failure** — rebuilding from a journal that contains a different session must not mix generations.

---

### Task 0: CAL-anchor bridge for `*_CALIBRATED`

**Files:** `SibionicsBleManager.kt`, `SibionicsRegistry.kt` (baseline stubs), `SibionicsPlugin.kt`, new `SibionicsCalibrationAnchors.kt` (androidMain), test in `androidHostTest`.

**Interfaces:** consumes AAPS `PersistenceLayer` CAL records (`getValidCalibrationEntriesSince(sessionStart)` per spec), produces `List<SibionicsCalibrationAnchor>`; `emitEntries` passes them to `processPreparedMeasurement(measurementMmol = ...)`.

- [x] RED: calibrated selection with one anchor at index N shifts the emitted value for index > N; STOCK ignores anchors (`SibionicsCalibrationAnchorTest`).
- [x] GREEN: anchors fetched per batch from `getValidCalibrationEntriesSince(startTimeMs)` only while a calibrated selection is active; `SibionicsAlgorithmContext.applyIntegratedCalibration` is the single entry point; ADAPTIVE_V2 also receives the anchors as references. `load/saveIntegratedCalibrationBaseline` now persists a base64 snapshot instead of returning null (round-trip tested, consumed by the Task 1 rebuilder).
- [x] Preference subtitle documents "AAPS linear calibration is the primary path; do not stack".
- [x] Commit.

### Task 1: journalled rebuild on snapshot-restore failure

**Files:** `SibionicsBleManager.kt`, wire `SibionicsAlgorithmRebuilder` + `SibionicsStartupRecovery`, test.

- [x] RED: checkpoint whose snapshot no longer matches the journal (selection change / corrupt state) rebuilds from journal samples and emits the same values as a clean replay; a different-session journal is not mixed (`SibionicsRestoreRebuildTest`).
- [x] GREEN: replace cold `algorithm.reset()` on restore failure with the rebuilder path; report progress through `onStatus`; a journal that does not represent the persisted cursor still resets the cursor cold so generations never mix. The rebuilt exact state is written back as a fresh checkpoint and the calibrated baseline (when a calibrated mode is on) is persisted.
- [x] Commit.

### Task 2: battery reads

**Files:** `SibionicsBleManager.kt`, `SibionicsGattClient.kt` (call site), `SibionicsPlugin.kt`, test.

- [x] RED: a live reading requests `readBattery()` and a `null` parse keeps the last known level instead of reporting 0 (`SibionicsBatteryFlowTest`).
- [x] GREEN: the SIG battery level is read on the sensor's own one-minute cadence — three samples inside a two-percent band (`SibionicsBattery.stabilizationDecision`) then a six-hour periodic refresh; a pending read is abandoned after 3 s, and the session resets on disconnect/restart/stop. The GATT callback now validates the battery characteristic, the read status and the 0..100 range.
- [x] Commit.

### Task 3: reset policy, expiry and reminder

**Files:** `SibionicsBleManager.kt`, `SibionicsPlugin.kt`, `SibionicsPluginListener.kt`, `SibionicsResetReminder.kt` (port), `keys/SibionicsAdvancedKey.kt` (auto-reset days), strings, test.

Already landed with the review closeout: sensor-error dismissal on recovery, distinct `SIBIONICS_DUPLICATE_SOURCE` id, failed-connect reporting.

- [x] RED: `SibionicsResetPolicy` decision drives a notification; expiry posts `SIBIONICS_SENSOR_EXPIRED` once; auto-reset days honoured; postpone/mark-shown remembered (`SibionicsResetFlowTest`, `SibionicsPluginListenerTest`).
- [x] GREEN: the policy runs on the sensor's own cadence in `SibionicsBleManager`; the reset reminder is an AAPS `SIBIONICS_RESET_REMINDER` notification carrying reset/postpone actions instead of a second notification channel (`SibionicsResetReminder.kt` is not ported — AAPS's `NotificationManager` owns channels and actions), and it is dismissed when a reset lands. The command is written immediately or queued until services come up, then a forced reconnect covers a transmitter that ignores it; the tracked session is kept until the restart proves the new one. Expiry notification is deduplicated per driver instance.
- [x] Commit.

### Task 4: journal backfill

**Files:** `SibionicsBleManager.kt`, tests.

- [x] RED: a gap between the journal and the live cursor is requested via `SibionicsSessionPolicy.dataRequestIndex(..., backfillTurn)`; readings keep flowing during the transfer (`SibionicsJournalBackfillTest`).
- [x] GREEN: every other connection fetches one journal-gap page instead of the live cursor, then the turn hands the link back to the stream; the gap advances with `firstMissingIndex` and is cleared when the journal covers the cursor. A cold rebuild that could not restore its snapshot keeps the cursor and waits for the journal, then rebuilds exactly; a journal that does not start at the sensor's first minute is never backfilled backwards (sessions are not mixed). V120 pages are only "live" when their event time is current, matching JugglucoNG.
- [x] Commit.

### Task 5: log sink

**Files:** `SibionicsPlugin.kt` (install `SibionicsLog` sink), tests.

Journal path digest already landed with the review closeout (`SibionicsJournalPath`, tested against `isJournalPath`).

- [x] RED: facade log lines reach `AAPSLogger` (`SibionicsLogBridgeTest`).
- [x] GREEN: `SibionicsLogBridge` installs the sink on plugin start and removes it on stop; level and tag map to `LTag.BGSOURCE`.
- [x] Commit.

### Final verification

- [x] All gates green (`jvmTest` 260, `testAndroidHostTest` 52, `:app:compileFullDebugKotlin`, preference snapshot); self-reviewed while landing each task.
- [ ] Physical verification on the three transmitters (Sibionics 2, GS1 Chinese, EU/Hematonix); GS3 remains replay-only unless one is available.
