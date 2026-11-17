# blaqone/AAPS-autoISF phase-2 port design (UI/display + deferred core)

**Status:** scope approved by user (chat, 2026-11-13); awaiting approval of decisions below.
Predecessor: `2026-11-10-blaqone-autoisf-core-port-design.md` (phase 1, done).

## Goal

Port to prod `4.0-apex-integration` (worktree `../AndroidAPS-merge8`, base tip `5efdda627f`,
incl. the Nov-13 upstream dev merge) the display/UI features of blaqone's AAPS 4 AutoISF build:
the deferred phase-2 list of the Nov-10 spec **plus** blaqone's new commits
`a7ac644544..570c2cc1a9` (45 commits, Nov 10-12). Direct per-feature commits, explicit pathspecs.

## Decisions already made (user, 2026-11-13)

- **Activity classifier stays.** blaqone removed it (`74fe361405`, `3d8d930930`); we keep prod's
  `ActivityClassifier`/`ActivityClass` + `smbCapFactor` + `useActivityTargetOffset` unchanged.
  Their classifier-improvement commits (`cda29fc318`, `418e293ee8`) are skipped too.
- **DB-repair commit skipped** (`e6c5e96fcc`): prod's own chain already handles the v32
  carbInsulin case (DatabaseMigrations.kt ~L379) and prod+oldstable `Action` enums both know the
  `AUTOISF_*` names, so their crash scenario cannot occur here. Optional take: lenient
  `toAction → UNKNOWN` converter (1 line, forward-hardening).
- **blaqone docs/README/changelog ×9 skipped** (their repo docs).

## Sources

- blaqone clone `/Users/jetcat/Projects/Dia/AAPS-autoISF` (remote `origin` = blaqone/AAPS-autoISF,
  branch `aaps4-autoisf`, new tip `570c2cc1a9`).
- Tobi 3.2.1 reference `../AndroidAPS-autoisf` @ `2d08884674` where a feature predates blaqone.
- Prod already received the Nov-11 phase-1 core + today's upstream dev merge (Milos'
  `SmbIntervalGate` rule is on prod: LoopPlugin, DetermineBasal{SMB,AutoISF} reference it).
- User-authored commits on blaqone-main (`4118fb85ec` cadence port, `de565d9a97` UKF dense gate)
  are blaqone-side ports of work prod already has (UKF cadence gate confirmed present in prod's
  UnscentedKalmanFilterPlugin.kt ~L1466-1473) — nothing to bring back from them.

## Features (port order)

| # | Feature | Source (blaqone main unless noted) | Prod state / notes |
|---|---|---|---|
| P1 | **AIV storage → factors in APS result**; drop own table | `ce33f23eed` (34 files, +271/−3872): deletes AIV.kt model + table plumbing, adds `core/interfaces/aps/AutoIsfFactors.kt` + `RT.autoIsf`, graphs/runner read loop result | prod keeps an `AutoIsfValues` table (AppDatabase/Daos/PersistenceLayer) written by OpenAPSAutoISFPlugin + PrepareGraphDataRunner. Needs DB migration (drop table) + unwire. **Prereq for P9/P10 values line** |
| P2 | **Loop interval 1–10 setting; interval 1 = run on every new reading** | `56d1f9b8b3` (8 files), `d6c5dfad72` (PostCalculationRunner +2 tests) | intent-port onto prod's cadence: `SmbIntervalGate` (Milos, on prod) + our min(SMBInterval,5) rule + #5148-B. ⚠ dosage-affecting: faster loops |
| P3 | **Newest-BG everywhere** | `7e47db5e91` (Overview cache, LastBgData, TrendCalculator + tests), `9c46c42981` (bolus wizard VM, 2 files ⚠ wizard BG choice), `d845b8e5e7` (notification/wear/SMS/Tizen, 6 files), `38b2bd6d23` (wear urgent notif, olorinmaia), `b2e91494c5` (`statusDataHead`, perf) | none on prod |
| P4 | **Steps: watch source (Wear/Garmin/Tizen), windows schema, phone/watch/auto setting, `TriggerStepsCount`** | `1b4b5aa573` (12 files, in its **pre-removal** form — integrates WITH classifier), `681b5e5225` (windows), TriggerStepsCount from blaqone tree (`a3f532f103` origin; take current tree state) | adapt to prod plugin that KEEPS the classifier: `ActivityMonitorStepSource` key + `chooseSteps()` feed both step-monitor and classifier steps15m. ⚠ activity ratio input changes |
| P5 | **Status line / LoopStatusLine** | `c20c80f5ec` (9 files, +166: `LoopStatusLine.kt`, ChipsViewModel) | display only |
| P6 | **AutoISF chip on Overview** | `9f6e81d21d` (full width, opens screen), `c49fd74e15` (open/close, pinned values), `f01d322744` (2dp gap), `38ba3faf76` (spacing) | depends on P10 screen |
| P7 | **BG parabola**: smoothed switch + shortest slider + core + pink graph | `adf066f514` (switch/slider, 18-delta), `eef8e0a7df` (`BgParabolaCurve.kt` core, graph draw, PostCalculationRunner hook). Comparison-graph commits `85786547f5`/`4ec4a75b3c`/`584a78fe61` skipped (experimental, removed by blaqone themselves) | display only; uses UKF smoothed readings (prod has UKF) |
| P8 | **Coloured BG dots every minute (UKF)** | `fba56c217d`, `d67243fcc4`, `PrepareGraphDataRunner.graphGlucoseValues` (display-only; calc stays on 5-min grid — verified) | none |
| P9 | **Graphs gating + iobTH IOB legend + AutoISF values line** | `510a926b16`, `a573457f0f`, `67aef75d24` | data source switch done in P1 |
| P10 | **AutoISF screen: CGM-correction controls + tab redesign** | UI half of `45bc5ddb03` (controls for `BgSourceCorrectionSlope/Offset`, core already on prod from C2), `e6c774c2bd` (result-first, inputs closed), `db122cffa7` + `69a26da6fa` (section open/closed + heading a11y, if prod lacks them) | prod has OpenAPSScreen/ViewModel/ComposeContent; blaqone's screen evolved separately — diff first |
| P11 | **Scene wizard AutoISF section** | UI part of `3e3a0a45ca` (phase 1 took serialized action + revert logic only) | scenes editor on prod |
| P12 | **AutomationStateStore → shared code, fresh reads, stub removal** | `b7a3115ac2` (delete Android service, shared store), `5ea9ee4332` (fresh reads + test) | prod layout differs (`plugins/automation-state` module, `AutomationStateService.kt`, desktop/ios stubs `DesktopAutomationInputs.kt`/`IosAutomationState.kt`) — intent-port, then remove stubs |
| P13 | **Logs → Documents/aapsLogs with hourly zip** | `bd969ea98d` (7+/12−) | tiny; check prod logging paths first |

