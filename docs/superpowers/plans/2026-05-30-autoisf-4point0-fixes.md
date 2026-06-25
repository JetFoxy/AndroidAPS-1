# AutoISF 4.0 Bug Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix three confirmed AutoISF bugs in the `4.0-apex-integration` branch that exist relative to the production `beta-3.4.2.2-apex` branch.

**Architecture:** All changes are in three files on the `4.0-apex-integration` branch. Bug 1 is a UI constraint. Bugs 2–3 are algorithm-level errors in `DetermineBasalAutoISF.kt`. No new classes or modules needed.

**Tech Stack:** Kotlin, Android, AAPS 4.0 codebase

**Bugs being fixed:**
1. `smb_delivery_ratio` / `smb_delivery_ratio_min` / `smb_delivery_ratio_max` — UI min is 0.5, preventing values below 0.5 (production allows 0.1)
2. DynamicCR (`variable_carb_ratio`) not used in 3 places in meal calculations — `csf`, reason string, `mealInsulinReq` still use `profile.carb_ratio`
3. `iobTH_reduction_ratio` uses stale `exercise_ratio=1.0` when `sensitivityRatio` hits `autosens_max` cap

---

## File Map

| File | Change |
|------|--------|
| `core/keys/src/main/kotlin/app/aaps/core/keys/DoubleKey.kt` | min: 0.5→0.1 for 3 smb_delivery_ratio keys |
| `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt` | Add `effectiveCR`, fix `iobTH_reduction_ratio`, remove `exercise_ratio` |

---

## Task 1: Checkout 4.0-apex-integration branch

**Files:** (git operation only)

- [ ] **Step 1: Verify you're in the AndroidAPS project root and switch to the 4.0 branch**

```bash
cd /Users/jetcat/Projects/Dia/AndroidAPS
git checkout 4.0-apex-integration
```

Expected: `Switched to branch '4.0-apex-integration'` or `Already on '4.0-apex-integration'`

- [ ] **Step 2: Confirm current branch and that DoubleKey.kt has the buggy values**

```bash
git branch --show-current
grep -A3 "ApsAutoIsfSmbDeliveryRatio(" core/keys/src/main/kotlin/app/aaps/core/keys/DoubleKey.kt | head -12
```

Expected: branch = `4.0-apex-integration`, and you see `min = 0.5` for the three keys.

---

## Task 2: Fix smb_delivery_ratio minimum (DoubleKey.kt)

**Files:**
- Modify: `core/keys/src/main/kotlin/app/aaps/core/keys/DoubleKey.kt`

The three `ApsAutoIsfSmbDeliveryRatio*` entries on the 4.0 branch each have `min = 0.5`. Production has `min = 0.1`. Change all three.

- [ ] **Step 1: Confirm the current values**

```bash
grep -n "SmbDeliveryRatio\|smb_delivery_ratio" core/keys/src/main/kotlin/app/aaps/core/keys/DoubleKey.kt
```

Expected output (3 blocks like this):
```
ApsAutoIsfSmbDeliveryRatio(
    key = "openapsama_smb_delivery_ratio",
    defaultValue = 0.5,
    min = 0.5,
    max = 1.0,
```

- [ ] **Step 2: Change min from 0.5 to 0.1 for all three keys**

Open `core/keys/src/main/kotlin/app/aaps/core/keys/DoubleKey.kt` and find the block:

```kotlin
    ApsAutoIsfSmbDeliveryRatio(
        key = "openapsama_smb_delivery_ratio",
        defaultValue = 0.5,
        min = 0.5,
        max = 1.0,
        titleResId = R.string.pref_title_smb_delivery_ratio,
        summaryResId = R.string.openapsama_smb_delivery_ratio_summary,
        defaultedBySM = true,
        unitType = UnitType.DOUBLE_2
    ),
    ApsAutoIsfSmbDeliveryRatioMin(
        key = "openapsama_smb_delivery_ratio_min",
        defaultValue = 0.5,
        min = 0.5,
        max = 1.0,
        titleResId = R.string.pref_title_smb_delivery_ratio_min,
        summaryResId = R.string.openapsama_smb_delivery_ratio_min_summary,
        defaultedBySM = true,
        unitType = UnitType.DOUBLE_2
    ),
    ApsAutoIsfSmbDeliveryRatioMax(
        key = "openapsama_smb_delivery_ratio_max",
        defaultValue = 0.5,
        min = 0.5,
        max = 1.0,
        titleResId = R.string.pref_title_smb_delivery_ratio_max,
        summaryResId = R.string.openapsama_smb_delivery_ratio_max_summary,
        defaultedBySM = true,
        unitType = UnitType.DOUBLE_2
    ),
```

Replace with (only the `min` lines change):

