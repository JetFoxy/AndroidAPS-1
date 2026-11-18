# blaqone/AAPS-autoISF core port to 4.0-apex-integration — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Port blaqone's AutoISF 3.2.1 dosage-affecting core (Libre-calibration removal, algorithm review-hardening, automation iobTH trigger test, scene AutoISF settings with revert, fixed CGM correction) onto prod `4.0-apex-integration` in the worktree `../AndroidAPS-merge8`, as per-feature commits, no push.

**Architecture:** Intent-level port of blaqone `2d08884674..a7ac644544` onto the fork's KMP/Metro tree. New files are copied verbatim; shared-file edits are re-implemented onto prod's version, preserving fork hunks (DynamicCR, exercise mode, activity-classifier wiring, SmbIntervalGate). Feature order C3 → C1 → C4 → C5 → C2 removes dead code first so shared files are touched once.

**Tech Stack:** Kotlin Multiplatform, Metro DI, Compose preferences, Gradle. **Strings objects (`KeysStrings`, `ApsStrings`, `CoreUiStrings`, `AutomationStrings`) are GENERATED** from each module's `src/androidMain/res/values/strings.xml` — edit the XML only; the property name equals the resource name.

**Spec:** `docs/superpowers/specs/2026-11-10-blaqone-autoisf-core-port-design.md` (approved 2026-11-10). Correction vs the spec: its C4 section says to replace prod's automation action files — evidence showed prod already carries the full 3.2.1-compatible action/trigger set (same JSON fields and class names as blaqone and AAPS 3.4.2.6). This plan keeps prod's files and adds only the missing `TriggerIobTH` test plus a comparator-parse hardening.

**Sources:**
- blaqone repo: `/Users/jetcat/Projects/Dia/AAPS-autoISF`, branch `aaps4-autoisf`, tip `a7ac644544` (its remote name is `origin`)
- Target worktree: `/Users/jetcat/Projects/Dia/AndroidAPS-merge8`, branch `4.0-apex-integration`, base tip `9a5783a36f`

## Global Constraints

- Work only in `/Users/jetcat/Projects/Dia/AndroidAPS-merge8`. Never `cd`; use `git -C` and `gradlew -p`.
- Every commit uses an explicit pathspec (`git commit -m "..." -- <paths>`); never a bare `git commit`. **No attribution / Co-Authored-By lines** (disabled by user settings).
- **No push.** Off-limits WIP in the worktree: `NoiseAdaptiveKalmanSmoothingPlugin.kt`, `NoiseAdaptiveKalmanSmoothingTest.kt`.
- Preserve CRLF where a file uses it. English-only strings; Russian translations of deleted strings get deleted too.
- Never change a persisted key's meaning; deletions are deletions.
- Gradle: `/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 <tasks> --configure-on-demand`. This branch builds on **JDK 17**. On KSP flaky-worker failure retry once, then `--max-workers=1`.
- Greps must exclude generated mirrors: append `| grep -v bin/main` (or rg `--glob '!**/bin/main/**'`).
- If compilation fails twice with the same error, stop and report the error.

## Review Focus

- Dosing semantics ported are exactly: option C activity/autosens interaction, target-offset also during temp targets, removal of the dead calibration SMB-pause, CGM correction inert by default. Nothing else may change behavior.
- Fork hunks in the touched AutoISF files (DynamicCR block, exercise/resistance branch, SmbIntervalGate usage, labeled rounding) must survive untouched.
- blaqone's parabola switch (`ApsAutoIsfParabola*`, `parabolaSourceLine`), scene wizard/editor strings, `LoopStatusLine` are **phase 2** and must not appear (audit greps per task).

---

### Task 1: C3 — remove the Libre calibration feature ⚠ SAFETY (dead-code removal)

blaqone `e1969ebecf`: the settings never applied a correction (the applier was never ported), so the only effect was the SMB-pause window. Remove keys, strings, screen, pause checks, schema entries.

**Files:**
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/BooleanKey.kt` (entries `FslCalibrationTrigger`, `FslCalibrationEnd`)
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/IntKey.kt` (entry `FslCalibrationDuration`)
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/LongNonKey.kt` (entry `FslCalibrationStart`)
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt` (entries `FslCalOffset`, `FslCalSlope`, `FslSmoothAlpha`)
- Modify: `core/keys/src/androidMain/res/values/strings.xml`, `values-ru-rRU/strings.xml`
- Modify: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt`
- Modify: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/GlucoseStatusCalculatorAutoIsf.kt`
- Modify: `plugins/aps/src/androidMain/res/values/strings.xml`, `values-ru-rRU/strings.xml`
- Modify: `app/src/testFull/resources/prefs-schema.txt`

- [ ] **Step 1: Delete the 7 key entries**

Locate first:

```bash
rg -n "FslCal|FslSmoothAlpha" core/keys/src/commonMain/kotlin/app/aaps/core/keys/ | grep -v bin/main
```

Delete each complete enum entry (and any comment line directly above it):
- `BooleanKey.kt` (~lines 224-225): `FslCalibrationTrigger("calibration_stops_SMB", false, title = KeysStrings.calibration_stops_smb_title, defaultedBySM = true),` and `FslCalibrationEnd("calibration_end", false, title = KeysStrings.calibration_enable_smb_title, defaultedBySM = true),`
- `IntKey.kt` (~line 449): `FslCalibrationDuration(key = "Calibration_Duration", defaultValue = 20, min = 20, max = 20, title = KeysStrings.calibration_duration_title, defaultedBySM = true),`
- `LongNonKey.kt` (~line 31): `FslCalibrationStart("fsl_cal_start_time", -1L),`
- `DoubleKey.kt` (~lines 360-362): `FslCalOffset(key = "fslCal_Offset", ...)`, `FslCalSlope(key = "fslCal_Slope", ...)`, `FslSmoothAlpha(key = "fsl_exp1_factor", ...)` — full entries with their title/summary/unitType args.

- [ ] **Step 2: Delete the strings (resources only — the *Strings objects are generated)**

```bash
sed -i '' '/name="calibration_stops_smb_title"/d; /name="calibration_stops_smb_summary"/d; /name="calibration_enable_smb_title"/d; /name="calibration_enable_smb_summary"/d; /name="calibration_duration_title"/d; /name="calibration_duration_summary"/d; /name="fslCal_Offset_title"/d; /name="fslCal_Offset_summary"/d; /name="fslCal_Slope_title"/d; /name="fslCal_Slope_summary"/d; /name="fsl_exp1_factor_title"/d; /name="fsl_exp1_factor_summary"/d' core/keys/src/androidMain/res/values/strings.xml core/keys/src/androidMain/res/values-ru-rRU/strings.xml plugins/aps/src/androidMain/res/values/strings.xml plugins/aps/src/androidMain/res/values-ru-rRU/strings.xml
```

(prod `core/keys/values/strings.xml` has `calibration_stops_smb_title` at line 477 and `fslCal_Offset_title` at 481; `plugins/aps` has its own copies at 175/179 — all go.)

Verify zero leftovers:

```bash
rg -n "fslCal|fsl_exp1|calibration_stops_smb|calibration_enable_smb|calibration_duration" core/keys plugins/aps --glob '!**/bin/main/**'
```

Expected: no hits.

- [ ] **Step 3: Strip the plugin's calibration code**

In `OpenAPSAutoISFPlugin.kt` locate and delete:

```bash
rg -n "FslCalibration|calibrationStopsSMB|calibrationMinutes|CalibrationMsg|Libre_special_settings" plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt
```

1. The property `private val calibrationDuration ...` (~line 169).
2. In `invoke()`: the arming block
   ```kotlin
   if (preferences.get(BooleanKey.FslCalibrationTrigger)) {
       preferences.put(LongNonKey.FslCalibrationStart, dateUtil.now())
       preferences.put(BooleanKey.FslCalibrationTrigger, false)
       preferences.put(BooleanKey.FslCalibrationEnd, false)
   }
   ```
   and the SMB-pause block (~lines 1060-1068): `val calibrationMinutes = ...`, `val calibrationStopsSMB = ...`, `val CalibrationMsg = ...`, its `aapsLogger.debug(LTag.APS, CalibrationMsg)`, and the whole `if (calibrationStopsSMB) { consoleLog.add("SMB disabled while calibrating for another ${calibrationMinutes}m"); return "blocked" }`.
3. The whole `Libre_special_settings` PreferenceSubScreenDef (~lines 1221-1233, title `ApsStrings.fslCal_Offset_title`).

- [ ] **Step 4: Strip the calculator's calibration pause**

In `GlucoseStatusCalculatorAutoIsf.kt` (~lines 172-175) delete:

