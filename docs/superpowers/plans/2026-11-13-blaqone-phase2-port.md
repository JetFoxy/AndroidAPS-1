# blaqone/AAPS-autoISF phase-2 port (display/UI + deferred core) — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. **Project-specific override (AGENTS.md): implementing subagents are dispatched by the user; the assistant executes inline.**

**Goal:** Port blaqone's display/UI features — the deferred phase-2 list plus new commits `a7ac644544..570c2cc1a9` — onto prod `4.0-apex-integration` as per-feature commits, keeping the activity classifier, minimizing divergence from upstream (new files + small hooks; drop the AIV table).

**Architecture:** Intent-level port of blaqone `origin/aaps4-autoisf` onto the fork's KMP/Metro tree. Source diffs are the code; this plan gives exact files, anchors, adaptation notes, test commands. Feature order: schema-changing P1 first, then display chain, dosage-affecting items (P3-wizard, P4, P2) last.

**Tech Stack:** Kotlin Multiplatform, Metro DI, Compose, Room. **Strings objects are GENERATED** from each module's `src/androidMain/res/values/strings.xml` — edit XML only; property name = resource name.

**Spec:** `docs/superpowers/specs/2026-11-13-blaqone-phase2-port-design.md` (decisions resolved 2026-11-13: AIV table dropped; version-check untouched; lenient Action converter not taken; classifier stays).

**Sources:**
- blaqone clone: `/Users/jetcat/Projects/Dia/AAPS-autoISF`, remote `origin` = blaqone/AAPS-autoISF, branch tip `570c2cc1a9`
- Target: `/Users/jetcat/Projects/Dia/AndroidAPS-merge8`, branch `4.0-apex-integration`, base `5efdda627f` (incl. Nov-13 dev merge)

## Global Constraints

- Work only in `/Users/jetcat/Projects/Dia/AndroidAPS-merge8`. Never `cd`; use `git -C` / absolute paths; gradle via `/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 <tasks> --configure-on-demand` on **JDK 17**. KSP flaky → retry once, then `--max-workers=1`.
- Every commit: explicit pathspec, **no Co-Authored-By lines** (user settings). No push until the user asks.
- Off-limits WIP: `plugins/smoothing/src/commonMain/.../NoiseAdaptiveKalmanSmoothingPlugin.kt` + its test.
- Preserve CRLF. English strings only (delete ru strings of deleted keys; do not hand-translate new ones — Crowdin later).
- New persisted keys get new names; update `app/src/testFull/resources/prefs-schema.txt` for every key added/removed.
- Greps exclude generated mirrors: append `--glob '!**/bin/main/**'`.
- Same compile error twice → stop and report. Search failed twice → ask.

## Review Focus (every task)

- `ActivityClassifier`/`smbCapFactor`/`useActivityTargetOffset` wiring in `OpenAPSAutoISFPlugin.kt` survives untouched (classifier STAYS).
- DynamicCR hunks, exercise-mode branch, `SmbIntervalGate` usage, labeled rounding in AutoISF files survive.
- No hunks leak from Apex/DynamicCR/period-calendar code into ported files (exclusion audit at the end).

---

### Task 0: Preflight

- [x] Confirm state: `git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 log -1 --format='%h'` = `5efdda627f`; worktree clean except the two NoiseAdaptiveKalmanSmoothing WIP files; `git status --short` shows no other `M` lines.
- [x] Confirm blaqone tip: `git -C /Users/jetcat/Projects/Dia/AAPS-autoISF rev-parse --short origin/aaps4-autoisf` = `570c2cc1a9`.

### Task 1 (P1): AIV table → factors in the APS result ⚠ schema change

Source: blaqone `ce33f23eed` (34 files, +271/−3872). Prod keeps an `AutoIsfValues` table (DATABASE_VERSION=41, last migration `migration40to41`). Upstream has no such table — dropping it removes a divergence class.

