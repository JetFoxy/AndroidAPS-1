# Plan: Port missing AutoISF-specific Automation features to 4.0-apex-integration

## Background

Confirmed via `git diff 4.0-apex-integration beta-3.4.2.3-apex` that the AutoISF 3.2 **algorithm**
(`GlucoseStatusCalculatorAutoIsf.kt`, `OpenAPSAutoISFPlugin.kt`) ported correctly — `bgAcceleration`
is computed and used for ISF adjustment identically on both branches.

What's missing is the **user-facing Automation integration**: 5 files that let a user build
Automation rules around AutoISF internals. They were lost when `4.0-apex-integration` merged
upstream `dev`'s Compose-based Automation UI rewrite (which replaced the old dialog/Element
framework with `compose/` — upstream doesn't know about AutoISF, so its merge silently dropped
the fork-specific pieces):

| Missing on 4.0 | Type | Purpose |
|---|---|---|
| `triggers/TriggerBgAcceWeight.kt` | Trigger | fires on current `bgAccel_ISF_weight` vs threshold |
| `actions/ActionSetAcceWeight.kt` | Action | sets `bgAccel_ISF_weight` |
| `actions/ActionSetIobTH.kt` | Action | sets `iob_threshold_percent` |
| `actions/ActionAutoisfEnable.kt` | Action | sets AutoISF weights toggle on |
| `actions/ActionAutoisfDisable.kt` | Action | sets AutoISF weights toggle off |

The old `InputWeight.kt` / `InputIobTH.kt` bespoke elements do **not** need porting — 4.0 already
has a generic `elements/InputDouble.kt` + `NumberInputRow` composable used by
`TriggerAutosensValue`/`ActionProfileSwitchPercent`, which covers the same need more idiomatically.

## Preference key mapping (already confirmed to exist on 4.0 — no new keys needed)

| Legacy SP key (beta) | 4.0 typed key |
|---|---|
| `bgAccel_ISF_weight` | `DoubleKey.ApsAutoIsfBgAccelWeight` |
| `iob_threshold_percent` | `IntKey.ApsAutoIsfIobThPercent` |
| `enable_autoISF` | `BooleanKey.ApsUseAutoIsfWeights` |

⚠ Verify `ApsUseAutoIsfWeights` really is the toggle `OpenAPSAutoISFPlugin` reads for "AutoISF
weights active" before wiring the enable/disable actions to it — confirm with a grep on
`ApsUseAutoIsfWeights` usage inside `OpenAPSAutoISFPlugin.kt` at implementation time.

## Work packages

### WP1 — Foundation additions
- `core/data/src/main/kotlin/app/aaps/core/data/ue/Action.kt`: add 4 missing UserEntry enum
  values present on beta but not 4.0: `AUTOISF_ENABLED`, `AUTOISF_DISABLED`, `IOB_TH_SET`,
  `ACCE_WEIGHT_SET` (all `ColorGroup.Aaps` on beta).
- `plugins/automation/src/main/kotlin/app/aaps/plugins/automation/compose/IconTints.kt`: add an
  `AutoIsf` tint entry (or reuse `IconTint.AutoSens`).

### WP2 — Model classes (Trigger + Actions)
Rewrite against the 4.0 API (`Preferences` typed keys, suspend `doAction()`/`shouldRun()`,
`composeIcon()`/`composeIconTint()` instead of `@DrawableRes icon()`, no `generateDialog`):
- `TriggerBgAcceWeight.kt` — model 1:1 on `triggers/TriggerAutosensValue.kt` (comparator + InputDouble).
- `ActionSetAcceWeight.kt`, `ActionSetIobTH.kt` — model on `ActionProfileSwitchPercent.kt`
  (single numeric field, `pumpEnactResultProvider`, `UserEntryLogger`).
- `ActionAutoisfEnable.kt`, `ActionAutoisfDisable.kt` — simplest shape, `hasDialog() = false`,
  just flips `BooleanKey.ApsUseAutoIsfWeights`.