```kotlin
val calibrationDuration = preferences.get(IntKey.FslCalibrationDuration)
val calibrationMinutes = calibrationDuration - (dateUtil.now() - preferences.get(LongNonKey.FslCalibrationStart)) / 60000
val calibrationStopsSMB = calibrationMinutes > 0 && !preferences.get(BooleanKey.FslCalibrationEnd)
```

and change `if (sizeRecords > 3 && !calibrationStopsSMB) {` → `if (sizeRecords > 3) {`. Keep the constructor's `preferences` parameter (blaqone tip keeps it).

- [ ] **Step 5: Clean now-unused imports**

```bash
rg -n "IntKey\.|BooleanKey\.|LongNonKey\." plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/GlucoseStatusCalculatorAutoIsf.kt plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt | grep -v bin/main
```

Remove any of `IntKey` / `BooleanKey` / `LongNonKey` imports that no longer have a usage in that file (the plugin still uses `IntKey` for activity keys — leave that one).

- [ ] **Step 6: Update prefs-schema.txt**

```bash
sed -i '' '/^Calibration_Duration|/d; /^calibration_end|/d; /^calibration_stops_SMB|/d; /^fslCal_Offset|/d; /^fslCal_Slope|/d; /^fsl_cal_start_time|/d; /^fsl_exp1_factor|/d' app/src/testFull/resources/prefs-schema.txt
```

- [ ] **Step 7: Compile and test**

```bash
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :core:keys:compileKotlinAndroid :plugins:aps:compileDebugKotlin --configure-on-demand
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :plugins:aps:testAndroidHostTest --tests '*AutoISF*' --configure-on-demand
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :app:testFullDebugUnitTest --tests '*PreferenceKeySnapshot*' --tests '*RawPreferenceStoreScan*' --configure-on-demand
```

Expected: BUILD SUCCESSFUL, all PASS.

- [ ] **Step 8: Commit**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 commit -m "fix(autoisf): remove the dead Libre calibration feature" -- core/keys/src/commonMain/kotlin/app/aaps/core/keys/BooleanKey.kt core/keys/src/commonMain/kotlin/app/aaps/core/keys/IntKey.kt core/keys/src/commonMain/kotlin/app/aaps/core/keys/LongNonKey.kt core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt core/keys/src/androidMain/res/values/strings.xml core/keys/src/androidMain/res/values-ru-rRU/strings.xml plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/GlucoseStatusCalculatorAutoIsf.kt plugins/aps/src/androidMain/res/values/strings.xml plugins/aps/src/androidMain/res/values-ru-rRU/strings.xml app/src/testFull/resources/prefs-schema.txt
```

---

### Task 2: C1 — algorithm review-hardening + 3.2.1 ⚠ SAFETY

blaqone `39f93d8660` (one autosens per run, activity handed over), `2f113db8f4` (inactivity option C, issue #2), `3936fc0ef6` (never-reads-autosens-twice tests), plus the 3.2.1 sleep rule and version bump.

**Files:**
- Create: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/ActivitySensitivity.kt`
- Create: `plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPSAutoISF/ActivitySensitivityTest.kt`
- Modify: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt`
- Modify: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt`
- Modify: `plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPluginTest.kt`

**Interfaces:** Produces `activitySensitivityRatio(autosensRatio, activityRatio, activityDetected, autosensMax)`, `ActivityState(ratio, activityDetected, inactivityDetected)`, `defaultActivityRatio(activityScaleFactor)` (all in package `app.aaps.plugins.aps.openAPSAutoISF` — same package as consumers, no imports needed). `determine_basal(...)` gains trailing default param `activity: ActivityState = ActivityState()`; `autoISF(profile, autosensRatio = null, activity = ActivityState())`.

- [ ] **Step 1: Create ActivitySensitivity.kt (verbatim from blaqone tip)**

```kotlin
package app.aaps.plugins.aps.openAPSAutoISF

/**
 * AutoISF fork: how the activity monitor and autosens interact (issue #2, option C).
 * The activity ratio can lower insulin delivery like autosens does, but never raise it above
 * what autosens allows: activity wins over a neutral or resistant autosens, autosens wins when
 * it already says "more sensitive", and everything is capped at autosens max.
 */
internal fun activitySensitivityRatio(autosensRatio: Double, activityRatio: Double, activityDetected: Boolean, autosensMax: Double): Double =
    when {
        activityDetected  -> minOf(autosensRatio, activityRatio)
        autosensRatio < 1 -> autosensRatio
        else              -> minOf(maxOf(autosensRatio, activityRatio), autosensMax)
    }

/** The activity result of one loop run, computed in the plugin and handed down into the calculation. */
data class ActivityState(val ratio: Double = 1.0, val activityDetected: Boolean = false, val inactivityDetected: Boolean = false)

/** The activity ratio the step monitor gives when no automation has set a custom one. */
internal fun defaultActivityRatio(activityScaleFactor: Double): Double = 1 - 0.3 * activityScaleFactor
```

- [ ] **Step 2: Create ActivitySensitivityTest.kt (verbatim from blaqone tip)**

```kotlin
package app.aaps.plugins.aps.openAPSAutoISF

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ActivitySensitivityTest {

    @Test
    fun `activity never gives more insulin than autosens`() {
        // autosens says sensitive (0.8), activity monitor says neutral (1.0): keep 0.8
        assertThat(activitySensitivityRatio(autosensRatio = 0.8, activityRatio = 1.0, activityDetected = true, autosensMax = 1.2)).isEqualTo(0.8)
        // autosens says resistant (1.2), activity says 0.7: use 0.7
        assertThat(activitySensitivityRatio(autosensRatio = 1.2, activityRatio = 0.7, activityDetected = true, autosensMax = 1.2)).isEqualTo(0.7)
        // both below 1: the smaller one wins
        assertThat(activitySensitivityRatio(autosensRatio = 0.6, activityRatio = 0.85, activityDetected = true, autosensMax = 1.2)).isEqualTo(0.6)
    }

    // Issue #2, option C: inactivity never overrules autosens when autosens says "more sensitive"
    @Test
    fun `inactivity never gives more insulin than a sensitive autosens`() {
        assertThat(activitySensitivityRatio(autosensRatio = 0.7, activityRatio = 1.2, activityDetected = false, autosensMax = 1.2)).isEqualTo(0.7)
        assertThat(activitySensitivityRatio(autosensRatio = 0.9, activityRatio = 1.1, activityDetected = false, autosensMax = 1.2)).isEqualTo(0.9)
    }

    @Test
    fun `inactivity works when autosens is neutral or off`() {
        // autosens switched off gives 1.0
        assertThat(activitySensitivityRatio(autosensRatio = 1.0, activityRatio = 1.1, activityDetected = false, autosensMax = 1.2)).isEqualTo(1.1)
    }

    @Test
    fun `inactivity and a resistant autosens take the larger one`() {
        assertThat(activitySensitivityRatio(autosensRatio = 1.15, activityRatio = 1.1, activityDetected = false, autosensMax = 1.2)).isEqualTo(1.15)
        assertThat(activitySensitivityRatio(autosensRatio = 1.05, activityRatio = 1.1, activityDetected = false, autosensMax = 1.2)).isEqualTo(1.1)
    }

    @Test
    fun `inactivity is capped at autosens max`() {
        // inactivity scale factor 1.5 gives 1.3 in the step monitor; the user allows autosens only up to 1.2
        assertThat(activitySensitivityRatio(autosensRatio = 1.0, activityRatio = 1.3, activityDetected = false, autosensMax = 1.2)).isEqualTo(1.2)
    }

    @Test
    fun `default activity ratio follows the scale factor`() {
        assertThat(defaultActivityRatio(1.0)).isWithin(1e-9).of(0.7)
        assertThat(defaultActivityRatio(0.5)).isWithin(1e-9).of(0.85)
        assertThat(defaultActivityRatio(0.0)).isWithin(1e-9).of(1.0)
    }
}
```

- [ ] **Step 3: Run the new test (should pass already)**

```bash
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :plugins:aps:testAndroidHostTest --tests '*ActivitySensitivity*' --configure-on-demand
```

- [ ] **Step 4: DetermineBasalAutoISF.kt — hand over the activity state**

4a. The signature is exactly (verify with `sed -n '220,224p'`):

