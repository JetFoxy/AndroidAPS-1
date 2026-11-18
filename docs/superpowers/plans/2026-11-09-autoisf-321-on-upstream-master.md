# autoISF 3.2.1 on upstream master — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A clean branch `autoisf-3.2.1` on top of `nightscout/AndroidAPS` master (v4.0.0) that contains autoISF 3.2.1 — the 3.4.x autoISF plugin ported to the 4.0 KMP tree — pushed to `JetFoxy/AndroidAPS-1`.

**Architecture:** Upstream master already ships autoISF 3.0.1 inside `plugins:aps`. We keep that integration point and replace the algorithm/plugin with the 3.2.1 code, then add the pieces 3.2.x depends on but master does not have: `AIV` persistence, the activity-monitor stack, and `AutomationStateInterface` + `plugins:automation-state`. No fork features (DynamicCR, Apex, Period-calendar, MedLink) are carried over.

**Tech Stack:** Kotlin Multiplatform, Metro DI (`dev.zacsweers.metro`), Room, Compose preferences, Gradle.

**Spec:** Chat agreement of 2026-11-09 (scope: clean master + autoISF 3.2.1, include AIV / activity stack / automation-state / keys / UI, exclude fork extras).

## Global Constraints

- Base commit: `f77abd9b82` = `refs/remotes/original/master` (v4.0.0, 2026-10-31).
- Algorithm source of truth: `refs/remotes/autoisf/3.4.2.6+aisf3.2.1` (Kotlin, 3.4 architecture).
- KMP adaptation reference: branch `4.0-apex-integration` (same code already ported to KMP/Metro/Compose).
- Version string must read `3.2.1` in `OpenAPSAutoISFPlugin.autoIsfVersion`.
- Excluded: DynamicCR (`ApsUseDynamicCarbRatio`, `DynamicCarbRatioCalculator`), `ApsAutoIsfExerciseMode`, `ApsAutoIsfUseActivityClassifier`, `ApsAutoIsfUseActivityTargetOffset`, `zeroTempMinutes`, labeled `round(value, label)`, Apex, Period-calendar, MedLink, all fork pump drivers.
- Preserve upstream master hardening: `abortNonFinite`, `coerceAtLeastFinite`, `rate.isFinite()` guard, `SmbIntervalGate`, `Constants.isAboveNormalTarget`.
- Preserve CRLF where the file already uses it; explicit imports only.
- Do not add fork-only preferences that change persisted semantics.

## Review Focus

- A 3.2.1 run must not dose differently because a fork hunk leaked back in (exercise-mode branch, target offset, DynamicCR).
- `ApsAutoIsfHalfBasalExerciseTarget` stays the master `IntKey`; the ported code must convert, not reinterpret units.
- Activity monitor must stay inert when `ActivityMonitorDetection` is off, even with stale step/automation state.
- Sleep detection must use the 3.2.1 `query_got_up` rule (`== recentSteps30Minutes`, no `now >= inactivity_idle_end`).
- DB migration for `AutoIsfValues` must be additive and must not reset existing tables.

---

### Task 1: Branch, worktree, baseline

**Files:**
- Create worktree: `/Users/jetcat/Projects/Dia/AndroidAPS-autoisf`
- Branch: `autoisf-3.2.1`

**Interfaces:**
- Consumes: nothing.
- Produces: a worktree where `./gradlew` builds the untouched master tree.

- [ ] **Step 1: Create the worktree from upstream master**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 worktree add \
  -B autoisf-3.2.1 /Users/jetcat/Projects/Dia/AndroidAPS-autoisf f77abd9b82
```

- [ ] **Step 2: Verify the base**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-autoisf log --oneline -1
```
Expected: `f77abd9b82 Merge pull request #5448 from nightscout/v4.0.0`.

- [ ] **Step 3: Baseline compile**

Run: `./gradlew :app:compileFullDebugKotlin --configure-on-demand`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: No commit** (baseline is the upstream commit).

---

### Task 2: Keys and strings (activity monitor)

**Files:**
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/BooleanKey.kt`
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt`
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/IntKey.kt`
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/KeysStrings.kt` and its `values*/strings.xml`
- Test: `core/keys/...` existing key tests (if any)