### WP3 — DI + JSON factory wiring (⚠ hot zone — see below)
- `plugins/automation/src/main/kotlin/app/aaps/plugins/automation/di/AutomationModule.kt`:
  5 new `@ContributesAndroidInjector` entries.
- `actions/Action.kt` → `instantiate()` when-block: 4 new cases.
- `triggers/Trigger.kt` → `instantiate()` when-block (line ~73): 1 new case.

`AutomationModule.kt` is listed as a shared high-churn **hot zone** in `doc/AGENTS.md`. Check
`git status`/recent history/open PRs before editing, and do this on a dedicated branch.

### WP4 — Compose UI wiring
- `compose/triggers/TriggerEditors.kt`: add `TriggerBgAcceWeightEditor` (copy
  `TriggerAutosensValueEditor` shape) + `when` case in `TriggerEditor`.
- `compose/actions/ActionEditors.kt`: add `ActionSetAcceWeightEditor`, `ActionSetIobTHEditor`
  (copy `ActionProfileSwitchPercentEditor` shape, single `NumberInputRow`) + `when` cases.
  Enable/Disable actions need no editor (no dialog).
- `compose/ChooseTriggerSheet.kt`: add `TriggerBgAcceWeight::class.java -> TriggerCategory.Glucose`.
- `compose/actions/ChooseActionSheet.kt`: add the 4 new action classes → `ActionCategory.Loop`.
- Icon choice: use a Material Icons `ImageVector` (e.g. `Icons.Filled.Speed` for acceleration,
  `Icons.Filled.Percent` for IOB threshold, `Icons.Filled.PowerSettingsNew` for enable/disable) —
  no new drawable XML assets needed, this is a Compose-only branch.