```kotlin
    fun determine_basal(
        glucose_status: GlucoseStatus, currenttemp: CurrentTemp, iob_data_array: Array<IobTotal>, profile: OapsProfileAutoIsf, autosens_data: AutosensResult, meal_data: MealData,
        microBolusAllowed: Boolean, currentTime: Long, flatBGsDetected: Boolean, autoIsfMode: Boolean, loop_wanted_smb: String, profile_percentage: Int, smb_ratio: Double,
        smb_max_range_extension: Double, iob_threshold_percent: Int, activity_consoleLog: String, auto_isf_consoleError: MutableList<String>, auto_isf_consoleLog: MutableList<String>
    ): RT {
```

Replace the last parameter line and closing paren with:

```kotlin
        smb_max_range_extension: Double, iob_threshold_percent: Int, activity_consoleLog: String, auto_isf_consoleError: MutableList<String>, auto_isf_consoleLog: MutableList<String>,
        activity: ActivityState = ActivityState()
    ): RT {
```

4b. Replace the three preference reads (lines ~291-293):

```kotlin
        val activityRatio = preferences.get(DoubleKey.ActivityMonitorRatio)
        val stepActivityDetected = preferences.get(BooleanKey.ActivityMonitorStepsActive)
        val stepInactivityDetected = preferences.get(BooleanKey.ActivityMonitorStepsInactive)
```

with:

```kotlin
        // Activity result of this run, handed over by the plugin (not read back from the preferences)
        val activityRatio = activity.ratio
        val stepActivityDetected = activity.activityDetected
        val stepInactivityDetected = activity.inactivityDetected
```

4c. Check for remaining usages, then remove the now-unused imports:

```bash
rg -n "DoubleKey\.|BooleanKey\." plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt
```

If the only hits were 4b, delete `import app.aaps.core.keys.BooleanKey` and `import app.aaps.core.keys.DoubleKey`. Keep the `Preferences` import (constructor param stays).

- [ ] **Step 5: OpenAPSAutoISFPlugin.kt — invoke(): compute ActivityState, hand it over**

5a. Make the monitor result mutable (~line 302):

```kotlin
        var activityRatio = activityMonitor(isTempTarget, glucoseStatus.glucose, targetBg, hour)
```

5b. Drop the temp-target guard in the offset block (approved decision 1):

```kotlin
            if (useActivityTargetOffset && activityClass.targetBgOffsetMgdl > 0.0) {
```

(the `coerceAtMost(180.0)` caps stay).

5c. Replace the detection block inside `if (useActivityClassifier) {`:

old:

```kotlin
            stepActivityDetected = activityClass == ActivityClass.AEROBIC
            stepInactivityDetected = activityClass == ActivityClass.REST && activityRatio > 1
            smbCapFactor = activityClass.smbCapFactor
```

new:

```kotlin
            // Activity if the classifier or the step monitor sees it. When only the classifier sees it, use the
            // same ratio as full step activity. The ratio is then capped by autosens (activitySensitivityRatio).
            stepActivityDetected = activityClass == ActivityClass.AEROBIC || activityRatio < 1
            stepInactivityDetected = !stepActivityDetected && activityClass == ActivityClass.REST && activityRatio > 1
            if (activityClass == ActivityClass.AEROBIC && activityRatio >= 1) {
                activityRatio = defaultActivityRatio(preferences.get(DoubleKey.ActivityScaleFactor))
                preferences.put(DoubleKey.ActivityMonitorRatio, activityRatio)
            }
            smbCapFactor = activityClass.smbCapFactor
```

(the `else` branch `stepActivityDetected = activityRatio < 1` / `stepInactivityDetected = activityRatio > 1` / `smbCapFactor = 1.0` stays as is).

5d. Replace the preference puts + autoISF call (~lines 336-340):

old:

```kotlin
        preferences.put(BooleanKey.ActivityMonitorStepsActive, stepActivityDetected)
        preferences.put(BooleanKey.ActivityMonitorStepsInactive, stepInactivityDetected)
        if (autoIsfMode) {
            variableSensitivity = autoISF(profile)
        }
```

new:

```kotlin
        // Kept in the preferences only as the last known state; the calculation gets it directly below
        preferences.put(BooleanKey.ActivityMonitorStepsActive, stepActivityDetected)
        preferences.put(BooleanKey.ActivityMonitorStepsInactive, stepInactivityDetected)
        val activity = ActivityState(ratio = activityRatio, activityDetected = stepActivityDetected, inactivityDetected = stepInactivityDetected)
        if (autoIsfMode) {
            variableSensitivity = autoISF(profile, autosensResult.ratio, activity)
        }
```

(`autosensResult` is already in scope, fetched at ~line 276.)

5e. Replace the `if (autoIsfMode) { variableSensitivity = autoISF(profile) }` occurrence in `invoke()` only (there is exactly one such call site; `autoISF(` may also appear in the suspend fun definition — leave that).

- [ ] **Step 6: OpenAPSAutoISFPlugin.kt — rewrite autoISF() + add lastAutosensRatio()**

Replace the entire `suspend fun autoISF(profile: Profile): Double { ... }` (starts ~line 714) up to and including the dead autosens fetch that ends with `} else autosensResult.sensResult = "autosens disabled"` — everything from the signature line through the line before `val dura05: Double = glucose_status.duraISFminutes` — with:

```kotlin
    /**
     * AutoISF 3.2.1: one autosens value per run. invoke() hands over the ratio it already fetched,
     * together with the activity result of the run, so nothing is read back from the preferences here.
     * A null ratio (callers outside a run, like tests) falls back to the last autosens result.
     */
    suspend fun autoISF(profile: Profile, autosensRatio: Double? = null, activity: ActivityState = ActivityState()): Double {
        val autosensRatioOfRun = autosensRatio ?: lastAutosensRatio()
        val sens = profile.getProfileIsfMgdl()
        val glucose_status = glucoseStatusCalculatorAutoIsf.getGlucoseStatusData(allowOldData = false)

        val high_temptarget_raises_sensitivity = exerciseMode || highTemptargetRaisesSensitivity
        var target_bg = hardLimits.verifyHardLimits(profile.getTargetMgdl(), CoreUiStrings.temp_target_value, HardLimits.LIMIT_TARGET_BG)
        var isTempTarget = false
        persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())?.let { tempTarget ->
            isTempTarget = true
            target_bg = hardLimits.verifyHardLimits(tempTarget.target(), CoreUiStrings.temp_target_value, HardLimits.LIMIT_TEMP_TARGET_BG)
        }
        // Activity result of this run, handed over by invoke() (not read back from the preferences)
        val activityRatio = activity.ratio
        val stepActivityDetected = activity.activityDetected
        val stepInactivityDetected = activity.inactivityDetected
        var sensitivityRatio = 1.0
        val exerciseModeActive = high_temptarget_raises_sensitivity && isTempTarget && Constants.isAboveNormalTarget(target_bg)
        val resistanceModeActive = preferences.get(BooleanKey.ApsAutoIsfLowTtLowersSens) && isTempTarget && Constants.isBelowNormalTarget(target_bg)
        if (exerciseModeActive || resistanceModeActive) {
            val resistanceMax = min(1.5, preferences.get(DoubleKey.AutosensMax))
            val c = (getHalfBasalExerciseTargetMgdl() - normalTarget).toDouble()
            if (c * (c + target_bg - normalTarget) <= 0.0) {
                sensitivityRatio = resistanceMax
            } else {
                sensitivityRatio = c / (c + target_bg - normalTarget)
            }
            sensitivityRatio = min(sensitivityRatio, resistanceMax)
            sensitivityRatio = round(sensitivityRatio, 2)
        } else if (stepActivityDetected || stepInactivityDetected) {
            sensitivityRatio = activitySensitivityRatio(autosensRatioOfRun, activityRatio, stepActivityDetected, preferences.get(DoubleKey.AutosensMax))
        } else {
            sensitivityRatio = autosensRatioOfRun
        }
        // One return for both cases; it also tells the compiler that glucose_status is not null below.
        // (A second autosens lookup used to follow here. Its result was never used, so it is gone.)
        if (!usingDynamicIsf() || !autoIsfWeights || glucose_status == null) {
            consoleError.add("autoISF weights disabled in Preferences")
            consoleError.add("----------------------------------")
            consoleError.add("end AutoISF")
            consoleError.add("----------------------------------")
            return round(sens / sensitivityRatio, 1)
        }
```

Everything from `val dura05: Double = glucose_status.duraISFminutes` to the end of the old function stays byte-identical (the acce/bg/pp ISF section).

Then add the helper right after the closing brace of `autoISF`:

```kotlin
    /** The autosens ratio a run outside invoke() would see. Callers inside a run hand the ratio over instead. */
    private fun lastAutosensRatio(): Double {
        if (!constraintsChecker.isAutosensModeEnabled().value()) return 1.0
        return iobCobCalculator.getLastAutosensDataWithWaitForCalculationFinish("OpenAPSAutoISFPlugin")?.autosensResult?.ratio ?: 1.0
    }
```