**Files:**
- Create: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/AutoIsfFactors.kt` (verbatim from blaqone)
- Create: `core/interfaces/src/commonTest/kotlin/app/aaps/core/interfaces/aps/AutoIsfFactorsTest.kt` (verbatim)
- Modify: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/RT.kt` (+1 field `autoIsf`)
- Modify: `core/data/src/commonMain/kotlin/app/aaps/core/data/model/AIV.kt` (delete)
- Modify: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/db/PersistenceLayer.kt` (remove `insertOrUpdateAutoIsfValues`, `getAutoIsfValuesFromTimeToTime`)
- Modify: `database/impl/src/commonMain/kotlin/app/aaps/database/AppDatabase.kt` (version 41→42, drop DAO), `AppDatabaseDaos.kt`, `AppRepository.kt`, `DelegatedAppDatabase.kt`, `di/DatabaseMigrations.kt` (+`migration41to42`: `DROP TABLE IF EXISTS autoIsfValues`), `daos/AutoIsfValuesDao.kt` (delete), `daos/delegated/DelegatedAutoIsfValuesDao.kt` (delete), `daos/APSResultDao.kt` (+query for recent APS results, per source), `entities/AutoIsfValues.kt` (delete), `entities/TableNames.kt` (−1), `transactions/InsertOrUpdateAutoIsfValuesTransaction.kt` (delete), `persistence/PersistenceLayerImpl.kt`, `persistence/converters/AutoIsfValuesExtension.kt` (delete)
- Modify: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt` (prod anchors: L176/L249 `autoIsfValues = AIV(...)`, L547-548 persist, L911 `getAutoIsfValuesFromTimeToTime` read → replace with `RT.autoIsf` hand-over per source)
- Modify: `workflow/src/commonMain/kotlin/app/aaps/workflow/PrepareGraphDataRunner.kt` (read factors from `loop.lastRun` instead of AIV query), `PrepareGraphDataRunnerTest.kt`
- Modify: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewDataCacheImpl.kt`, `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/graphs/{GraphViewModel,GraphsSection,SecondaryGraphAxes,SecondaryGraphCompose}.kt`, `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/overview/graph/{CalculationResults,GraphConfiguration,OverviewDataCache}.kt`, `ui/src/androidHostTest/kotlin/app/aaps/ui/compose/testing/FakeOverviewDataCache.kt`
- Create: `database/impl/src/androidHostTest/kotlin/app/aaps/database/ApsResultAutoIsfFactorsTest.kt` (from source), `ui/src/androidHostTest/kotlin/app/aaps/ui/compose/overview/graphs/SecondaryGraphScaleHelpersTest.kt`
- Modify: `core/ui/src/androidMain/res/values/strings.xml` (−1 string per source)

- [x] **Step 1:** Read the full source diff to have it locally: `git -C /Users/jetcat/Projects/Dia/AAPS-autoISF show ce33f23eed > /tmp/ce33f23eed.diff` and port file-by-file (new files verbatim; shared files re-implemented on prod's version).
- [x] **Step 2:** Adaptation note — prod's `RT.kt` has fork fields; add `autoIsf` only, don't reorder. Prod's graphs have fork series (CycleDay) — remove only AIV wiring.
- [x] **Step 3:** Migration: bump `DATABASE_VERSION` to 42, add `migration41to42 = object : Migration(41, 42)` executing `DROP TABLE IF EXISTS autoIsfValues`; register it in the migrations list next to `migration40to41`.
- [x] **Step 4:** `rg -n "AutoIsfValues|autoIsfValues|AIV(" --glob '!**/bin/main/**' core database plugins/aps workflow ui` → expected: zero hits (AIV class, DAO, queries gone).
- [x] **Step 5:** Tests: `:database:impl:testAndroidHostTest`, `:workflow:testAndroidHostTest`, `:plugins:aps:testAndroidHostTest --tests '*AutoISF*'`, then schema/migration gate `:app:testFullDebugUnitTest --tests '*Migration*' --tests '*Schema*'`.
- [x] **Step 6:** Commit `feat(autoisf): store AutoISF factors in the APS result, drop the AIV table` with explicit pathspecs.

### Task 2 (P9): graphs gating + iobTH on the IOB graph + legend

Source: blaqone `510a926b16` (gating: show AutoISF series only with AutoISF), `a573457f0f` (iobTH on IOB axis), `67aef75d24` (legend colors: iobTH dashed, light-violet insulin).

**Files:**
- Modify: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/overview/graph/GraphConfiguration.kt`, `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/graphs/{GraphViewModel,GraphsSection}.kt` (+ tests `GraphViewModelTest`, `OverviewViewModelFixture`)
- Modify: the IOB-graph file `a573457f0f` touches (`git -C /Users/jetcat/Projects/Dia/AAPS-autoISF show a573457f0f --stat --format=''` to list; expected under `ui/.../graphs/`)
- Modify: the 2 files of `67aef75d24` (legend)

