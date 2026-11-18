# blaqone/AAPS-autoISF core port to `4.0-apex-integration` — design

**Date:** 2026-11-10
**Status:** approved by user (chat, 2026-11-10). Phase 1 of 2; phase 2 (UI/display) gets its own spec+plan.

## Goal

Port blaqone's AAPS 4.0.0 + AutoISF 3.2.1 additions — the dosage-affecting core — onto the fork's
production branch `4.0-apex-integration` (KMP/Metro tree, worktree `../AndroidAPS-merge8`).
Phase 2 ports the display/UI features separately.

## Sources and targets

- **Source of truth:** `blaqone/AAPS-autoISF`, branch `aaps4-autoisf`, tip `a7ac644544`.
  Local clone: `/Users/jetcat/Projects/Dia/AAPS-autoISF` (remotes: `origin`=blaqone, `fork`=JetFoxy/AAPS-autoISF).
- **Shared base with the neighboring branch:** `2d08884674` = tip of `autoisf-3.2.1`
  (worktree `../AndroidAPS-autoisf`). blaqone's delta = `2d08884674..a7ac644544`
  (18 commits, 71 files, +1789/−344). Features that blaqone shipped before that base live in the
  neighboring branch and are ported from there the same way (intent-level).
- **Target:** prod `4.0-apex-integration`, worktree `/Users/jetcat/Projects/Dia/AndroidAPS-merge8`,
  current tip `9a5783a36f`. Direct per-feature commits on the branch (user's pattern), **no push**.
  Existing WIP in that worktree (`NoiseAdaptiveKalmanSmoothingPlugin.kt` + its test) is off-limits;
  every commit uses an explicit pathspec.
- Prod's AutoISF is version `3.2.0` (July port) with fork-only hunks (DynamicCR, exercise mode,
  activity-classifier wiring, FslCalibration, own loop cadence via `SmbIntervalGate`).

## Porting rule

Intent-level port, not cherry-pick: prod and blaqone diverged from different ancestors, and prod
carries fork hunks blaqone lacks. Brand-new files (no prod counterpart) are copied verbatim then
adapted (imports/keys); edits to shared files are re-implemented onto prod's version, preserving
fork hunks untouched. Reference commits per feature are listed below; when in doubt, match
blaqone tip `a7ac644544`.

## Approved decisions

1. Activity target-offset applies during temp targets too (remove the `!isTempTarget` guard,
   `coerceAtMost(180)` cap stays) — yes.
2. Libre-calibration SMB-pause removal is accepted (calibration is done in Juggluco; the on-prod
   settings never applied a correction, only the dead SMB-pause window) — yes.
3. Commits go directly on `4.0-apex-integration`, no push until the user says so — yes.

## Phase 1 scope (this spec)

Implementation order C3 → C1 → C4 → C5 → C2 (removals first so shared files are touched once).

### C3. Remove the Libre calibration feature ⚠ SAFETY

