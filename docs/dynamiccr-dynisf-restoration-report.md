# DynamicCR + DynISF Restoration Report

## Date: 2026-06-27

## Context

При мердже `original/dev` (AAPS 4.0) в `4.0-apex-integration` была потеряна DynISF-логика из 3.4.2.x. Additionally, DynamicCR formula had a pre-existing bug (commit f268ddbbb4) where the logarithmic formula didn't normalize to 1.0 at target glucose, causing inverted CR adjustments.

---

## Critical Safety Audit — Findings & Fixes

### FIX 1: `.apply {}` coercion bug (TT sensitivity scaling)
**Severity: CRITICAL**
`Double.coerceAtLeast()` / `coerceAtMost()` return new values — they do NOT mutate in place. Inside `.apply {}`, return values were discarded. `sensitivityRatio` was NOT clamped to `[AutosensMin, AutosensMax]`.
**Fix:** Replaced `.apply {}` with explicit `.coerceIn()`.

### FIX 2: Missing hard-limit checks for velocity and variableSensitivity
**Severity: CRITICAL**
`dynIsfMode` only validated `ApsDynIsfAdjustmentFactor`. Pathological velocity or variableSensitivity values could propagate into dosing.
**Fix:** Added velocity hard-limit check to `dynIsfMode`. Added variableSensitivity finite/positive check to `effectiveDynIsfMode`.

### FIX 3: TT scaling without unit conversion
**Severity: CRITICAL**
`ApsAutoIsfHalfBasalExerciseTarget` was read WITHOUT `convertToMgdlDetect()` in `calculateRawDynIsf()`, but WITH conversion in OapsProfile construction. For mmol/L users, TT scaling used raw mmol value (e.g., 5.5) against `normalTarget = 100.0`.
**Fix:** Added `profileUtil.convertToMgdlDetect()` to the TT scaling calculation.

### KNOWN: DynamicCR logarithmic formula differs from iAPS
The formula `1.0 + (ln(bgPower)/ln(targetPower) - 1.0) * AF` is a linear blend, NOT the iAPS formula `sensitivity * AF * tdd * ln(power) / 1800`. Direction is correct (higher BG → lower CR → more insulin). Magnitude differs, especially at low BG. This is an intentional divergence for better normalization — requires clinical team confirmation.

---

## Changes Summary

### 1. DynamicCR Formula Fix

**Files:**
- `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/dynamiccr/DynamicCarbRatioCalculator.kt`
- `plugins/aps/src/test/kotlin/app/aaps/plugins/aps/dynamiccr/DynamicCarbRatioCalculatorTest.kt`
- `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt`
- `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt`

**Problem:**
- Logarithmic formula `sensitivity * AF * tdd * ln(BG/insulinFactor+1) / 1800` produced an absolute value, not a ratio. At `glucose=target`, ratio ≠ 1.0, causing CR ≠ baseCR.
- `insulinPeakTime` parameter had double inversion: `insulinPeakTime = 120 - insulinDivisor`, then `insulinFactor = 120 - insulinPeakTime = insulinDivisor`.
- Test expectations were inverted: tests expected high glucose → higher CR, but iAPS behavior is high glucose → lower CR (more insulin per carb).

**Fix:**
- Logarithmic ratio: `1.0 + (ln(bgPower)/ln(targetPower) - 1.0) * adjustmentFactor`
  - Normalized to 1.0 at target glucose
  - adjustmentFactor controls sensitivity of the adjustment
  - High glucose → ratio > 1 → CR decreases (correct iAPS behavior)
- Sigmoid formula: already correct (normalized via fixOffset)
- API simplified: replaced `insulinPeakTime: Int, useCustomPeakTime: Boolean` with `insulinFactor: Int`
- Updated callers in both SMB and AutoISF plugins
- Fixed 7 test assertions to match correct iAPS behavior

**Result:** 17/17 tests pass.

---

### 2. DynISF Restoration in OpenAPSSMBPlugin

**Files:**
- `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt`
- `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSSMB/DetermineBasalSMB.kt`
- `core/keys/src/main/kotlin/app/aaps/core/keys/IntKey.kt`
- `core/keys/src/main/kotlin/app/aaps/core/keys/UnitDoubleKey.kt`
- `core/keys/src/main/res/values/strings.xml`

**Restored features:**