## Open decisions — RESOLVED (user, 2026-11-13, "минимум расхождения с апстримом")

1. **AIV table — DROP** with a forward migration, following blaqone (removes an existing
   divergence class; upstream has no such table).
2. **Version check — keep as upstream** (`a30cc3fd1d` skipped; AppExpiration→MaxIOB=0 stays).
3. **Lenient `Action→UNKNOWN` converter — NOT taken** (diff in an upstream file for a scenario
   that cannot occur here).

### Minimal-divergence port style (binding for the plan)

- Merge-tax = shared-with-upstream files touched × hunk depth × behavioral coupling.
  `openAPSAutoISF/*` files are fork-only and free; `workflow/*`, database, `OverviewDataCache`,
  chips/graphs, automation, wizard are the expensive surface.
- **New file + small hook** preferred (`LoopStatusLine.kt`, `BgParabolaCurve.kt`,
  `TriggerStepsCount.kt`, `AutoIsfFactors.kt` are new files); hooks in shared runners stay 2-5
  lines on stable anchors.
- Small clean hunks over preference-gates for display-level changes; gates only for
  dosage-affecting behavior upstream would not take.
- Generic upstream-looking fixes (newest-BG pieces, steps windows) are candidates for upstream
  issues/PRs (user files PRs from pr-fork; upstream forbids AI PRs — issues only from assistant).
- Frequent small upstream dev-merges; regression-review wiring check after each.

## Constraints (inherited from phase 1)

- Preserve CRLF; explicit imports; English-only strings; no concatenation; strings objects are
  GENERATED from `src/androidMain/res/values/strings.xml` — edit XML only.
- New persisted keys get new names; never rename meaning in place. Keys added here:
  `IntKey.ActivityMonitorStepSource` (P4), loop-interval key(s) (P2 — check blaqone's exact key),
  parabola keys (P7). Update `prefs-schema` test resource if prod has one.
- `NoiseAdaptiveKalmanSmoothingPlugin.kt` + test (merge8 WIP) remain off-limits.
- Every commit uses an explicit pathspec. After each feature: touched module's test suite
  (`:<module>:testAndroidHostTest`, `:app:testFullDebugUnitTest` for the app battery).
- No actuator commands; ⚠ items (P2 loop cadence, P3 wizard BG, P4 activity input) get an explicit
  field-test callout in the final report. Nothing is "complete" without user confirmation.
- Upstream dev merge of Nov 13 (`5efdda627f`) is the base; if another upstream merge happens
  mid-port, re-verify the ported files (lost-wiring check).

## Test plan (per feature)

| Feature | Suite |
|---|---|
| P1 | `:database:impl` tests, `:workflow` androidHostTest (PrepareGraphDataRunner), `:core:interfaces` compile, schema/migration test in `:app:testFullDebugUnitTest` |
| P2 | `:workflow` androidHostTest (PostCalculationRunnerTest), `:plugins:aps` AutoISF/SMB tests |
| P3 | `:implementation` tests (LastBgData, TrendCalculator), `:ui` androidHostTest (wizard VM), `:plugins:sync` (wear/tizen/sms) tests |
| P4 | `:plugins:aps` (StepService/classifier tests), `:plugins:automation` tests, `:plugins:sync` garmin/wear tests, `:wear` tests |
| P5/P6/P8/P9/P10 | `:ui` androidHostTest (chips/graphs), `:workflow` tests |
| P7 | `:core:interfaces` (BgParabolaCurveTest), `:plugins:aps` (GlucoseStatusCalculatorAutoIsf), `:workflow` |
| P11 | `:plugins:automation` or scenes module tests |
| P12 | `:plugins:automation-state` tests |
| Final | full `:app:compileFullDebugKotlin` + `:app:testFullDebugUnitTest` + exclusion audit (no Apex/DynamicCR/period-calendar hunks leaked) + release APK via disposable worktree |