```kotlin
    ApsAutoIsfSmbDeliveryRatio(
        key = "openapsama_smb_delivery_ratio",
        defaultValue = 0.5,
        min = 0.1,
        max = 1.0,
        titleResId = R.string.pref_title_smb_delivery_ratio,
        summaryResId = R.string.openapsama_smb_delivery_ratio_summary,
        defaultedBySM = true,
        unitType = UnitType.DOUBLE_2
    ),
    ApsAutoIsfSmbDeliveryRatioMin(
        key = "openapsama_smb_delivery_ratio_min",
        defaultValue = 0.5,
        min = 0.1,
        max = 1.0,
        titleResId = R.string.pref_title_smb_delivery_ratio_min,
        summaryResId = R.string.openapsama_smb_delivery_ratio_min_summary,
        defaultedBySM = true,
        unitType = UnitType.DOUBLE_2
    ),
    ApsAutoIsfSmbDeliveryRatioMax(
        key = "openapsama_smb_delivery_ratio_max",
        defaultValue = 0.5,
        min = 0.1,
        max = 1.0,
        titleResId = R.string.pref_title_smb_delivery_ratio_max,
        summaryResId = R.string.openapsama_smb_delivery_ratio_max_summary,
        defaultedBySM = true,
        unitType = UnitType.DOUBLE_2
    ),
```

- [ ] **Step 3: Verify change**

```bash
grep -A3 "ApsAutoIsfSmbDeliveryRatio\b\|ApsAutoIsfSmbDeliveryRatioMin\|ApsAutoIsfSmbDeliveryRatioMax" core/keys/src/main/kotlin/app/aaps/core/keys/DoubleKey.kt | grep "min ="
```

Expected: three lines each showing `min = 0.1`

- [ ] **Step 4: Commit**

```bash
git add core/keys/src/main/kotlin/app/aaps/core/keys/DoubleKey.kt
git commit -m "fix(autoisf): allow smb_delivery_ratio below 0.5, set min to 0.1"
```

---

## Task 3: Fix DynamicCR (effectiveCR) not used in meal calculations

**Files:**
- Modify: `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt`

`profile.variable_carb_ratio` carries the DynamicCR-adjusted carb ratio. On the 4.0 branch, three places in the algorithm still use `profile.carb_ratio` directly, ignoring DynamicCR. The fix is to define `effectiveCR` once and replace all three occurrences.

The three places are:
1. `csf` calculation (around line 458): `val csf = sens / profile.carb_ratio`
2. Reason string (around line 782): `round(profile.carb_ratio, 2)`
3. `mealInsulinReq` (around line 1044): `round(meal_data.mealCOB / profile.carb_ratio, 3)`

- [ ] **Step 1: Confirm the three broken spots exist**

```bash
grep -n "profile\.carb_ratio" plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt
```

Expected: multiple hits including:
- one containing `val csf = sens / profile.carb_ratio`
- one containing `round(profile.carb_ratio, 2)`
- one containing `meal_data.mealCOB / profile.carb_ratio`

- [ ] **Step 2: Add `effectiveCR` definition before `csf`**

Find the line:
```kotlin
        val csf = sens / profile.carb_ratio
        consoleError.add("profile.sens: ${profile.sens}, sens: $sens, CSF: $csf")
```

Replace with:
```kotlin
        val effectiveCR = profile.variable_carb_ratio ?: profile.carb_ratio
        val csf = sens / effectiveCR
        consoleError.add("profile.sens: ${profile.sens}, sens: $sens, baseCR: ${profile.carb_ratio}, effectiveCR: $effectiveCR, CSF: $csf")
        if (profile.variable_carb_ratio != null) {
            consoleError.add("Dynamic CR active: baseCR=${profile.carb_ratio} -> variableCR=${profile.variable_carb_ratio}")
        }
```

- [ ] **Step 3: Fix reason string to use effectiveCR**

Find (in the `rT.reason.append(...)` block, searching for `round(profile.carb_ratio, 2)`):
```kotlin
                round(profile.carb_ratio, 2)
                    .withoutZeros()
```

Replace with:
```kotlin
                round(effectiveCR, 2)
                    .withoutZeros()
```

- [ ] **Step 4: Fix mealInsulinReq to use effectiveCR**

Find:
```kotlin
                val mealInsulinReq = round(meal_data.mealCOB / profile.carb_ratio, 3)
```

Replace with:
```kotlin
                val mealInsulinReq = round(meal_data.mealCOB / effectiveCR, 3)
```

- [ ] **Step 5: Verify no remaining raw profile.carb_ratio in meal-calc paths**

```bash
grep -n "profile\.carb_ratio" plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt
```

Only `profile.carb_ratio` references remaining should be:
- Inside the `effectiveCR` definition itself (`profile.variable_carb_ratio ?: profile.carb_ratio`)
- Inside the console log strings (`baseCR=${profile.carb_ratio}`)

No bare `/ profile.carb_ratio` or `round(profile.carb_ratio` should remain.