| Feature | Key | Description |
|---------|-----|-------------|
| `capGlucose()` | `UnitDoubleKey.ApsDynIsfBgCap` | Caps glucose used in DynISF calc. Above cap, glucose increases at 1/3 rate. |
| Velocity formula | `IntKey.ApsDynIsfVelocity` | Blends between raw log-scaled ISF ratio and 1.0. 0% = no dynamic, 100% = full. |
| TT sensitivity scaling | `BooleanKey.ApsAutoIsfHighTtRaisesSens`, `BooleanKey.ApsAutoIsfLowTtLowersSens`, `UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget` | Scales base sensitivity by temp target ratio. |
| Profile percentage | `BooleanKey.ApsDynIsfProfilePercentage` | Scales TDD sensitivity by profile percentage. |
| useTDD / useProfileSens | `BooleanKey.ApsDynIsfUseProfileSens` | Toggle between TDD-based and profile-based ISF. |
| Quick TDD | — | Fallback using 4h+8-4h TDD when full data unavailable. |
| SMB delivery ratio | `DoubleKey.ApsAutoIsfSmbDeliveryRatio` (+ Min, Max, BgRange) | Adaptive SMB delivery based on BG level. |

**OapsProfile unhardcoded:**
```kotlin
high_temptarget_raises_sensitivity = preferences.get(BooleanKey.ApsAutoIsfHighTtRaisesSens),
low_temptarget_lowers_sensitivity = preferences.get(BooleanKey.ApsAutoIsfLowTtLowersSens),
half_basal_exercise_target = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget)).toInt(),
```

**DetermineBasalSMB:** Added `smb_ratio: Double = 0.5` parameter, uses `insulinReq * smb_ratio` instead of `insulinReq / 2`.

---

### 3. AutoISF Version Bump

**File:** `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt`

- `autoIsfVersion`: `"3.0.1"` → `"3.2.0"`

---

### 4. Autosens Toggle

**File:** `core/keys/src/main/kotlin/app/aaps/core/keys/BooleanKey.kt`

- Removed `negativeDependency = ApsUseDynamicSensitivity` from `ApsUseAutosens`
- Autosens toggle is now visible regardless of DynISF state
- Users can independently control autosens in both DynISF and SMB modes

---

### 5. Preference Keys in UI/Export

**File:** `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt`

Added to `getPreferenceScreenContent()`:
- `IntKey.ApsDynIsfVelocity`
- `UnitDoubleKey.ApsDynIsfBgCap`
- `BooleanKey.ApsDynIsfUseProfileSens`
- `BooleanKey.ApsDynIsfProfilePercentage`
- `BooleanKey.ApsAutoIsfHighTtRaisesSens`
- `BooleanKey.ApsAutoIsfLowTtLowersSens`
- `UnitDoubleKey.ApsAutoIsfHalfBasalExerciseTarget`

Added to `configuration()` / `applyConfiguration()` for sync:
- Same keys as above

---

## Commits

1. `fix(DynamicCR): normalize ratio to 1.0 at target glucose, simplify insulinFactor API`
2. `fix(DynamicCR): update remaining test call to use insulinFactor`
3. `fix(DynamicCR): simplify logarithmic ratio, fix test expectations to match iAPS behavior`
4. `fix(DynamicCR): blend adjustmentFactor into logarithmic ratio while preserving target invariant`
5. `feat(DynISF): restore velocity, bgCap, TT-scaling, profile fallback, SMB delivery ratio in OpenAPSSMBPlugin`
6. `fix(DynISF): replace consoleError with aapsLogger in plugin`
7. `chore: update generated key bin files`
8. `feat(AutoISF): bump autoIsfVersion to 3.2.0`
9. `feat(autosens): remove negativeDependency so autosens toggle is visible in DynISF mode`
10. `chore: update generated BooleanKey bin`
11. **`fix(safety): CRITICAL - fix .apply{} coercion bug, add velocity/variableSensitivity hard-limits, fix TT unit conversion`**

---

## Verification

- `DynamicCarbRatioCalculatorTest`: 17/17 pass
- `compileFullDebugKotlin`: BUILD SUCCESSFUL

---

## Known Remaining Items

- AutoISF plugin doesn't have DynISF velocity/bgCap (uses its own weight system — by design)
- `variable_carb_ratio` field in OapsProfile was intentionally removed in 4.0; logging added via `aapsLogger.debug`
- `use_TDD_for_predictions` field not restored (TDD mode always active in DynISF — matches HEAD behavior)
- DynamicCR logarithmic formula uses normalized blend (not iAPS raw formula) — requires clinical team confirmation
- Missing edge case tests for glucose=0, insulinFactor=0, reversed autosens limits