**Interfaces:**
- Produces: `ActivityMonitorDetection`, `ActivityMonitorOvernight`, `ActivityMonitorStepsActive`, `ActivityMonitorStepsInactive`, `ActivityMonitorShowStepsFromSmartphone`, `ActivityMonitorRatio`, `ActivityScaleFactor`, `InactivityScaleFactor`, `ActivityMonitorIdleStart`, `ActivityMonitorIdleEnd`.
- Consumes: nothing.

- [ ] **Step 1: Copy the key constants from `4.0-apex-integration`**

Source: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/{BooleanKey,DoubleKey,IntKey}.kt`, entries whose names start with `ActivityMonitor` or are `ActivityScaleFactor` / `InactivityScaleFactor` / `ActivityMonitorRatio`. Match the 3.2.0 upstream values (BooleanKey 70-74, DoubleKey 61-63, IntKey 61-62 of `refs/remotes/autoisf/3.4.2.1+aisf3.2.0`).

- [ ] **Step 2: Add the string resources**

Copy only `pref_title_*` / `pref_summary_*` / `steps_*` / `ignore_inactivity_overnight_*` entries referenced by those keys from `4.0-apex-integration` `KeysStrings.kt` and `core/keys` `values/strings.xml` + translations. English first.

- [ ] **Step 3: Compile the module**

Run: `./gradlew :core:keys:compileKotlinAndroid --configure-on-demand` (or the module's native compile task).
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add core/keys
git commit -m "feat(autoisf): activity monitor preferences"
```

---

### Task 3: AIV model and persistence

**Files:**
- Create: `core/data/src/commonMain/kotlin/app/aaps/core/data/model/AIV.kt`
- Create: `database/impl/src/commonMain/kotlin/app/aaps/database/entities/AutoIsfValues.kt`
- Create: `database/impl/src/commonMain/kotlin/app/aaps/database/daos/AutoIsfValuesDao.kt`
- Create: `database/impl/src/commonMain/kotlin/app/aaps/database/daos/delegated/DelegatedAutoIsfValuesDao.kt`
- Create: `database/impl/src/commonMain/kotlin/app/aaps/database/transactions/InsertOrUpdateAutoIsfValuesTransaction.kt`
- Create: `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/AutoIsfValuesExtension.kt`
- Modify: `core/interfaces/.../db/PersistenceLayer.kt`
- Modify: `database/persistence/.../PersistenceLayerImpl.kt`
- Modify: `database/impl/.../AppDatabase.kt`, `AppDatabaseDaos.kt`, `AppRepository.kt`, `DelegatedAppDatabase.kt`, `di/DatabaseMigrations.kt`

**Interfaces:**
- Produces: `AIV(...) : TimeStamped`; `PersistenceLayer.insertOrUpdateAutoIsfValues(aivs: List<AIV>)`, `getAutoIsfValuesFromTime(from: Long): List<AIV>` (exact names copied from `4.0-apex-integration`).
- Consumes: Task 2 keys (none directly).