Reference: blaqone `e1969ebecf` ("the settings did nothing — the part that applied offset, slope
and smoothing was never ported"; confirmed on prod: `XdripSourcePlugin` has no FSL application).

- Delete keys `FslCalibrationEnd` (BooleanKey), `FslCalibrationDuration` (IntKey),
  `FslCalibrationStart` (LongNonKey) and their strings (KeysStrings + values strings.xml).
- Delete the "Libre special settings" screen entries and every `calibrationStopsSMB` /
  `calibrationMinutes` check in `GlucoseStatusCalculatorAutoIsf.kt` and `OpenAPSAutoISFPlugin.kt`.
- Update `app/src/testFull/resources/prefs-schema.txt`.
- ⚠ Dosing effect: only for a user who armed the calibration trigger (SMB/AutoISF weights are no
  longer paused for the calibration window). Otherwise a no-op.

### C1. Algorithm review-hardening + 3.2.1 (plugins/aps) ⚠ SAFETY

References: blaqone `39f93d8660` (one autosens value, activity handed over directly),
`2f113db8f4` (inactivity option C, issue #2), `3936fc0ef6` (never-reads-autosens-twice tests),
plus the 3.2.1 sleep rule and version from the clean port (base).

- New file `plugins/aps/src/commonMain/.../openAPSAutoISF/ActivitySensitivity.kt` (verbatim from
  tip): `activitySensitivityRatio(...)` with option C — activity: `min(autosens, activityRatio)`;
  autosens < 1: autosens wins; else: `min(max(autosens, activityRatio), autosensMax)`.
  Also `ActivityState(ratio, activityDetected, inactivityDetected)` and `defaultActivityRatio(...)`.
- `DetermineBasalAutoISF.kt`: new trailing param `activity: ActivityState = ActivityState()`;
  replace the preference reads at lines 291–293 (`ActivityMonitorRatio`, `ActivityMonitorStepsActive`,
  `ActivityMonitorStepsInactive`) with `activity.*`. Fork hunks (DynamicCR, exercise mode, labeled
  rounding, SmbIntervalGate usage) stay untouched.
- `OpenAPSAutoISFPlugin.kt`: keep writing `ActivityMonitorStepsActive/Inactive` to preferences as
  last-known-state, build `ActivityState(...)`, hand it to `autoISF(profile, autosensResult.ratio,
  activity)` and into the `determine_basal(...)` call. `autoISF()` gains the `activity` param.
- Target-offset block: drop `&& !isTempTarget` (approved decision 1).
- Single autosens read per run: audit `autoISF()` for a second autosens fetch; port the three
  guard tests from blaqone.
- Sleep rule → 3.2.1: `useSleepState && (recentSteps5 + recentSteps10 + recentSteps15 ==
  recentSteps30Minutes)` — prod currently has `< ... && now >= inactivity_idle_end`
  (`OpenAPSAutoISFPlugin.kt:665`). Match blaqone tip exactly.
- `autoIsfVersion = "3.2.1"` (from `"3.2.0"`).
- ⚠ Dosing effects: option C semantics; offset during temp targets.

### C4. Automation actions and triggers (plugins/automation, 3.2.1-compatible) ⚠ SAFETY

Reference: blaqone `7df12e5635`. Class names and JSON fields identical to AAPS 3.4.2.6 AutoISF so
exports from that version import cleanly.

- Replace the two existing files `ActionAutoisfEnable.kt` / `ActionAutoisfDisable.kt` with
  blaqone's single `ActionAutoIsf.kt` (four actions: Enable, Disable, `ActionSetAcceWeight`
  (Double 0–1, step 0.05), `ActionSetIobTH` (Int 10–100, step 5) + `AutoIsfAutomationLimits`).
  Persisted keys already exist on prod with identical names and meaning — reuse, no new keys:
  `ApsUseAutoIsfWeights`, `ApsAutoIsfBgAccelWeight`, `ApsAutoIsfIobThPercent`.
- New `TriggerAutoIsf.kt`: `TriggerBgAcceWeight`, `TriggerIobTH` (Comparator-based).
- `ActionFactory` / `TriggerFactory` entries; `AutomationStrings` additions;
  compose editors per blaqone (`ActionEditors.kt` +43, `TriggerEditors.kt` +47,
  `ChooseActionSheet.kt` +8, `ChooseTriggerSheet.kt` +4) and the automation strings.xml entries.
- Tests: `ActionAutoIsfTest`, `TriggerAutoIsfTest` (from blaqone, adapted to prod test base).
- ⚠ These actions write dosing-relevant AutoISF settings.

### C5. Scenes: AutoISF settings with revert ⚠ SAFETY

Reference: blaqone `3e3a0a45ca`.

- `core/data/.../model/SceneAction.kt`: add `SceneAction.AutoIsfSettings(enabled: Boolean?,
  acceWeight: Double?, iobThPercent: Int?)` with limit constants (0–1, 10–100).
- `SceneSerializer.kt`: encode/decode `"autoisf_settings"` with per-field coercion into limits
  (missing fields stay null).
- `core/data/.../model/ActiveSceneState.kt`: add `AutoIsfPrior(enabled, acceWeight, iobThPercent)`.
- `ActiveSceneManager.kt`: persist/restore `priorAutoIsf` in the active-state JSON (survives app
  restart).
- `SceneExecutor.kt`: `capturePriorAutoIsf()` before activation; apply with coercion in
  `executeAction`; revert from `priorAutoIsf` at scene end (manual or expiry), grouped with
  SmbToggle/ProfileSwitch in the revert loop; per-value confirmation lines.
- Strings: `scene_action_autoisf_on/off`, `scene_action_acce_weight`, `scene_action_iobth`
  (CoreUiStrings + values strings.xml, English only).
- Tests: `SceneSerializerTest`, `SceneExecutorTest` additions from blaqone.
- Scene-wizard editor UI is phase 2; serialized scenes with the action already round-trip.

### C2. Fixed CGM correction: slope and offset only ⚠ SAFETY

Reference: blaqone `45bc5ddb03`. Defaults are no-op, so shipping is inert until configured.

- New `plugins/source/src/commonMain/.../BgSlopeOffset.kt` (verbatim): `value × slope + offset`;
  slope clamp 0.5–1.5, offset clamp −50..+50, result floor 40 mg/dL, `value==0` passes through;
  `isActive(slope, offset)` helper. Test `BgSlopeOffsetTest` verbatim.
- New keys: `DoubleKey.BgSourceCorrectionSlope` (default 1.0), `DoubleKey.BgSourceCorrectionOffset`
  (default 0.0) + strings. New persisted keys, new names — no semantic-rename risk.
- `XdripSourcePlugin.kt` (`processBundle`): apply correction to `EXTRA_BG_ESTIMATE`; when the
  value changed and xDrip sent no raw, keep the received value as `raw`; debug-log corrections.
- Preference screen: `bg_source_with_sensor_settings` sub-screen (upload, sensor-change, slope,
  offset) per blaqone; `prefs-schema.txt` update.
- Applies only to the xDrip intake path (Juggluco-via-xDrip included), regardless of the active
  APS plugin; corrected values are stored/uploaded to NS as-is. The duplicate control on the
  AutoISF screen is phase 2.

## Out of scope (phase 2, separate spec/plan)

Loop interval 1–10 + SmbIntervalGate reconciliation; newest-BG everywhere (Overview, LastBgData,
TrendCalculator, bolus wizard, BG age in seconds); status line / LoopStatusLine; parabola switch
(smoothed) + shortest-parabola slider + ParabolaFit; graphs gating + iobTH in IOB graph + AutoISF
values line + PrepareGraphDataRunner; AutomationStateStore → shared code (+ desktop/ios stub
removal) and the states-import fix; scene wizard AutoISF section; AutoISF-screen CGM-correction
controls; AIV storage decision (prod's AutoIsfValues table vs blaqone's loop-result factors).

## Constraints

- Preserve CRLF where present; explicit imports; English-only strings; no user-facing concatenations.
- Never change a persisted key's meaning (new keys get new names; deletions are deletions).
- Do not touch `NoiseAdaptiveKalmanSmoothingPlugin.kt` / `NoiseAdaptiveKalmanSmoothingTest.kt`
  (WIP in merge8). Every commit uses an explicit pathspec.
- After each feature: run the touched module's test suite. At the end: full compile and an
  exclusion audit (no DynamicCR/Apex/period-calendar hunks leaked into the ported code).
- No actuator commands involved — physical verification not required; all ⚠ dosing changes are
  reported explicitly for the user's field-test decision. Do not claim complete without user
  confirmation.

## Test plan (per feature)

| Feature | Suite |
|---|---|
| C3 | `:core:keys` compile, `:plugins:aps` androidHostTest (AutoISF*), prefs-schema test |
| C1 | `:plugins:aps` androidHostTest `--tests '*AutoISF*'` (incl. ActivitySensitivityTest, autosens-once tests) |
| C4 | `:plugins:automation` androidHostTest (ActionAutoIsfTest, TriggerAutoIsfTest) |
| C5 | `:core:objects` tests (SceneSerializerTest), `:implementation` androidHostTest (SceneExecutorTest) |
| C2 | `:plugins:source` androidHostTest (BgSlopeOffsetTest, XdripSourceWorkerTest) |
| final | `./gradlew :app:compileFullDebugKotlin --configure-on-demand`, exclusion audit, module suites re-run |