Note: after Task 1 the old body has no calibration lines; the `skipWeights` var is gone (merged into the single `if` above). If any now-unused import remains (`AutosensResult` is still used by `invoke()`; `EventResetOpenAPSGui` still used by `invoke()`), verify with grep before removing anything.

- [ ] **Step 7: Sleep rule → 3.2.1 and version bump**

In `activityMonitor(...)` (~line 663) replace:

```kotlin
        if (useSleepState && (recentSteps5Minutes + recentSteps10Minutes + recentSteps15Minutes < recentSteps30Minutes) && now >= inactivity_idle_end) {
```

with:

```kotlin
        if (useSleepState && (recentSteps5Minutes + recentSteps10Minutes + recentSteps15Minutes == recentSteps30Minutes)) {
```

Keep the inner body unchanged (prod has no automationStateService — the setState line blaqone shows is theirs). `now` may become an unused parameter — leave the signature alone.

Bump `val autoIsfVersion = "3.2.0"` → `"3.2.1"` (locate with `rg -n "autoIsfVersion" plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt`).

- [ ] **Step 8: OpenAPSAutoISFPluginTest.kt — createPlugin() helper + 3 autosens-once tests**

8a. In `prepare()`, replace the whole inline `openAPSAutoISFPlugin = OpenAPSAutoISFPlugin( ... )` constructor call with `openAPSAutoISFPlugin = createPlugin()`, and add below `prepare()` (prod's ctor has extra fork params — `decimalFormatter` inside the calculator and the trailing `DynamicCarbRatioCalculator(), tddCalculator, insulin`):

```kotlin
    private fun createPlugin(
        calculator: GlucoseStatusCalculatorAutoIsf = GlucoseStatusCalculatorAutoIsf(aapsLogger, iobCobCalculator, dateUtil, decimalFormatter, deltaCalculator, preferences)
    ): OpenAPSAutoISFPlugin =
        OpenAPSAutoISFPlugin(
            aapsLogger, rxBus, constraintChecker, rh, profileFunction, profileUtil, config, activePlugin,
            iobCobCalculator, hardLimits, preferences, dateUtil, processedTbrEbData, persistenceLayer, glucoseStatusProvider,
            bgQualityCheck, notificationManager, determineBasalSMB, calculator, { apsResultProvider() }, ch,
            DynamicCarbRatioCalculator(), tddCalculator, insulin
        )
```

(If prod's actual ctor differs in an argument name, match prod's existing call — only the inline calculator moves into the `calculator` parameter.)

8b. Ensure these imports exist (add missing ones): `kotlinx.coroutines.runBlocking`, `org.mockito.kotlin.any`, `org.mockito.kotlin.mock`, `org.mockito.kotlin.never`, `org.mockito.kotlin.verify`, plus `app.aaps.core.keys.BooleanKey`, `app.aaps.core.keys.DoubleKey` (likely already present), and `app.aaps.core.interfaces.aps.GlucoseStatusAutoIsf` if not imported.

8c. Add the three tests (from blaqone `3936fc0ef6`):

```kotlin
    // The next three tests are from JetFoxy (PR #1 on blaqone/AAPS-autoISF), adapted to this branch.
    // autoISF() gets the autosens ratio of the run and must not read autosens a second time.

    @Test
    fun `autoISF with the run ratio does not read autosens again`() = runBlocking<Unit> {
        whenever(preferences.get(BooleanKey.ApsUseAutoIsfWeights)).thenReturn(true)
        whenever(preferences.get(DoubleKey.ApsAutoIsfMin)).thenReturn(0.7)
        whenever(preferences.get(DoubleKey.ApsAutoIsfMax)).thenReturn(1.5)
        whenever(preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)).thenReturn(2.0)
        whenever(preferences.get(DoubleKey.ApsAutoIsfBgBrakeWeight)).thenReturn(4.0)
        val calculator = mock<GlucoseStatusCalculatorAutoIsf>()
        whenever(calculator.getGlucoseStatusData(false)).thenReturn(
            GlucoseStatusAutoIsf(
                glucose = 90.0,
                bgAcceleration = 6.0,
                a0 = 90.3,
                a1 = 2.0,
                a2 = 3.0,
                corrSqu = 0.95
            )
        )
        val plugin = createPlugin(calculator)

        val result = plugin.autoISF(effectiveProfile, autosensRatio = 0.8)

        assertThat(result).isEqualTo(plugin.round(effectiveProfile.getProfileIsfMgdl() / 1.5, 1))
        assertThat(result).isNotEqualTo(plugin.round(effectiveProfile.getProfileIsfMgdl() / 0.8, 1))
        verify(iobCobCalculator, never()).getLastAutosensDataWithWaitForCalculationFinish(any())
    }

    @Test
    fun `autoISF without glucose status keeps the early return without reading autosens`() = runBlocking<Unit> {
        whenever(preferences.get(BooleanKey.ApsUseAutoIsfWeights)).thenReturn(true)
        val calculator = mock<GlucoseStatusCalculatorAutoIsf>()
        whenever(calculator.getGlucoseStatusData(false)).thenReturn(null)
        val plugin = createPlugin(calculator)

        val result = plugin.autoISF(effectiveProfile, autosensRatio = 0.8)

        assertThat(result).isEqualTo(plugin.round(effectiveProfile.getProfileIsfMgdl() / 0.8, 1))
        verify(iobCobCalculator, never()).getLastAutosensDataWithWaitForCalculationFinish(any())
    }

    @Test
    fun `autoISF with weights off keeps the supplied ratio without reading autosens`() = runBlocking<Unit> {
        whenever(preferences.get(BooleanKey.ApsUseAutoIsfWeights)).thenReturn(false)
        val calculator = mock<GlucoseStatusCalculatorAutoIsf>()
        whenever(calculator.getGlucoseStatusData(false)).thenReturn(GlucoseStatusAutoIsf(glucose = 90.0))

        val result = createPlugin(calculator).autoISF(effectiveProfile, autosensRatio = 0.8)

        assertThat(result).isWithin(0.05).of(effectiveProfile.getProfileIsfMgdl() / 0.8)
        verify(iobCobCalculator, never()).getLastAutosensDataWithWaitForCalculationFinish(any())
    }
```

Adaptation notes: `decimalFormatter` is prod's extra calculator ctor arg (see 8a). If a test NPEs inside the weights math, stub the missing preference the same pattern (`whenever(preferences.get(...))`) rather than loosening the assertion. `plugin.round(...)` exists on prod (`fun round(value: Double, digits: Int)` at ~line 619).

- [ ] **Step 9: Compile and run the AutoISF test suite**

```bash
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :plugins:aps:testAndroidHostTest --tests '*AutoISF*' --configure-on-demand
```

Expected: PASS, including `DetermineBasalAutoISFTest` (it calls `determine_basal(...)` without the new param — the default covers it).

- [ ] **Step 10: Fork-hunk check**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 diff plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt | head -80
```

Read the diff: only the signature line, the three activity lines, and the import cleanup may appear. No DynamicCR/exercise/SmbIntervalGate hunks.

- [ ] **Step 11: Commit**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 add plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/ActivitySensitivity.kt plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPSAutoISF/ActivitySensitivityTest.kt
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 commit -m "feat(autoisf): algorithm review-hardening + 3.2.1 (one autosens per run, option C, temp-target offset)" -- plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/ActivitySensitivity.kt plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPSAutoISF/ActivitySensitivityTest.kt plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPluginTest.kt
```

---

### Task 3: C4 — TriggerIobTH test + lenient comparator parse

Evidence: prod already has `ActionAutoisfEnable/Disable`, `ActionSetAcceWeight`, `ActionSetIobTH`, `TriggerBgAcceWeight`, `TriggerIobTH`, factory/editor/string/test coverage — with JSON fields identical to blaqone and AAPS 3.4.2.6 (`"weight"`, `"percentage"`, `"acce_weight"`, `"iobTH_percent"`, `"comparator"`). Keep prod's versions (they add UserEntryLogger lines). Gaps vs blaqone: no `TriggerIobTHTest`, and both triggers crash on malformed `comparator` JSON (`Compare.valueOf(...!!)`).

**Files:**
- Create: `plugins/automation/src/androidHostTest/kotlin/app/aaps/plugins/automation/triggers/TriggerIobTHTest.kt`
- Modify: `plugins/automation/src/commonMain/kotlin/app/aaps/plugins/automation/triggers/TriggerBgAcceWeight.kt`
- Modify: `plugins/automation/src/commonMain/kotlin/app/aaps/plugins/automation/triggers/TriggerIobTH.kt`

- [ ] **Step 1: Lenient comparator parse in both triggers**

In each `fromJSON`, replace the line

```kotlin
        comparator.setValue(Comparator.Compare.valueOf(d.lenientStringOrNull("comparator")!!))
```

with:

```kotlin
        // A broken comparator in an imported event keeps the default instead of crashing
        d.lenientStringOrNull("comparator")?.let { name ->
            Comparator.Compare.entries.firstOrNull { it.name == name }?.let { comparator.setValue(it) }
        }
```

Verify both hits first:

```bash
rg -n 'Compare.valueOf\(d.lenientStringOrNull' plugins/automation/src/commonMain/kotlin/app/aaps/plugins/automation/triggers/TriggerBgAcceWeight.kt plugins/automation/src/commonMain/kotlin/app/aaps/plugins/automation/triggers/TriggerIobTH.kt
```

Expected: exactly 2 hits (if one file already differs, port the same intent onto its actual line).

- [ ] **Step 2: Create TriggerIobTHTest.kt (adapted from blaqone's TriggerAutoIsfTest; prod's field is `iobTHpercent`, a `mutableStateOf(100)`)**

```kotlin
package app.aaps.plugins.automation.triggers

import app.aaps.core.keys.IntKey
import app.aaps.plugins.automation.elements.Comparator
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.skyscreamer.jsonassert.JSONAssert

/** AutoISF fork: the iobTH trigger, same JSON as AutoISF 3.2.1. */
class TriggerIobTHTest : TriggerTestBase() {

    @Test fun `iobTH trigger compares the current iobTH percent`() = runTest {
        whenever(preferences.get(IntKey.ApsAutoIsfIobThPercent)).thenReturn(70)
        val t = TriggerIobTH(triggerDeps).also { it.iobTHpercent.value = 80; it.comparator.value = Comparator.Compare.IS_LESSER }
        assertThat(t.shouldRun()).isTrue()
        t.comparator.value = Comparator.Compare.IS_GREATER
        assertThat(t.shouldRun()).isFalse()
    }

    @Test fun `JSON is the one of AutoISF 3_2_1`() {
        val t = TriggerIobTH(triggerDeps).also { it.iobTHpercent.value = 60; it.comparator.value = Comparator.Compare.IS_EQUAL }
        JSONAssert.assertEquals("""{"iobTH_percent":60,"comparator":"IS_EQUAL"}""", t.dataJSON().toString(), true)
        val back = TriggerIobTH(triggerDeps).fromJSON(t.dataJSON().toString()) as TriggerIobTH
        assertThat(back.iobTHpercent.value).isEqualTo(60)
        assertThat(back.comparator.value).isEqualTo(Comparator.Compare.IS_EQUAL)
    }
}
```

(Prod's `TriggerIobTH.dataJSON()` returns a kotlinx `JsonObject` — `toString()` is the JSON; this matches what the existing `TriggerBgAcceWeightTest` does.)

- [ ] **Step 3: Run the automation trigger tests**

```bash
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :plugins:automation:testAndroidHostTest --tests '*TriggerIobTH*' --tests '*TriggerBgAcceWeight*' --tests '*ActionAutoisf*' --tests '*ActionSetAcceWeight*' --tests '*ActionSetIobTH*' --configure-on-demand
```

Expected: PASS.

- [ ] **Step 4: Commit**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 add plugins/automation/src/androidHostTest/kotlin/app/aaps/plugins/automation/triggers/TriggerIobTHTest.kt
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 commit -m "test(automation): TriggerIobTH round-trip + lenient comparator parse" -- plugins/automation/src/androidHostTest/kotlin/app/aaps/plugins/automation/triggers/TriggerIobTHTest.kt plugins/automation/src/commonMain/kotlin/app/aaps/plugins/automation/triggers/TriggerBgAcceWeight.kt plugins/automation/src/commonMain/kotlin/app/aaps/plugins/automation/triggers/TriggerIobTH.kt
```

---

### Task 4: C5 — scenes: AutoISF settings with revert ⚠ SAFETY

blaqone `3e3a0a45ca`. A scene can change AutoISF settings; the previous values are captured before activation, persisted, and restored at scene end (manual `deactivate()` or `onExpiry()`). Wizard/editor UI is phase 2.

**Files:**
- Modify: `core/data/src/commonMain/kotlin/app/aaps/core/data/model/SceneAction.kt`
- Modify: `core/data/src/commonMain/kotlin/app/aaps/core/data/model/ActiveSceneState.kt`
- Modify: `core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/SceneSerializer.kt`
- Modify: `implementation/src/commonMain/kotlin/app/aaps/implementation/scenes/ActiveSceneManager.kt`
- Modify: `implementation/src/commonMain/kotlin/app/aaps/implementation/scenes/SceneExecutor.kt`
- Modify: `core/ui/src/androidMain/res/values/strings.xml`
- Test: `core/objects/src/androidHostTest/kotlin/app/aaps/core/objects/extensions/SceneSerializerTest.kt`
- Test: `implementation/src/androidHostTest/kotlin/app/aaps/implementation/scenes/SceneExecutorTest.kt`

- [ ] **Step 1: SceneAction.AutoIsfSettings — append to the sealed class (after `CarePortalEvent`)**

```kotlin
    /**
     * AutoISF fork: change AutoISF settings while the scene runs. Each value that is null stays as it is.
     * At the end of the scene the previous values come back, like [SmbToggle].
     */
    data class AutoIsfSettings(
        val enabled: Boolean? = null,
        val acceWeight: Double? = null,
        val iobThPercent: Int? = null
    ) : SceneAction() {
        val changesSomething: Boolean get() = enabled != null || acceWeight != null || iobThPercent != null
        companion object {
            const val ACCE_WEIGHT_MIN = 0.0
            const val ACCE_WEIGHT_MAX = 1.0
            const val IOB_TH_MIN = 10
            const val IOB_TH_MAX = 100
        }
    }
```

- [ ] **Step 2: ActiveSceneState — prior state field**

After the `priorSmb` field add:

```kotlin
    /** AutoISF fork: the AutoISF settings as they were before the scene, so the end can restore them. */
    val priorAutoIsf: AutoIsfPrior? = null,
```

and add the nested class next to the other nested data classes:

```kotlin
    data class AutoIsfPrior(val enabled: Boolean? = null, val acceWeight: Double? = null, val iobThPercent: Int? = null)
```

- [ ] **Step 3: SceneSerializer — encode + decode**

3a. Add the import after `import app.aaps.core.utils.lenientDoubleOrNull`:

```kotlin
import app.aaps.core.utils.lenientIntOrNull
```

3b. In `toJsonArray`'s `when`, after the `is SceneAction.LoopModeChange -> { ... }` block, add:

```kotlin
                        is SceneAction.AutoIsfSettings -> {
                            put("type", "autoisf_settings")
                            action.enabled?.let { put("enabled", it) }
                            action.acceWeight?.let { put("acceWeight", it) }
                            action.iobThPercent?.let { put("iobThPercent", it) }
                        }
```

3c. In `toSceneActions`' `when (type)`, after the `"profile_switch" -> ...` branch, add:

```kotlin
            "autoisf_settings" -> SceneAction.AutoIsfSettings(
                enabled = obj.lenientBooleanOrNull("enabled"),
                acceWeight = obj.lenientDoubleOrNull("acceWeight")?.coerceIn(SceneAction.AutoIsfSettings.ACCE_WEIGHT_MIN, SceneAction.AutoIsfSettings.ACCE_WEIGHT_MAX),
                iobThPercent = obj.lenientIntOrNull("iobThPercent")?.coerceIn(SceneAction.AutoIsfSettings.IOB_TH_MIN, SceneAction.AutoIsfSettings.IOB_TH_MAX)
            )
```

- [ ] **Step 4: ActiveSceneManager — persist/restore priorAutoIsf**

4a. In `persistActiveState(...)`, after the `priorSmb` JSON write, add:

```kotlin
        state.priorAutoIsf?.let { prior ->
            put("priorAutoIsf", buildJsonObject {
                prior.enabled?.let { put("enabled", it) }
                prior.acceWeight?.let { put("acceWeight", it) }
                prior.iobThPercent?.let { put("iobThPercent", it) }
            })
        }
```

4b. In the restore function, after the `priorSmb = ...` read, add:

```kotlin
        priorAutoIsf = (json["priorAutoIsf"] as? JsonObject)?.let { prior ->
            ActiveSceneState.AutoIsfPrior(
                enabled = prior.booleanOrNull("enabled"),
                acceWeight = prior.primitiveOrNull("acceWeight")?.content?.toDoubleOrNull(),
                iobThPercent = prior.primitiveOrNull("iobThPercent")?.content?.toIntOrNull()
            )
        },
```

(Use exactly the same JSON helpers the neighboring `priorSmb` lines use — if it reads `primitiveOrNull("smbEnabled")?.content?.toBooleanStrictOrNull()`, mirror that style.)

- [ ] **Step 5: SceneExecutor — capture, execute, revert, lines**

5a. Imports: after `import app.aaps.core.keys.BooleanKey` add:

```kotlin
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
```

5b. In `buildSceneLines` replace:

```kotlin
        scene.actions.forEach { add(ConfirmationLine(ConfirmationRole.NORMAL, sceneActionLine(it))) }
```

with:

```kotlin
        scene.actions.forEach { action ->
            // AutoISF settings: one line per changed value, like the other actions have one line each
            if (action is SceneAction.AutoIsfSettings) autoIsfLines(action).forEach { add(ConfirmationLine(ConfirmationRole.NORMAL, it)) }
            else add(ConfirmationLine(ConfirmationRole.NORMAL, sceneActionLine(action)))
        }
```

5c. In `sceneActionLine`'s `when`, after the `CarePortalEvent` branch add the branch and the helper:

```kotlin
        is SceneAction.AutoIsfSettings -> autoIsfLines(action).joinToString("\n")
```

```kotlin
    private fun autoIsfLines(action: SceneAction.AutoIsfSettings): List<String> = buildList {
        action.enabled?.let { add(if (it) rh.gs(CoreUiStrings.scene_action_autoisf_on) else rh.gs(CoreUiStrings.scene_action_autoisf_off)) }
        action.acceWeight?.let { add(rh.gs(CoreUiStrings.scene_action_acce_weight, it)) }
        action.iobThPercent?.let { add(rh.gs(CoreUiStrings.scene_action_iobth, it)) }
    }
```

5d. In `activate(...)`, after `val priorSmb = capturePriorSmb(scene)` add:

```kotlin
        // AutoISF fork: the same for the AutoISF settings a scene changes
        val priorAutoIsf = capturePriorAutoIsf(scene)
```

and in the `ActiveSceneState(...)` construction, after `priorSmb = priorSmb,` add `priorAutoIsf = priorAutoIsf,`.

5e. In the expiry/manual-end revert loop, replace:

```kotlin
            if (action is SceneAction.SmbToggle || action is SceneAction.ProfileSwitch) {
```

with:

```kotlin
            // AutoISF settings are preferences without a duration model too, like SMB
            if (action is SceneAction.SmbToggle || action is SceneAction.ProfileSwitch || action is SceneAction.AutoIsfSettings) {
```

5f. Before `private fun capturePriorSmb(...)` add:

```kotlin
    /** AutoISF fork: the AutoISF settings the scene changes, as they are now, so the end can restore them. */
    private fun capturePriorAutoIsf(scene: Scene): ActiveSceneState.AutoIsfPrior? {
        val action = scene.actions.filterIsInstance<SceneAction.AutoIsfSettings>().firstOrNull() ?: return null
        return ActiveSceneState.AutoIsfPrior(
            enabled = action.enabled?.let { preferences.get(BooleanKey.ApsUseAutoIsfWeights) },
            acceWeight = action.acceWeight?.let { preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight) },
            iobThPercent = action.iobThPercent?.let { preferences.get(IntKey.ApsAutoIsfIobThPercent) }
        )
    }
```

5g. In `executeAction`'s `when`, between the `SmbToggle` and `LoopModeChange` branches, add:

```kotlin
                is SceneAction.AutoIsfSettings -> {
                    action.enabled?.let { preferences.put(BooleanKey.ApsUseAutoIsfWeights, it) }
                    action.acceWeight?.let {
                        preferences.put(
                            DoubleKey.ApsAutoIsfBgAccelWeight,
                            it.coerceIn(SceneAction.AutoIsfSettings.ACCE_WEIGHT_MIN, SceneAction.AutoIsfSettings.ACCE_WEIGHT_MAX)
                        )
                    }
                    action.iobThPercent?.let {
                        preferences.put(
                            IntKey.ApsAutoIsfIobThPercent,
                            it.coerceIn(SceneAction.AutoIsfSettings.IOB_TH_MIN, SceneAction.AutoIsfSettings.IOB_TH_MAX)
                        )
                    }
                    SceneExecutionResult.ActionResult(action, success = true)
                }
```

5h. In `revertAction`'s `when`, between its `SmbToggle` and `LoopModeChange` branches, add:

```kotlin
                is SceneAction.AutoIsfSettings -> {
                    state.priorAutoIsf?.let { prior ->
                        prior.enabled?.let { preferences.put(BooleanKey.ApsUseAutoIsfWeights, it) }
                        prior.acceWeight?.let { preferences.put(DoubleKey.ApsAutoIsfBgAccelWeight, it) }
                        prior.iobThPercent?.let { preferences.put(IntKey.ApsAutoIsfIobThPercent, it) }
                    }
                    SceneExecutionResult.ActionResult(action, success = true)
                }
```

- [ ] **Step 6: Strings — core/ui strings.xml, before `</resources>`**

```xml
    <string name="scene_action_autoisf_on">AutoISF on</string>
    <string name="scene_action_autoisf_off">AutoISF off</string>
    <string name="scene_action_acce_weight" comment="%1$.2f = BG acceleration ISF weight, 0 to 1. Example: acce weight 0.20">acce weight %1$.2f</string>
    <string name="scene_action_iobth" comment="%1$d = iobTH in percent of max IOB. Example: iobTH 70 %">iobTH %1$d %%</string>
    <string name="scene_revert_autoisf">AutoISF settings go back to the values before the scene</string>
```

NOT blaqone's `scene_wizard_autoisf_*` / `scene_editor_*` entries — those are the phase-2 wizard UI.

- [ ] **Step 7: SceneSerializerTest — add the round-trip test before the final closing brace**

```kotlin
    // AutoISF fork: the AutoISF action keeps exactly the values it changes, and nothing else
    @Test
    fun autoIsfSettings_roundTrip() {
        val scene = Scene(
            id = "autoisf-1",
            name = "Sport",
            actions = listOf(
                SceneAction.AutoIsfSettings(enabled = false, acceWeight = 0.15, iobThPercent = 60),
                SceneAction.AutoIsfSettings(iobThPercent = 80)
            )
        )
        val restored = listOf(scene).toJson().toScenes()[0]
        assertThat(restored.actions[0]).isEqualTo(SceneAction.AutoIsfSettings(enabled = false, acceWeight = 0.15, iobThPercent = 60))
        assertThat(restored.actions[1]).isEqualTo(SceneAction.AutoIsfSettings(iobThPercent = 80))
    }
```

- [ ] **Step 8: SceneExecutorTest — imports + autoIsfScene + 3 tests**

8a. Add imports (near the other `app.aaps.core.*` imports): `app.aaps.core.keys.BooleanKey`, `app.aaps.core.keys.DoubleKey`, `app.aaps.core.keys.IntKey`. (`argumentCaptor`, `eq`, `never`, `verify`, `runBlocking`, `T`, `ActiveSceneState` are already imported.)

8b. Before the final closing brace of the class add:

```kotlin
    // ---------------------------------------------------------------------------------------------
    // AutoISF fork: AutoISF settings in a scene are set at the start and come back at the end
    // ---------------------------------------------------------------------------------------------

    private val autoIsfScene = Scene(
        id = "s3",
        name = "Sport",
        defaultDurationMinutes = 0,
        actions = listOf(SceneAction.AutoIsfSettings(enabled = false, iobThPercent = 60))
    )

    @Test fun `a scene sets the AutoISF settings and remembers the old ones`() = runBlocking {
        whenever(preferences.get(BooleanKey.ApsUseAutoIsfWeights)).thenReturn(true)
        whenever(preferences.get(IntKey.ApsAutoIsfIobThPercent)).thenReturn(100)

        sut.activate(autoIsfScene, durationMinutes = 0)

        verify(preferences).put(BooleanKey.ApsUseAutoIsfWeights, false)
        verify(preferences).put(IntKey.ApsAutoIsfIobThPercent, 60)
        // the acce weight is not part of the scene, so it is not touched
        verify(preferences, never()).put(eq(DoubleKey.ApsAutoIsfBgAccelWeight), any<Double>())
        val state = argumentCaptor<ActiveSceneState>()
        verify(activeSceneManager).setActive(state.capture())
        assertThat(state.firstValue.priorAutoIsf).isEqualTo(ActiveSceneState.AutoIsfPrior(enabled = true, iobThPercent = 100))
    }

    @Test fun `ending the scene brings the AutoISF settings back`() = runBlocking {
        whenever(activeSceneManager.getActiveState()).thenReturn(
            ActiveSceneState(
                scene = autoIsfScene, activatedAt = 1000L, durationMs = 0L,
                priorAutoIsf = ActiveSceneState.AutoIsfPrior(enabled = true, iobThPercent = 100)
            )
        )

        sut.deactivate()

        verify(preferences).put(BooleanKey.ApsUseAutoIsfWeights, true)
        verify(preferences).put(IntKey.ApsAutoIsfIobThPercent, 100)
    }

    @Test fun `the end of a timed scene brings the AutoISF settings back too`() = runBlocking {
        whenever(activeSceneManager.getActiveState()).thenReturn(
            ActiveSceneState(
                scene = autoIsfScene, activatedAt = 1000L, durationMs = T.mins(30).msecs(),
                priorAutoIsf = ActiveSceneState.AutoIsfPrior(enabled = true, iobThPercent = 100)
            )
        )

        sut.onExpiry()

        verify(preferences).put(BooleanKey.ApsUseAutoIsfWeights, true)
        verify(preferences).put(IntKey.ApsAutoIsfIobThPercent, 100)
    }
```

(If prod's `activate`/`deactivate`/`onExpiry` signatures or the `getActiveState()` stubbing differ from blaqone's, mirror how the existing SMB revert tests in the same file call them.)

- [ ] **Step 9: Compile and test**

```bash
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :core:data:compileDebugKotlin :core:objects:compileDebugKotlin --configure-on-demand
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :core:objects:testAndroidHostTest --tests '*SceneSerializer*' --configure-on-demand
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :implementation:testAndroidHostTest --tests '*SceneExecutor*' --tests '*ActiveSceneManager*' --configure-on-demand
```

Expected: PASS.

- [ ] **Step 10: Commit**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 commit -m "feat(scenes): AutoISF settings action with revert" -- core/data/src/commonMain/kotlin/app/aaps/core/data/model/SceneAction.kt core/data/src/commonMain/kotlin/app/aaps/core/data/model/ActiveSceneState.kt core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/SceneSerializer.kt core/objects/src/androidHostTest/kotlin/app/aaps/core/objects/extensions/SceneSerializerTest.kt implementation/src/commonMain/kotlin/app/aaps/implementation/scenes/ActiveSceneManager.kt implementation/src/commonMain/kotlin/app/aaps/implementation/scenes/SceneExecutor.kt implementation/src/androidHostTest/kotlin/app/aaps/implementation/scenes/SceneExecutorTest.kt core/ui/src/androidMain/res/values/strings.xml
```

---

### Task 5: C2 — fixed CGM correction (slope and offset) ⚠ SAFETY, inert by default

blaqone `45bc5ddb03`. Applies to every value arriving through the xDrip intake (Juggluco-via-xDrip included): stored value = `value × slope + offset`. Defaults 1.0 / 0.0 are a no-op. Slope clamped 0.5–1.5, offset clamped ±50, result floor 40 mg/dL, `value == 0` passes through. When the value changed and xDrip sent no raw, the received value is kept as `raw`.

**Files:**
- Create: `plugins/source/src/commonMain/kotlin/app/aaps/plugins/source/BgSlopeOffset.kt`
- Create: `plugins/source/src/androidHostTest/kotlin/app/aaps/plugins/source/BgSlopeOffsetTest.kt`
- Modify: `core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt`
- Modify: `core/keys/src/androidMain/res/values/strings.xml`
- Modify: `plugins/source/src/androidMain/kotlin/app/aaps/plugins/source/XdripSourcePlugin.kt`
- Modify: `plugins/source/src/androidHostTest/kotlin/app/aaps/plugins/source/XdripSourceWorkerTest.kt`
- Modify: `app/src/testFull/resources/prefs-schema.txt`

- [ ] **Step 1: Create BgSlopeOffset.kt (verbatim)**

```kotlin
package app.aaps.plugins.source

/** AutoISF fork: the fixed CGM correction is only value x slope + offset, nothing else. */
object BgSlopeOffset {
    const val SLOPE_MIN = 0.5
    const val SLOPE_MAX = 1.5
    const val OFFSET_MIN_MGDL = -50.0
    const val OFFSET_MAX_MGDL = 50.0
    /** A correction must never fake a value below what a real sensor can report. */
    const val LOWEST_RESULT_MGDL = 40.0

    fun isActive(slope: Double, offset: Double): Boolean = slope != 1.0 || offset != 0.0

    fun apply(valueMgdl: Double, slope: Double, offset: Double): Double {
        if (valueMgdl <= 0.0 || !isActive(slope, offset)) return valueMgdl
        val safeSlope = slope.coerceIn(SLOPE_MIN, SLOPE_MAX)
        val safeOffset = offset.coerceIn(OFFSET_MIN_MGDL, OFFSET_MAX_MGDL)
        return max(LOWEST_RESULT_MGDL, valueMgdl * safeSlope + safeOffset)
    }
}
```

(If the file ends up importing `kotlin.math.max`, add that import; otherwise `max` may resolve via the existing imports of the module — compile will tell.)

- [ ] **Step 2: Create BgSlopeOffsetTest.kt (verbatim)**

```kotlin
package app.aaps.plugins.source

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** AutoISF fork: the fixed CGM correction is only value x slope + offset, nothing else. */
class BgSlopeOffsetTest {

    @Test fun `default settings leave the value exactly as it is`() {
        assertThat(BgSlopeOffset.apply(123.0, slope = 1.0, offset = 0.0)).isEqualTo(123.0)
        assertThat(BgSlopeOffset.isActive(1.0, 0.0)).isFalse()
    }

    @Test fun `offset and slope are applied`() {
        // sensor reads 30 mg/dL too low
        assertThat(BgSlopeOffset.apply(90.0, slope = 1.0, offset = 30.0)).isEqualTo(120.0)
        assertThat(BgSlopeOffset.apply(100.0, slope = 1.1, offset = -5.0)).isWithin(1e-9).of(105.0)
    }

    @Test fun `limits are kept`() {
        // slope and offset outside the allowed range are clamped, the result is never below 40
        assertThat(BgSlopeOffset.apply(100.0, slope = 3.0, offset = 0.0)).isEqualTo(150.0)
        assertThat(BgSlopeOffset.apply(100.0, slope = 1.0, offset = -90.0)).isEqualTo(50.0)
        assertThat(BgSlopeOffset.apply(60.0, slope = 0.5, offset = -50.0)).isEqualTo(40.0)
    }

    @Test fun `no value stays no value`() {
        assertThat(BgSlopeOffset.apply(0.0, slope = 1.0, offset = 30.0)).isEqualTo(0.0)
    }
}
```

- [ ] **Step 3: New keys — DoubleKey.kt, insert directly before the `ApsAutoIsfBgAccelWeight` entry**

```kotlin
    // AutoISF fork: fixed correction of xDrip CGM values, value x slope + offset. Only slope and offset, no smoothing.
    BgSourceCorrectionSlope(
        key = "bgsource_correction_slope", defaultValue = 1.0, min = 0.5, max = 1.5,
        title = KeysStrings.pref_title_bg_correction_slope, summary = KeysStrings.pref_summary_bg_correction_slope,
        unitType = UnitType.DOUBLE_2, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
    BgSourceCorrectionOffset(
        key = "bgsource_correction_offset", defaultValue = 0.0, min = -50.0, max = 50.0,
        title = KeysStrings.pref_title_bg_correction_offset, summary = KeysStrings.pref_summary_bg_correction_offset,
        unitType = UnitType.DOUBLE, sync = SyncSpec(SyncChannel.Cold, SyncDirection.Bidirectional)
    ),
```

Match the argument style of the neighboring `ApsAutoIsfBgAccelWeight` entry (named args vs positional) if it differs.

- [ ] **Step 4: Strings — core/keys values/strings.xml, after the `pref_title_bg_accel_weight` line (NO parabola strings — phase 2)**

```xml
    <string name="pref_title_bg_correction">CGM correction (slope and offset)</string>
    <string name="pref_title_bg_correction_slope">CGM correction: slope</string>
    <string name="pref_summary_bg_correction_slope">Only a fixed correction, no calibration and no smoothing: every value that comes in through xDrip (also Juggluco) is stored as value × slope + offset. 1.00 = no change. Smoothing stays with the smoothing plugin (UKF). Always applies, whatever APS algorithm is active, and also shows in Nightscout. Changes the BG the loop doses on.</string>
    <string name="pref_title_bg_correction_offset">CGM correction: offset (mg/dL)</string>
    <string name="pref_summary_bg_correction_offset">Only a fixed correction, no calibration and no smoothing: added to every value that comes in through xDrip (also Juggluco) after the slope, in mg/dL (−50 to +50). 0 = no change. Example: the sensor reads 30 mg/dL too low, offset +30. Always applies, whatever APS algorithm is active. Changes the BG the loop doses on.</string>
```

- [ ] **Step 5: XdripSourcePlugin.kt — screen + correction in processBundle**

5a. Ensure imports (add missing): `app.aaps.core.keys.DoubleKey`, `app.aaps.core.ui.compose.preference.PreferenceSubScreenDef`. (`BgSlopeOffset` is the same package — no import.)

5b. Add after the plugin class header (the existing `bg_source_with_sensor_settings` screen may already exist — if it does, add the two `DoubleKey` entries to its item list instead of overriding):

```kotlin
    // AutoISF fork: the base settings plus the fixed CGM correction (slope and offset, no smoothing)
    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "bg_source_with_sensor_settings",
        title = TextRef.AndroidRes(R.string.source_xdrip),
        items = listOf(
            BooleanKey.BgSourceUploadToNs,
            BooleanKey.BgSourceCreateSensorChange,
            DoubleKey.BgSourceCorrectionSlope,
            DoubleKey.BgSourceCorrectionOffset
        ),
        icon = IcXDrip
    )
```

5c. In `processBundle`, rework the value extraction (prod currently reads `EXTRA_BG_ESTIMATE` straight into the GV). Locate the block, then apply:

```kotlin
            val received = round(bundle.getDouble(Intents.EXTRA_BG_ESTIMATE, 0.0))
            val receivedRaw = round(bundle.getDouble(Intents.EXTRA_RAW, 0.0))
            val slope = preferences.get(DoubleKey.BgSourceCorrectionSlope)
            val offset = preferences.get(DoubleKey.BgSourceCorrectionOffset)
            val corrected = BgSlopeOffset.apply(received, slope, offset)
            if (corrected != received) aapsLogger.debug(LTag.BGSOURCE, "CGM correction: $received x $slope + $offset = $corrected mg/dL")
```

and in the `GV(...)` construction use `value = corrected` and

```kotlin
                raw = if (corrected != received && receivedRaw == 0.0) received else receivedRaw,
```

(preserving prod's other GV fields — timestamp, sourceSensor, trendArrow — exactly as they are; only `value` and `raw` change). Match prod's existing variable naming/rounding idiom in that block.

- [ ] **Step 6: XdripSourceWorkerTest — stub the new keys**

In `setupMock()`, after `whenever(workerParameters.inputData).thenReturn(workDataOf())` add:

```kotlin
        // AutoISF fork: CGM correction at its defaults, values pass through unchanged
        whenever(preferences.get(DoubleKey.BgSourceCorrectionSlope)).thenReturn(1.0)
        whenever(preferences.get(DoubleKey.BgSourceCorrectionOffset)).thenReturn(0.0)
```

plus the `app.aaps.core.keys.DoubleKey` import.

- [ ] **Step 7: prefs-schema.txt — two lines after `bgBrake_ISF_weight|DoubleKey|true` (alphabetical)**

```bash
sed -i '' '/^bgBrake_ISF_weight|DoubleKey|true$/a\
bgsource_correction_offset|DoubleKey|true\
bgsource_correction_slope|DoubleKey|true' app/src/testFull/resources/prefs-schema.txt
```

- [ ] **Step 8: Compile and test**

```bash
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :core:keys:compileKotlinAndroid :plugins:source:compileDebugKotlin --configure-on-demand
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :plugins:source:testAndroidHostTest --tests '*BgSlopeOffset*' --tests '*XdripSource*' --configure-on-demand
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :app:testFullDebugUnitTest --tests '*PreferenceKeySnapshot*' --tests '*RawPreferenceStoreScan*' --configure-on-demand
```

Expected: PASS (all existing XdripSourceWorkerTest cases keep passing — defaults are a no-op).

- [ ] **Step 9: Commit**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 add plugins/source/src/commonMain/kotlin/app/aaps/plugins/source/BgSlopeOffset.kt plugins/source/src/androidHostTest/kotlin/app/aaps/plugins/source/BgSlopeOffsetTest.kt
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 commit -m "feat(source): fixed CGM correction slope and offset on the xDrip intake" -- plugins/source/src/commonMain/kotlin/app/aaps/plugins/source/BgSlopeOffset.kt plugins/source/src/androidHostTest/kotlin/app/aaps/plugins/source/BgSlopeOffsetTest.kt core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt core/keys/src/androidMain/res/values/strings.xml plugins/source/src/androidMain/kotlin/app/aaps/plugins/source/XdripSourcePlugin.kt plugins/source/src/androidHostTest/kotlin/app/aaps/plugins/source/XdripSourceWorkerTest.kt app/src/testFull/resources/prefs-schema.txt
```

---

### Task 6: Final verification, audit, report

- [ ] **Step 1: Full compile**

```bash
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :app:compileFullDebugKotlin --configure-on-demand
```

Expected: BUILD SUCCESSFUL.

- [ ] **Step 2: Phase-2 exclusion audit (nothing leaked in)**

```bash
rg -n "ApsAutoIsfParabola|parabolaSourceLine|ParabolaFit|LoopStatusLine|scene_wizard_autoisf|scene_editor_change_autoisf|AutoIsfAutomationLimits|autoisf_parabola" plugins core implementation app --glob '!**/bin/main/**' --glob '!**/build/**' | grep -v docs/
```

Expected: no hits (all phase-2 identifiers).

```bash
rg -n "FslCal|fslCal|fsl_exp1|calibrationStopsSMB" plugins core app --glob '!**/bin/main/**' --glob '!**/build/**'
```

Expected: no hits (C3 complete).

- [ ] **Step 3: Fork-hunk / WIP audit**

```bash
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 status --short | head -40
git -C /Users/jetcat/Projects/Dia/AndroidAPS-merge8 diff --stat 9a5783a36f..HEAD
```

Read the full file list: only the files named in this plan may appear in the commits; `NoiseAdaptiveKalmanSmoothingPlugin.kt` / `NoiseAdaptiveKalmanSmoothingTest.kt` must still be uncommitted WIP in `status`, not in any commit.

- [ ] **Step 4: Re-run the five module suites once each**

```bash
/Users/jetcat/Projects/Dia/AndroidAPS-merge8/gradlew -p /Users/jetcat/Projects/Dia/AndroidAPS-merge8 :plugins:aps:testAndroidHostTest --tests '*AutoISF*' :plugins:automation:testAndroidHostTest --tests '*IobTH*' --tests '*AcceWeight*' :core:objects:testAndroidHostTest --tests '*SceneSerializer*' :plugins:source:testAndroidHostTest --tests '*XdripSource*' --tests '*BgSlopeOffset*' :implementation:testAndroidHostTest --tests '*Scene*' --configure-on-demand
```

Expected: PASS. (If the combined invocation is rejected, run the five module invocations separately.)

- [ ] **Step 5: Report (no push, no "complete" claim)**

Summarize per feature: commit hash, what changed, dosing-behavior implications (⚠ list: option C semantics, offset during temp targets, calibration pause removed, CGM correction present-but-inert), test results, and that nothing was pushed and no APK was built. Field-test decisions belong to the user.

---

## Self-review notes (already applied)

- Spec coverage: C1 (Task 2), C2 (Task 5), C3 (Task 1), C4 (Task 3, corrected per evidence — prod's action/trigger set already exists), C5 (Task 4), final audit (Task 6). Phase-2 items deliberately absent and audited for in Task 6 Step 2.
- Type consistency: `ActivityState(ratio, activityDetected, inactivityDetected)` produced in Task 2 and consumed in `DetermineBasalAutoISF`/`autoISF`; `SceneAction.AutoIsfSettings` + `ActiveSceneState.AutoIsfPrior` produced in Task 4 and consumed by serializer/manager/executor/tests; `BgSlopeOffset` produced in Task 5 and consumed by `XdripSourcePlugin`.
- Known risks the executor should verify against the worktree before editing: prod's exact preference-screen shape for xDrip (Step 5b of Task 5 — `getPreferenceScreenContent` may already exist), prod's `ActiveSceneManager` JSON helper idioms (Task 4 Step 4), and the plugin-test constructor argument names (Task 2 Step 8a).