- [ ] **Step 1: Copy the model and DB files**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 show 4.0-apex-integration:<path>
```
Copy each file listed above verbatim, except `PersistenceLayer.kt` / `PersistenceLayerImpl.kt` / DB registration files which get the AutoISF-specific hunks only.

- [ ] **Step 2: Register the entity, DAO and migration**

Add the `AutoIsfValues::class` entry to `AppDatabase` entities, the DAO to `AppDatabaseDaos`/`DelegatedAppDatabase`, the transaction to `AppRepository`, and a new incremental migration to `DatabaseMigrations` (do not bump the schema version unless the fork did; mirror the fork's `AutoIsfValues` registration).

- [ ] **Step 3: Test round-trip**

Copy the fork's `AutoIsfValuesDaoTest` (if present) or add one insert/read test.
Run: `./gradlew :database:impl:testAndroidHostTest --tests '*AutoIsf*' --configure-on-demand`
Expected: PASS.

- [ ] **Step 4: Commit**

```bash
git add core/data database core/interfaces
git commit -m "feat(autoisf): persist AIV values"
```

---

### Task 4: Activity monitor stack and Android hooks

**Files:**
- Create: `plugins/aps/src/commonMain/.../openAPSSMB/ActivityClass.kt`
- Create: `plugins/aps/src/commonMain/.../openAPSSMB/ActivityClassifier.kt`
- Create: `plugins/aps/src/commonMain/.../openAPSSMB/StepService.kt`
- Create: `plugins/aps/src/commonMain/.../openAPSSMB/PhoneMovementDetector.kt`
- Create: `plugins/aps/src/androidMain/.../openAPSSMB/{StepService,PhoneMovementDetector}.kt`
- Create: `plugins/aps/src/iosMain/.../openAPSSMB/{StepService,PhoneMovementDetector}.kt`
- Create: `plugins/aps/src/jvmMain/.../openAPSSMB/{StepService,PhoneMovementDetector}.kt`
- Create: `plugins/aps/src/androidHostTest/.../openAPSSMB/ActivityClassifierTest.kt`
- Create: `app/src/main/kotlin/app/aaps/ActivityMonitoringRegistrar.kt`
- Create: `app/src/main/kotlin/app/aaps/ActivityRecognitionReceiver.kt`
- Modify: `app/src/main/AndroidManifest.xml` (`ACTIVITY_RECOGNITION`, receiver)
- Modify: `implementation/src/androidMain/.../PluginPermissionsImpl.kt`
- Modify: `app/src/main/kotlin/app/aaps/MainApp.kt`

**Interfaces:**
- Produces: `StepService.getRecentStepCount5Min/10Min/15Min/30Min/60Min/180Min(): Int`; `PhoneMovementDetector.phoneMoved(): Boolean`; `ActivityClassifier`.
- Consumes: Task 2 keys.

- [ ] **Step 1: Copy the activity stack from `4.0-apex-integration`**

Copy the files above. Keep `expect`/`actual` declarations exactly as in the fork.

- [ ] **Step 2: Wire Android lifecycle**

Add the receiver and permission to the manifest, the permission group to `PluginPermissionsImpl`, and the registrar hook to `MainApp` (copy only the activity-monitor hunks from the fork's `MainApp.kt` diff).

- [ ] **Step 3: Run the classifier test**

Run: `./gradlew :plugins:aps:testAndroidHostTest --tests '*ActivityClassifier*' --configure-on-demand`
Expected: PASS.

- [ ] **Step 4: Commit**

```bash
git add plugins/aps app implementation
git commit -m "feat(autoisf): activity monitor stack"
```

---

### Task 5: Automation state

**Files:**
- Create: `core/interfaces/src/commonMain/.../automation/AutomationStateInterface.kt`
- Create: `plugins/automation-state/**` (8 files from the fork)
- Modify: `settings.gradle` (`include ':plugins:automation-state'`)
- Modify: `app/build.gradle.kts` (module dependency) and app DI graph
- Create: `plugins/automation/.../actions/ActionSetAutomationState.kt`
- Create: `plugins/automation/.../triggers/TriggerAutomationState.kt`
- Modify: `plugins/automation/.../actions/ActionFactory.kt`, `.../triggers/TriggerFactory.kt`
- Modify: `plugins/automation/.../compose/actions/ActionEditors.kt`, `.../ChooseActionSheet.kt`, `.../compose/triggers/TriggerEditors.kt`, `.../ChooseTriggerSheet.kt`
- Create: `ios/shell/src/iosMain/.../missing/IosAutomationState.kt`

**Interfaces:**
- Produces: `AutomationStateInterface` with `getState/setState/inState/hasStateValues` (copy exact signatures from the fork).
- Consumes: Task 2 (no direct), Metro plugin map.

- [ ] **Step 1: Copy the interface and module**

Copy `AutomationStateInterface.kt` and the whole `plugins/automation-state` directory. Add the module to `settings.gradle`.

- [ ] **Step 2: Register DI**

Add the app module dependency and Metro registration exactly as in `4.0-apex-integration`. Pick a free `@IntKey` for `AutomationStatePlugin` (verify against master's plugin key list; use the next free number, not 252 blindly).

- [ ] **Step 3: Copy the automation actions/triggers**

Copy `ActionSetAutomationState`, `TriggerAutomationState`, their factory entries and compose editors. Do **not** copy `ActionSetAcceWeight`, `TriggerBgAcceWeight`, `TriggerCycleDay`, `TriggerCyclePhase`, `TriggerIobTH`, `ActionSetIobTH` — fork-only.

- [ ] **Step 4: Compile**

Run: `./gradlew :plugins:automation-state:compileDebugKotlin :plugins:automation:compileDebugKotlin --configure-on-demand`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add core/interfaces plugins/automation-state plugins/automation settings.gradle app ios/shell
git commit -m "feat(autoisf): automation state plugin"
```

---

### Task 6: autoISF 3.2.1 algorithm and plugin

**Files:**
- Modify: `plugins/aps/src/commonMain/.../openAPSAutoISF/DetermineBasalAutoISF.kt`
- Modify: `plugins/aps/src/commonMain/.../openAPSAutoISF/GlucoseStatusCalculatorAutoIsf.kt`
- Modify: `plugins/aps/src/commonMain/.../openAPSAutoISF/OpenAPSAutoISFPlugin.kt`
- Modify: `plugins/aps/src/commonMain/.../openAPSAutoISF/extensions/GlucoseStatusExtension.kt` (only if it differs from master)
- Modify: `core/interfaces/src/commonMain/.../aps/OapsProfileAutoIsf.kt` (activity fields only)
- Test: `plugins/aps/src/androidHostTest/.../openAPSAutoISF/*` (copy from fork, adapt)
- Optional: `workflow/src/commonMain/.../PrepareGraphDataRunner.kt` (AIV graph values)

**Interfaces:**
- Consumes: Tasks 2-5.
- Produces: `autoIsfVersion = "3.2.1"`; 3.2.1 `query_got_up` condition.

- [ ] **Step 1: Port the algorithm**

Base: `refs/remotes/autoisf/3.4.2.6+aisf3.2.1` files. Apply the KMP/Metro/Compose adaptations from `4.0-apex-integration`, then remove every fork-only hunk:
- no `ApsAutoIsfExerciseMode` branch (use upstream `exerciseModeActive` from `profile.exercise_mode || profile.high_temptarget_raises_sensitivity`);
- no `ApsAutoIsfUseActivityClassifier` / `ApsAutoIsfUseActivityTargetOffset`;
- no `useDynamicCR` / `dynamicCarbRatioCalculator`;
- no `zeroTempMinutes`, keep master's `round(value)` signature and `roundNonFinite` token;
- no `round(value, label)` label scheme.

Keep upstream hardening from master: `abortNonFinite`, `coerceAtLeastFinite`, `setTempBasal` finite guard, `SmbIntervalGate`, `Constants.isAboveNormalTarget`.

- [ ] **Step 2: Replace `Insulin` with master API**

Master has no `app.aaps.core.interfaces.insulin.Insulin`. Use `Profile.iCfg?.peak` (or `insulinManager.insulins` fallback) to compute `insulinFactor`; keep the upstream formula `(120 - peak).coerceAtLeast(1)`.

- [ ] **Step 3: Add the 3.2.1 sleep fix and version**

In `OpenAPSAutoISFPlugin.activityMonitor`:

```kotlin
if (useSleepState && (recentSteps5Minutes + recentSteps10Minutes + recentSteps15Minutes == recentSteps30Minutes)) {
    automationStateService.setState("query_got_up", "query_it")
}
```

Set `val autoIsfVersion = "3.2.1"`.

- [ ] **Step 4: Add profile fields**

Add the activity-monitor fields to `OapsProfileAutoIsf` exactly as in `4.0-apex-integration`; keep `half_basal_exercise_target` as the master `Int`.

- [ ] **Step 5: Run autoISF tests**

Run: `./gradlew :plugins:aps:testAndroidHostTest --tests '*AutoISF*' --configure-on-demand`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add plugins/aps core/interfaces
git commit -m "feat(autoisf): port autoISF 3.2.1"
```

---

### Task 7: Verify, audit, push

- [ ] **Step 1: Full build**

Run: `./build-release.sh` (unsigned check is fine) or `./gradlew :app:assembleFullDebug --configure-on-demand`.
Expected: BUILD SUCCESSFUL.

- [ ] **Step 2: Exclusion audit**

```bash
rg -n "DynamicCR|DynamicCarbRatio|ApsAutoIsfExerciseMode|zeroTempMinutes|roundNonFinite_|ApsAutoIsfUseActivityTargetOffset|ApsAutoIsfUseActivityClassifier|apex|period-calendar|medlink" \
  plugins/aps core/keys core/interfaces database app | rg -v "openAPSSMBAutoISF|build/"
```
Expected: no hits in the ported code.

- [ ] **Step 3: Diff review**

Run: `git diff --stat f77abd9b82..HEAD` and read the full file list. Confirm every file is autoISF-related, no pump/UI refactors leaked.

- [ ] **Step 4: Push**

```bash
git push pr-fork autoisf-3.2.1
```
Expected: new branch on `JetFoxy/AndroidAPS-1`.