- [ ] **Step 6: Commit**

```bash
git add plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt
git commit -m "fix(autoisf): use effectiveCR (DynamicCR) in csf, mealInsulinReq, reason string"
```

---

## Task 4: Fix iobTH_reduction_ratio using stale exercise_ratio

**Files:**
- Modify: `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt`

**The bug:** When `sensitivityRatio` hits the `autosens_max` cap (`sensitivityRatio = profile.autosens_max`), the `exercise_ratio` variable stays at its initial value `1.0` because it's only updated in the `else` branch of the inner if-statement. As a result, `iobTH_reduction_ratio` doesn't reflect the actual sensitivity adjustment.

**The fix:** Remove `exercise_ratio` entirely; use `sensitivityRatio` directly.

- [ ] **Step 1: Confirm the buggy code**

```bash
grep -n "exercise_ratio\|iobTH_reduction_ratio" plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt
```

Expected: `var exercise_ratio = 1.0`, `exercise_ratio = sensitivityRatio` (only in else-branch), and `iobTH_reduction_ratio = profile_percentage / 100.0 * exercise_ratio`

- [ ] **Step 2: Remove exercise_ratio declaration**

Find:
```kotlin
        var sensitivityRatio = 1.0
        // var origin_sens = ""
        var exercise_ratio = 1.0
        val high_temptarget_raises_sensitivity = profile.exercise_mode || profile.high_temptarget_raises_sensitivity
```

Replace with:
```kotlin
        var sensitivityRatio = 1.0
        val high_temptarget_raises_sensitivity = profile.exercise_mode || profile.high_temptarget_raises_sensitivity
```

- [ ] **Step 3: Remove the exercise_ratio assignment inside the if-block**

Find (inside the exercise sensitivity block, after `sensitivityRatio = round(...)`):
```kotlin
                sensitivityRatio = round(sensitivityRatio, 2)
                exercise_ratio = sensitivityRatio
                // origin_sens = "from TT modifier"
                consoleError.add("Sensitivity ratio set to $sensitivityRatio based on temp target of $target_bg; ")
```

Replace with:
```kotlin
                sensitivityRatio = round(sensitivityRatio, 2)
                consoleError.add("Sensitivity ratio set to $sensitivityRatio based on temp target of $target_bg; ")
```

- [ ] **Step 4: Fix iobTH_reduction_ratio to use sensitivityRatio**

Find:
```kotlin
            iobTH_reduction_ratio = profile_percentage / 100.0 * exercise_ratio     // later: * activityRatio;
```

Replace with:
```kotlin
            iobTH_reduction_ratio = profile_percentage / 100.0 * sensitivityRatio
```

- [ ] **Step 5: Verify exercise_ratio is gone**

```bash
grep -n "exercise_ratio" plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt
```

Expected: **zero hits**.

- [ ] **Step 6: Commit**

```bash
git add plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt
git commit -m "fix(autoisf): iobTH_reduction_ratio uses sensitivityRatio, not stale exercise_ratio"
```

---

## Task 5: Build verification

- [ ] **Step 1: Build the plugins:aps module to catch compilation errors**

```bash
cd /Users/jetcat/Projects/Dia/AndroidAPS
./gradlew :plugins:aps:compileDebugKotlin 2>&1 | tail -30
```

Expected: `BUILD SUCCESSFUL` with no errors. If there are errors, read the full message — likely a reference to `exercise_ratio` or `effectiveCR` that was missed.

- [ ] **Step 2: Build core:keys module**

```bash
./gradlew :core:keys:compileDebugKotlin 2>&1 | tail -20
```

Expected: `BUILD SUCCESSFUL`

- [ ] **Step 3: Run existing AutoISF unit tests**

```bash
./gradlew :plugins:aps:testDebugUnitTest --tests "app.aaps.plugins.aps.openAPSAutoISF.*" 2>&1 | tail -30
```

Expected: all tests pass.

- [ ] **Step 4: Push and create PR**

```bash
git push origin 4.0-apex-integration
```

Then create a PR with title: `fix(autoisf): smb_delivery_ratio min 0.1, DynamicCR in meal calcs, iobTH exercise_ratio`

---

## Self-review

**Spec coverage:**
- ✅ Bug 1 (smb_delivery_ratio min): Task 2
- ✅ Bug 2 (effectiveCR): Task 3
- ✅ Bug 3 (exercise_ratio/iobTH): Task 4
- ✅ Build verification: Task 5

**Not in scope (not bugs on 4.0, explained in analysis):**
- `half_basal_exercise_target` unit conversion: `IntKey` with `UnitType.MGDL` always stores mg/dL, no conversion needed
- `normalTarget = 99 vs 100`: minor 1-unit cosmetic difference, not impactful
- Duplicate `ApsActivityDetection`/`ActivityMonitorDetection` BooleanKey: same key string, no functional impact