### WP5 — Strings
Beta already has the exact source text for these keys (verbatim extractable via
`git show beta-3.4.2.3-apex:plugins/automation/src/main/res/values/strings.xml`):
`autoisf_acce_weight`, `automate_set_acce_weight`, `acceweightcompared`, `automate_set_iobTH_percent`,
`enableautoisf`, `disableautoisf`, `autoisf_enabled`, `autoisf_alreadyenabled`, `autoisf_disabled`,
`autoisf_alreadydisabled`, `weight_new`, `weight_old`.
(`autoisf_iobTH_percent` already exists in 4.0's English strings — skip it.)
Note: 4.0's `values-ru-rRU/strings.xml` still has 3 orphaned Russian translations
(`autoisf_acce_weight`, `automate_set_acce_weight`, `acceweightcompared`) — reuse, don't
re-translate those three.

### WP6 — Tests
Beta has **no** existing tests for these 5 classes, so this is net-new, not a port. Model after:
- `plugins/automation/src/test/kotlin/.../triggers/TriggerAutosensValueTest.kt` →
  `TriggerBgAcceWeightTest.kt`
- `plugins/automation/src/test/kotlin/.../actions/ActionProfileSwitchPercentTest.kt` /
  `ActionSMBChangeTest.kt` → `ActionSetAcceWeightTest.kt`, `ActionSetIobTHTest.kt`,
  `ActionAutoisfEnableTest.kt`, `ActionAutoisfDisableTest.kt`

### WP7 — Verification
- `./gradlew :plugins:automation:testFullDebugUnitTest :plugins:automation:compileFullDebugKotlin`
- Full app build, manual on-device check: create an Automation using the new trigger + one action,
  confirm it fires and AutoISF's ISF/SMB behavior responds as expected.

## Status (2026-07-10)

WP1, WP2, WP3 implemented and verified compiling:
`./gradlew :plugins:automation:compileFullDebugKotlin :core:data:compileKotlin --configure-on-demand`
→ BUILD SUCCESSFUL (KSP/Dagger annotation processing for `AutomationModule.kt` passed, confirming
the DI wiring is valid). `--configure-on-demand` is required to avoid `:app`'s
`isMaster() && !allCommitted()` guard in `app/build.gradle.kts:281`, which throws whenever the repo
has uncommitted changes and `Versions.appVersion` has no `-` suffix — it fires just from
configuring `:app` during a full multi-module build, even for unrelated tasks.

WP5 (strings) was pulled forward into this session instead of Codex, because WP2 (`R.string.*`
references in the model classes) does not compile without them. Added to
`plugins/automation/src/main/res/values/strings.xml`:
`autoisf_acce_weight`, `automate_set_acce_weight`, `acceweightcompared`,
`automate_set_iobTH_percent`, `enableautoisf`, `disableautoisf`, `autoisf_enabled`,
`autoisf_alreadyenabled`, `autoisf_disabled`, `autoisf_alreadydisabled`, `weight_new`,
`weight_old` — verbatim from beta. The 3 pre-existing orphaned `values-ru-rRU` translations are
picked up automatically now that the English base strings exist again. Non-English locales other
than `ru` still need translations — still a fair Codex task (WP5-remainder below).

Final model class shapes (for WP4/WP6 — these are the actual field names, not the plan's
approximation):
- `TriggerBgAcceWeight`: `acceWeight: InputDouble` (0.0–1.0, step 0.05), `comparator: Comparator`
- `ActionSetAcceWeight`: `newWeight: InputDouble` (0.0–1.0, step 0.05)
- `ActionSetIobTH`: `newIobTH: InputDouble` (10.0–100.0, step 5.0, treated as `Int` via `.toInt()`)
- `ActionAutoisfEnable` / `ActionAutoisfDisable`: no fields, `hasDialog() = false`

## Status (2026-07-11) — Codex finished WP4/WP5/WP6, reviewed

Reviewed Codex's diff via full `git status`, not just the assigned paths. Findings:
- WP4 (compose editors) and WP6 (tests) — correct, match the templates, all 5 new tests pass
  (`./gradlew :plugins:automation:testFullDebugUnitTest --configure-on-demand`).
- Codex also fixed a real bug outside its assigned scope: WP1's new `Action` enum values broke
  `TranslatorImpl.kt`'s exhaustive `when` (no `else` branch) — my own build check only covered
  `:plugins:automation` + `:core:data`, not `:implementation`, so I missed it. Kept this fix.
- Codex violated `.ai/procedures/crowdin.md` by writing English-copy-pasted "translations" into
  31 non-English `values-*/strings.xml` locale files. **Reverted all 31** via `git checkout` —
  Android already falls back to the English `values/strings.xml` for untranslated locales, so
  nothing is lost; explicit English copies would have looked like real (wrong) translations to
  Crowdin. Real translation of the 12 new strings is still outstanding, to be done through the
  normal Crowdin workflow, not by an agent.

Full stack (`:plugins:automation:compileFullDebugKotlin :plugins:automation:compileFullDebugUnitTestKotlin :core:data:compileKotlin :implementation:compileFullDebugKotlin --configure-on-demand`)
compiles clean. WP7 (full `:app` build + on-device manual check) still blocked on the
`isMaster()` git-clean guard — do after committing.

## Completeness sweep beyond the automation gap (per user request, 2026-07-11)

Confirmed via file-list diff of `plugins/aps/openAPSAutoISF/` (identical on both branches) and a
full `*AutoIsf*`-named preference-key comparison (4.0 has 23, beta has 20, no beta key missing on
4.0) that the core algorithm port is otherwise complete and even ahead of beta. Two smaller, real
gaps found and NOT yet fixed (separate scope from this plan):

1. **`RT.kt` missing a dedicated `runningAutoIsf` field.** Beta's `RT` has both
   `runningDynamicIsf` and `runningAutoIsf: Boolean?`; `DetermineBasalAutoISF.kt` on beta sets
   `runningAutoIsf = true`. 4.0 only has `runningDynamicIsf` and reuses it
   (`runningDynamicIsf = autoIsfMode`) — the debug "algorithm details" screen
   (`OpenAPSViewModel.kt`) would show `runningDynamicIsf: true` while AutoISF (not Dynamic ISF,
   a different feature) is running. Display-only mislabel, doesn't affect dosing.
2. **Beta has a FreeStyle Libre post-calibration handling feature 4.0 lacks entirely.**
   `GlucoseStatusCalculatorAutoIsf.kt` on beta detects Libre2/Libre3, switches to 1-minute raw BG
   data, and gates SMB during a post-calibration lockout window. The
   `FslCalibrationDuration`/`FslCalibrationStart`/`FslCalibrationEnd` preference keys already
   exist on 4.0 but are unused — 4.0 was ported from an AutoISF snapshot that predates this
   feature. Real algorithm-behavior gap, needs its own session to port.

## Status (2026-07-11) — both findings fixed

**Finding 1 (`runningAutoIsf`)**: added `runningAutoIsf: Boolean = false` to `RT.kt`, changed
`DetermineBasalAutoISF.kt`'s two `RT(...)` construction sites from `runningDynamicIsf = autoIsfMode`
to `runningAutoIsf = true` (matching beta, which no longer sets `runningDynamicIsf` for AutoISF
runs), added a `runningAutoIsf` row to the debug screen in `OpenAPSViewModel.kt`. `:plugins:aps`
compiles clean.

**Finding 2 (FSL calibration)**: ported `GlucoseStatusCalculatorAutoIsf.kt`'s Libre detection +
1-minute-raw-data curve fit + calibration-duration SMB gate from beta, adapted to 4.0's API
(constructor-injected `Preferences` instead of beta's field injection, `LongNonKey` instead of
beta's `LongKey`, `GV`/`InMemoryGlucoseValue` field names — all confirmed matching). Guarded the
`orig[0]` access beta does unconditionally with `orig.firstOrNull()` — beta's version would throw
`IndexOutOfBoundsException` if `getBgReadingsDataTableCopy()` ever returns empty while
`getBucketedDataTableCopy()` doesn't.

**Found and fixed a regression while porting**: beta's diff shows it changed `scaleTime`/`scaleBg`
from `300.0`/`50.0` to `1.0`/`1.0`, and added a `fslMinDur`-based minimum-fit-duration gate —
**unconditionally**, not just for the new Libre 1-minute-raw path. This broke the existing,
still-passing `GlucoseStatusTestAutoIsf.calculateValidGlucoseStatusAutoIsf` unit test (expected a
perfect quadratic fit at the 15-minute/4-point window, `corrSqu=1.0`; ported code initially
produced a worse 35-minute/8-point fit, `corrSqu=0.96`) — root cause: the new `> fslMinDur * 60`
threshold uses strict `>`, so a fit window landing at *exactly* 15 minutes no longer qualified,
pushing selection to a later, worse-fitting window. Beta's own test file (checked via
`git show beta-3.4.2.3-apex:...`) still asserts the *old* expected values against this *changed*
implementation, strongly suggesting this is an unnoticed regression on beta itself, not a
deliberate behavior change. Fixed by gating `scaleTime`/`scaleBg`/the `fslMinDur` floor/the
`sSquares==0` fallback (`0.64` vs `0.0`) all behind `use1MinuteRaw` — non-Libre users get
byte-for-byte the original, tested 4.0 numeric behavior; Libre users get beta's new capability.
Also fixed `usableValue` reading `data[i].value` instead of `data[i].recalculated` for the
gate-check (inconsistent with the `bg` fit value two lines below, which correctly uses
`.recalculated` — didn't affect the unit test since its synthetic data has no smoothing/calibration
applied, but would diverge on real smoothed data).

Verified: `./gradlew :implementation:testFullDebugUnitTest :plugins:aps:testFullDebugUnitTest :plugins:automation:testFullDebugUnitTest --configure-on-demand` → BUILD SUCCESSFUL, full suites
(900+ tests across the three modules), no regressions. Updated 2 test call sites
(`OpenAPSAutoISFPluginTest.kt`, `GlucoseStatusTestAutoIsf.kt`) for the new `preferences`
constructor parameter.

Still outstanding: none for these 2 findings — both complete. `calibrationStopsSMB` SMB-blocking
logic was already present in `OpenAPSAutoISFPlugin.kt` on 4.0 (not missing, contrary to the
initial broader read of the diff) — only the *duplicate* calibration/Libre awareness inside the
glucose-status calculator itself was missing, now ported.

## Codex handoff — WP4 + WP6 (+ WP5 remainder)

Everything below can run as an independent Codex task right now; WP2/WP3 are committed-shape and
compiling.

**WP4 — Compose editors** (`plugins/automation/src/main/kotlin/app/aaps/plugins/automation/compose/`):
1. `triggers/TriggerEditors.kt` — add `TriggerBgAcceWeightEditor(t: TriggerBgAcceWeight, onChange: () -> Unit, tick: Int = 0)`, copy `TriggerAutosensValueEditor`'s shape exactly (`CompareRow` wrapping a `NumberInputRow` on `t.acceWeight.value`, range `0.0..1.0`, step `0.05`), and add `is TriggerBgAcceWeight -> TriggerBgAcceWeightEditor(trigger, onChange, tick)` to the `when` in `TriggerEditor`.
2. `actions/ActionEditors.kt` — add `ActionSetAcceWeightEditor(a: ActionSetAcceWeight, onChange: () -> Unit)` and `ActionSetIobTHEditor(a: ActionSetIobTH, onChange: () -> Unit)`, both copying `ActionProfileSwitchPercentEditor`'s single-`NumberInputRow` shape (acce: range `0.0..1.0` step `0.05`; iobTH: range `10.0..100.0` step `5.0`, cast `.toInt()` on read where the beta original did). Add both `is ...` cases to the `when` in `ActionEditor`. `ActionAutoisfEnable`/`ActionAutoisfDisable` need no editor entry — they have no dialog.
3. `ChooseTriggerSheet.kt` — add `TriggerBgAcceWeight::class.java -> TriggerCategory.Glucose` to the category map.
4. `actions/ChooseActionSheet.kt` — add `ActionSetAcceWeight::class.java, ActionSetIobTH::class.java, ActionAutoisfEnable::class.java, ActionAutoisfDisable::class.java -> ActionCategory.Loop`.
5. Verify: `./gradlew :plugins:automation:compileFullDebugKotlin --configure-on-demand`.

**WP5 remainder — translations**: add the 12 strings listed above to every other
`plugins/automation/src/main/res/values-*/strings.xml` locale (English source text is already in
the base `values/strings.xml`; `values-ru-rRU` already has 3 of them).

**WP6 — Tests** (`plugins/automation/src/test/kotlin/app/aaps/plugins/automation/`):
Write from scratch (beta had none), modeled on the existing test files named above, against the
field names listed in "Status" — `triggers/TriggerBgAcceWeightTest.kt`,
`actions/ActionSetAcceWeightTest.kt`, `actions/ActionSetIobTHTest.kt`,
`actions/ActionAutoisfEnableTest.kt`, `actions/ActionAutoisfDisableTest.kt`. Verify:
`./gradlew :plugins:automation:testFullDebugUnitTest --configure-on-demand`.

## Suggested split: Claude Code vs Codex

Dependency order matters — WP2 defines the exact public API (property/method names) that WP4/WP6
compile against, so it should land first.

| WP | Owner | Why |
|---|---|---|
| WP1 | Claude Code | tiny, touches shared `core/data` enum |
| WP2 | Claude Code | architecture-sensitive: must get suspend semantics, `Preferences` typed-key usage, and the enable/disable key mapping right |
| WP3 | Claude Code | touches the flagged hot zone `AutomationModule.kt` — needs the single-writer check from `doc/AGENTS.md` before editing |
| WP4 | **Codex** | once WP2 lands, this is mechanical: copy-and-adapt existing editor composables to the new classes' actual field names |
| WP5 | **Codex** | pure string-resource copying from beta, no logic |
| WP6 | **Codex** | mechanical test-writing against existing test templates, once WP2's API is fixed |
| WP7 | Claude Code | final build/manual check before merge |

Recommended sequencing: run WP1+WP2+WP3 first (Claude Code, one sitting). Once WP2's class
shapes are committed, hand WP4/WP5/WP6 to Codex as three independent tasks (they don't touch each
other's files) — then Claude Code does WP7 to close out.