- [x] **Step 1:** Port the three diffs; gate AutoISF series on the AutoISF plugin being active (prod's plugin-list check, same as source).
- [x] **Step 2:** Tests: `:ui:testAndroidHostTest --tests '*Graph*'`.
- [x] **Step 3:** Commit `feat(graphs): AutoISF series gating, iobTH on the IOB axis with legend`.

### Task 3 (P8): coloured BG dots every minute from UKF smoothed readings

Source: blaqone `fba56c217d` (2 files), `d67243fcc4` (3 files: hold-point shows coloured smoothed value), plus `PrepareGraphDataRunner.graphGlucoseValues` from the net range.

**Files:**
- Modify: `workflow/src/commonMain/kotlin/app/aaps/workflow/PrepareGraphDataRunner.kt` (+`graphGlucoseValues(grid, smoothedReadings)` internal fn — display-only; calc stays on the 5-min grid), `PrepareGraphDataRunnerTest.kt`
- Modify: the graph-draw files of `fba56c217d`/`d67243fccd` (`git show --stat` to list; expected `ui/.../graphs/BgGraph*` + `core/interfaces/.../graph`)

- [x] **Step 1:** Port. Verify the comment claim stays true: autosens/IOB/loop unchanged (`rg -n "smoothedReadings" workflow/src/commonMain` → only graph path).
- [x] **Step 2:** Tests: `:workflow:testAndroidHostTest`, `:ui:testAndroidHostTest --tests '*Graph*'`.
- [x] **Step 3:** Commit `feat(graphs): minute BG dots and hold pill from UKF-smoothed readings (display only)`.

### Task 4 (P5): status line / LoopStatusLine

Source: blaqone `c20c80f5ec` (creates `ui/.../overview/chips/LoopStatusLine.kt` +91, ChipsViewModel +47, OverviewScreen{Split,Stacked,Tablet} +4 each, ui strings +4).

**Files:**
- Create: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/LoopStatusLine.kt`
- Modify: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/ChipsViewModel.kt` (prod has fork `CycleDayChip` in ChipsUiState — add fields only), `OverviewScreenSplit/Stacked/Tablet.kt`, `ui/src/commonMain/kotlin/app/aaps/ui/compose/testing/OverviewViewModelFixture.kt`, `ChipsViewModelTest.kt`, `ui/src/androidMain/res/values/strings.xml` (+4)

- [x] **Step 1:** Port verbatim-new-file + hunks. Last loop run, last SMB, running TBR (data from loop/queue statuses as in source).
- [x] **Step 2:** Tests: `:ui:testAndroidHostTest --tests '*Chips*'`.
- [x] **Step 3:** Commit `feat(overview): status line with last loop run, last SMB and running TBR`.

### Task 5 (P7): BG parabola — smoothed switch, shortest slider, core, pink graph

Source: blaqone `adf066f514` (keys + ParabolaFit tweaks + calc + chips/statusline hooks; ⚠ its stat also touches `LoopStatusLine` — landed after Task 4, port those hunks), `eef8e0a7df` (core `BgParabolaCurve.kt` + graph draw + `PostCalculationRunner.prepareBgParabola` hook). Skip the parabola-comparison experiment commits (`85786547f5`, `4ec4a75b3c`, `584a78fe61`).

**Files:**
- Create: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/BgParabolaCurve.kt`
- Modify: `core/objects/src/commonMain/kotlin/app/aaps/core/objects/aps/ParabolaFit.kt`, `core/keys/.../BooleanKey.kt` (+2 parabola keys per source), `core/keys/.../IntKey.kt` (+1), keys strings XML (+4), `plugins/aps/.../openAPSAutoISF/GlucoseStatusCalculatorAutoIsf.kt` (+44; switch smoothed/raw per keys, shortest-parabola slider), `OpenAPSAutoISFPlugin.kt` (+8: expose curve in `GlucoseStatusAutoIsf`), `OpenAPSAutoISFPluginTest.kt`, `implementation/.../iob/GlucoseStatusTestAutoIsf.kt`
- Modify: `workflow/src/commonMain/kotlin/app/aaps/workflow/PostCalculationRunner.kt` (+`prepareBgParabola`, display-only hook after `preparePredictions`; needs `GlucoseStatusProvider` injected — mirror source's constructor change), `PostCalculationRunnerTest.kt`
- Modify: ui graph draw files of `eef8e0a7df` (19 files +229; `BgParabolaGraphData` in `core/interfaces/.../overview/graph`), `app/src/testFull/resources/prefs-schema.txt` (+2)

- [x] **Step 1:** Port core first (curve + calc + keys), then graph. Verify hook is display-only: `rg -n "prepareBgParabola|bgParabolaCurve" workflow plugins/aps` → no APS-result/constraint writes.
- [x] **Step 2:** Tests: `:core:interfaces` compile+test, `:plugins:aps:testAndroidHostTest --tests '*GlucoseStatus*' --tests '*AutoISF*'`, `:workflow:testAndroidHostTest`.
- [x] **Step 3:** Commit `feat(autoisf): BG parabola on the BG graph with smoothed switch and shortest slider (display only)`.

### Task 6 (P10): AutoISF screen — CGM-correction controls + tab redesign

Source: blaqone `45bc5ddb03` **UI remainder** (its core half is already on prod from phase-1 C2: `BgSlopeOffset.kt`, keys, XdripSourcePlugin; the `OpenAPSAutoISFPlugin.kt` +10 hunk = preference-screen section with the two DoubleKey sliders — check prod's plugin screen section, port if missing), `e6c774c2bd` (OpenAPSViewModel +126/−46: result first and open, inputs closed, full AutoISF glucose; + 1-line `GlucoseStatusCalculatorAutoIsf`), plus screen-infra commits `db122cffa7` ("Say whether a section is open or closed") and `69a26da6fa` (section headers as headings) **only if prod lacks them** (`git -C /Users/jetcat/Projects/Dia/AAPS-autoISF show db122cffa7 --stat` to compare with prod's ui).

**Files:**
- Modify: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt` (pref section, ~+10)
- Modify: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/compose/OpenAPSViewModel.kt` (prod has this file — diff against source's reshape; preserve fork sections: DynamicCR controls, activity-classifier inputs)
- Modify: `plugins/aps/src/commonTest/.../openAPSAutoISF` / `GlucoseStatusCalculatorAutoIsf.kt` (1 line)

- [x] **Step 1:** Verify C2 core present: `rg -n "BgSourceCorrectionSlope|BgSlopeOffset" plugins/aps plugins/source --glob '!**/bin/main/**'` → keys + applier exist.
- [x] **Step 2:** Port the screen reshape carefully — this is the fork's most-customized screen; re-apply any fork-only section the source diff doesn't know about.
- [x] **Step 3:** Tests: `:plugins:aps:testAndroidHostTest --tests '*AutoISF*'`, `:plugins:source:testAndroidHostTest --tests '*BgSlopeOffset*'`.
- [x] **Step 4:** Commit `feat(autoisf): AutoISF screen redesign with CGM-correction controls`.

### Task 7 (P6): AutoISF chip on Overview

Source: blaqone `9f6e81d21d` (full-width chip, opens the screen), `c49fd74e15` (open/close, pinned values), `f01d322744` (2dp gap). Changelog-only `38ba3faf76` skipped.

**Files:** per each commit's `--stat` (expected: `ui/.../overview/chips/*` new `AutoIsfChip.kt`, `ChipsViewModel/ChipsUiState`, `OverviewScreen{Split,Stacked,Tablet}`, `ui strings`, `app/` navigation bits for opening the AutoISF screen).

- [x] **Step 1:** Port in commit order. Chip pins values — check prod's chip pinning precedent (`IobChip`) for the interaction pattern.
- [x] **Step 2:** Tests: `:ui:testAndroidHostTest --tests '*Chip*'`.
- [x] **Step 3:** Commit `feat(overview): AutoISF chip with pinning, opens the AutoISF screen`.

### Task 8 (P11): scene wizard AutoISF section (UI)

Source: blaqone `3e3a0a45ca` — prod already has the core (SceneAction.AutoIsfSettings at `core/data/.../SceneAction.kt:61`, SceneSerializer L134/L162-165, SceneExecutor L181). Port **only the UI files**: `ui/src/commonMain/kotlin/app/aaps/ui/compose/scenes/ActionEditors.kt` (+62 AutoISF editor), `wizard/SceneWizardViewModel.kt` (+23), `wizard/SmbStep.kt` (+32), `wizard/SceneWizardScreen.kt` (+5), `SceneListViewModel.kt` (+4), and the `core/ui` strings additions (+14; check which of those strings prod already has from phase 1).

- [x] **Step 1:** Verify core present (grep above); port UI files only.
- [x] **Step 2:** Tests: `:ui:testAndroidHostTest --tests '*Scene*'`, `:implementation:testAndroidHostTest --tests '*Scene*'`.
- [x] **Step 3:** Commit `feat(scenes): AutoISF settings section in the scene wizard and editors`.

### Task 9 (P12): AutomationStateStore → shared code, fresh reads, stub removal

Source: blaqone `b7a3115ac2` (delete Android service, add shared store) + `5ea9ee4332` (fresh reads + test). Prod layout differs: `plugins/automation-state/src/main/kotlin/app/aaps/plugins/automationstate/services/AutomationStateService.kt` (Android), `compose/{AutomationStateComposeContent,AutomationStateViewModel}.kt`, `AutomationStatePlugin.kt`; stubs `desktop/shell/.../platform/DesktopAutomationInputs.kt` + `ios/shell/.../missing/IosAutomationState.kt`.

**Files:**
- Create/Move: shared `AutomationStateStore.kt` (commonMain of `plugins/automation-state`, adapted from source; prod's module is `plugins.automationstate` package — keep prod's package names)
- Modify: `AutomationStateViewModel.kt` (fresh reads per `5ea9ee4332`), `AutomationStatePlugin.kt` (DI rewiring to the store)
- Delete: `services/AutomationStateService.kt` (after the store covers its reads/writes)
- Review for removal: the desktop/ios stubs — remove only what the store obsoletes; `DesktopAutomationInputs.kt` may serve other inputs (verify usages before deleting)

- [x] **Step 1:** Map prod service usages: `rg -l "AutomationStateService" --glob '!**/bin/main/**'`.
- [x] **Step 2:** Port store + fresh reads; keep Metro bindings registered in the module's `*Bindings.kt`/plugin (check "No Metro binding" crash class — alarm-dismiss lesson).
- [x] **Step 3:** Tests: `:plugins:automation-state` unit tests, then `:app:compileFullDebugKotlin` (desktop/ios source sets compile).
- [x] **Step 4:** Commit `refactor(automation): shared AutomationStateStore with fresh reads, drop the Android service`.

### Task 10 (P13): logs → Documents/aapsLogs with hourly zip

Source: blaqone `bd969ea98d` (1 file, +7/−12).

- [x] **Step 1:** Locate prod's log-file setup (the source file's counterpart; `git -C /Users/jetcat/Projects/Dia/AAPS-autoISF show bd969ea98d` names it), port the path/zip change.
- [x] **Step 2:** Compile `:app:compileFullDebugKotlin` (no dedicated suite); commit `feat(logging): write logs to Documents/aapsLogs with an hourly zip`.

### Task 11 (P3): newest-BG everywhere ⚠ (wizard BG choice is dosage-adjacent)

Source (in order): `b2e91494c5` (`statusDataHead` perf + `AutosensDataStore.newest*` accessors), `7e47db5e91` (Overview cache, LastBgDataImpl, TrendCalculatorImpl + tests), `9c46c42981` (wizard VM newest BG — 2 files, ⚠ field-test item), `38b2bd6d23` (wear urgent notifications with sound, 11 files), `d845b8e5e7` (notification/wear/SMS/Tizen show newest reading, 6 files).

**Files:** per each diff (`implementation/overview/LastBgDataImpl.kt`, `implementation/utils/TrendCalculatorImpl.kt`, `core/interfaces/aps/AutosensDataStore.kt`, `implementation/data/AutosensDataStoreObject.kt`, `ui/.../OverviewDataCacheImpl.kt`, `ui/.../wizardDialog/WizardDialogViewModel.kt`, `core/interfaces/rx/weardata/EventData.kt`, `implementation/.../notifications/CommonNotificationManager.kt`, `wear/.../alarm/PhoneAlarmWatch.kt`, `plugins/sync/.../{tizen,smsCommunicator,wear/wearintegration}` counterparts of `d845b8e5e7`).

- [x] **Step 1:** Port in the order above (accessors first). The wizard change: verify with `:ui` wizard tests and flag ⚠ in the commit body: `bolus wizard now uses the newest BG reading instead of the 5-minute grid`.
- [x] **Step 2:** Tests: `:implementation:testAndroidHostTest --tests '*LastBg*' --tests '*Trend*'`, `:ui:testAndroidHostTest --tests '*Wizard*'`, `:plugins:sync` wear/tizen/sms tests, `:wear` tests.
- [x] **Step 3:** Commit per sub-feature (5 commits, one per source commit intent).

### Task 12 (P4): steps from a watch + windows + TriggerStepsCount ⚠ (activity input)

Source: blaqone `1b4b5aa573` **pre-removal form** (integrates WITH the classifier we keep), `681b5e5225` (windows schema), `TriggerStepsCount` from blaqone's current tree (origin commit `a3f532f103`, ancient — take the tree state: `plugins/automation/.../triggers/TriggerStepsCount.kt` + editor/factory + strings + test from `origin/aaps4-autoisf`).

**Files:**
- Create: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/ActivitySteps.kt` (+`ActivityStepsTest.kt` verbatim)
- Modify: `plugins/aps/.../openAPSAutoISF/OpenAPSAutoISFPlugin.kt` (source's +98/−39 **pre-removal** version: `monitorSteps()`/`chooseSteps()`/`watchSteps()` feeding BOTH the step-monitor and the classifier's `recentSteps15Minutes` — deviate from the final tree which assumes no classifier), `core/keys/.../IntKey.kt` (+`ActivityMonitorStepSource` +18 lines per source), keys strings (+5), `app/src/testFull/resources/prefs-schema.txt` (+3)
- Modify: `plugins/sync/.../garmin/{GarminPlugin,LoopHub,LoopHubImpl}.kt` + `garmin/keys/{GarminIntNonKey,GarminLongNonKey}.kt` + `GarminDayTotalStepsTest.kt` (watch steps over the garmin hub)
- Modify: wear side (`wear/src/main/kotlin/app/aaps/wear/wearStepCount/StepCountListener.kt` counterpart commit in the net range — locate by `git -C /Users/jetcat/Projects/Dia/AAPS-autoISF log origin/aaps4-autoisf -- wear/src/main/kotlin/app/aaps/wear/wearStepCount`), tizen steps sender (net-range `plugins/sync/tizen` hunk), windows schema `681b5e5225` (steps rows carry all windows; 10/15-min are sums)
- Create: `plugins/automation/.../triggers/TriggerStepsCount.kt` + its compose editor + factory registration + automation strings + test

- [x] **Step 1:** Port ActivitySteps + keys + plugin integration in the pre-removal shape; classifier block (`useActivityClassifier...`) must stay byte-identical apart from its steps source.
- [x] **Step 2:** Port garmin/wear/tizen senders, windows schema, TriggerStepsCount + editor.
- [x] **Step 3:** Tests: `:plugins:aps:testAndroidHostTest --tests '*Activity*' --tests '*AutoISF*'`, `:plugins:sync` garmin/tizen tests, `:wear` tests, `:plugins:automation` tests.
- [x] **Step 4:** Commit per sub-feature (3 commits: activity source, senders+windows, steps trigger). Commit bodies carry ⚠: `activity monitor can now draw steps from the watch; step source selectable phone/watch/auto`.

### Task 13 (P2): loop interval 1–10 + interval 1 = run on every new reading ⚠ dosage

Source: blaqone `56d1f9b8b3` (IntKey +10, strings +2, prefs-schema +1, `OpenAPSSMBPlugin` +1, `OpenAPSAutoISFPlugin` +1, `PostCalculationRunner` 18 lines, runner tests) + `d6c5dfad72` (runner 19 lines + tests). blaqone's runner differs from prod's post-merge runner — **intent-port onto prod's cadence machinery**.

**Notes (Step 1 sketch, 2026-11-17):** Prod's `PostCalculationRunner.isLoopRunDue` is byte-equivalent to blaqone's pre-`56d1f9b8b3` state, and prod's test file differs from blaqone's pre-state by exactly one constructor arg (`sceneExpiryCheck, mock()`). So: (1) runner — replace its doc + `isLoopRunDue` with blaqone's post-`d6c5dfad72` final form verbatim; (2) test — take blaqone's current tree file and re-apply the one prod constructor arg; (3) IntKey + strings + schema + 1-line plugin exposures — verbatim ports (IntKey entry placed next to prod's `ApsMaxSmbFrequency`). The LoopPlugin:954 `SmbIntervalGate.tooSoon` gate and both basals' `SmbIntervalGate` sites are SMB-delivery safety, not loop cadence — blaqone did not touch them, the SMB interval stays unchanged → no port there. The plan's earlier note that blaqone's runner-side cadence "has no prod counterpart" is stale: prod's runner carries the same cadence machinery since the Oct-1 min(SMBInterval,5) merge.

**Files:**
- Modify: `core/keys/.../IntKey.kt` (loop-interval key per source), keys strings (+2), `app/src/testFull/resources/prefs-schema.txt` (+1)
- Modify: `plugins/aps/.../openAPSSMB/OpenAPSSMBPlugin.kt`, `.../openAPSAutoISF/OpenAPSAutoISFPlugin.kt` (+1 each: interval exposure)
- Modify: prod's cadence sites (located 2026-11-13): `IntKey.ApsMaxSmbFrequency` is prod's SMB-minutes key; the gate lives at `plugins/aps/.../loop/LoopPlugin.kt:954` (`SmbIntervalGate.tooSoon(lastBolusTime, ApsMaxSmbFrequency, now)`, invoke gate) and inside the basals at `DetermineBasalSMB.kt:1226` / `DetermineBasalAutoISF.kt:1213`; both plugins expose `SMBInterval = preferences.get(IntKey.ApsMaxSmbFrequency)` at `OpenAPSSMBPlugin.kt:557/784` and `OpenAPSAutoISFPlugin.kt:419/1142`. Port `56d1f9b8b3`+`d6c5dfad72` semantics onto these sites: new loop-interval IntKey (1..10, default upstream value), gate allows a run when a NEW reading arrived since the last loop for interval=1, 6-s tolerance kept; blaqone's runner-side cadence has no prod counterpart — the LoopPlugin gate IS the site
- Modify: `workflow/.../PostCalculationRunnerTest.kt` (source's rewritten tests, adapted to prod's runner shape)

- [x] **Step 1:** Read both source diffs + prod's cadence site; write the adaptation sketch in the task notes before editing (one paragraph: which prod file gets which rule).
- [x] **Step 2:** Implement + port tests. Reconcile with our min(SMBInterval,5) rule and #5148-B: the new interval preference extends, not replaces, them; interval>5 must keep existing behavior identical.
- [x] **Step 3:** Tests: `:workflow:testAndroidHostTest`, `:plugins:aps:testAndroidHostTest --tests '*SMB*' --tests '*AutoISF*'`.
- [x] **Step 4:** Commit `feat(loop): loop interval setting 1-10 min; interval 1 runs on every new reading ⚠ dosage-affecting`.

### Task 14: Final verification

- [x] Full compile + battery: `:app:compileFullDebugKotlin` then `:app:testFullDebugUnitTest` (green required).
- [x] Exclusion audit: `git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 diff 5efdda627f..HEAD --stat | grep -iE "apex|lumipod|medtrum|period|DynamicCR"` → expected: empty.
- [x] Wiring audit: classifier block, SmbIntervalGate, DynamicCR hunks present (greps from Review Focus).
- [x] prefs-schema test green; strings build (generated objects compile).
- [x] Report to user: per-feature landed list + ⚠ items for field test (P2 loop interval, P3 wizard BG, P4 activity source); release APK via disposable worktree only after user confirms.
