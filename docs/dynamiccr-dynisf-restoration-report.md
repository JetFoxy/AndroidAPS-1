# DynamicCR + DynISF Restoration Report

## Date: 2026-06-27

## Branch: `merge-attempt-original-dev`

## Context

При мердже `original/dev` (AAPS 4.0) в `4.0-apex-integration` была потеряна DynISF-логика из 3.4.2.x. DynamicCR formula had a pre-existing bug (commit f268ddbbb4) where the logarithmic formula didn't normalize to 1.0 at target glucose. After restoration, original/dev was re-merged (20 new commits) and a full release was built and signed.

---

## Release

```
aaps-4.0.0-custom-260627-2054.apk (121M)
/Users/jetcat/Downloads/aaps-4.0.0-custom-260627-2054.apk
Signed: keystore /Users/jetcat/Downloads/123.jks, alias key0
```

---

## Critical Safety Fixes

### FIX 1: `.apply {}` coercion bug (TT sensitivity scaling)
`Double.coerceAtLeast()` / `coerceAtMost()` return new values — do NOT mutate in place. Inside `.apply {}`, return values were discarded. `sensitivityRatio` was NOT clamped to `[AutosensMin, AutosensMax]`.
**Fix:** Replaced `.apply {}` with `.coerceIn()` assigned to variable.

### FIX 2: Missing hard-limit checks for velocity and variableSensitivity
`dynIsfMode` only validated `ApsDynIsfAdjustmentFactor`. Pathological values could propagate into dosing.
**Fix:** Added velocity hard-limit to `dynIsfMode`. Added variableSensitivity finite/positive check to `effectiveDynIsfMode`.

### FIX 3: TT scaling without unit conversion
`ApsAutoIsfHalfBasalExerciseTarget` read WITHOUT `convertToMgdlDetect()`. For mmol/L users, TT scaling used raw mmol (5.5) against `normalTarget = 100.0`.
**Fix:** Added `profileUtil.convertToMgdlDetect()`.

### FIX 4: LGS mode division-by-zero (AutoISF)
`loop_smb()` divides by `profile.max_iob`. When `max_iob < 0.001` (LGS mode), produces Infinity/NaN.
**Fix:** Added guard: `if (profile.max_iob < 0.001) iobThPercent = 0.0`.

---

## Changes Summary

### 1. DynamicCR Formula Fix

**Files:** `DynamicCarbRatioCalculator.kt`, `DynamicCarbRatioCalculatorTest.kt`, both plugin callers

- Logarithmic ratio: `1.0 + (ln(bgPower)/ln(targetPower) - 1.0) * AF`
  - Normalized to 1.0 at target glucose
  - High glucose → ratio > 1 → CR decreases (correct iAPS behavior)
- Sigmoid formula: faithful iAPS translation, normalized via fixOffset
- API: replaced `insulinPeakTime + useCustomPeakTime` with single `insulinFactor: Int`
- 7 test assertions corrected (inverted direction)
- **17/17 tests pass**

### 2. DynISF Restoration (SMB Plugin)

**Restored features:**

| Feature | Key | Description |
|---------|-----|-------------|
| `capGlucose()` | `UnitDoubleKey.ApsDynIsfBgCap` | BG cap: above cap, glucose increases at 1/3 rate |
| Velocity | `IntKey.ApsDynIsfVelocity` | Blends log-scaled ISF ratio with 1.0 |
| TT scaling | `ApsAutoIsfHighTtRaisesSens`, `ApsAutoIsfLowTtLowersSens`, `ApsAutoIsfHalfBasalExerciseTarget` | Scales base sensitivity by TT ratio |
| Profile percentage | `BooleanKey.ApsDynIsfProfilePercentage` | Toggle: scales TDD sensitivity by profile % |
| useTDD / useProfileSens | `BooleanKey.ApsDynIsfUseProfileSens` | Toggle: TDD-based vs profile-based ISF |
| use_TDD_for_predictions | `OapsProfile.use_TDD_for_predictions` | Gates TDD-based predictions in DetermineBasalSMB |
| Quick TDD | — | Fallback using 4h+8-4h when full data unavailable |
| SMB delivery ratio | `DoubleKey.ApsAutoIsfSmbDeliveryRatio` (+ Min, Max, BgRange) | Adaptive SMB fraction based on BG |

**OapsProfile:**
- `use_TDD_for_predictions: Boolean = true` added, set to `!ApsDynIsfUseProfileSens`
- TT flags unhardcoded from `false`/`SMBDefaults` to user preferences

**DetermineBasalSMB:**
- `smb_ratio: Double = 0.5` parameter added, `insulinReq * smb_ratio` replaces `insulinReq / 2`
- `use_TDD_for_predictions` gates IOB/ZT/UAM prediction formulas
- `future_sens` initialized to `sens` (safe fallback) instead of `0.0`
- `smbRatio` logged in reason string

### 3. AutoISF Fixes

**File:** `OpenAPSAutoISFPlugin.kt`

- `autoIsfVersion`: `"3.0.1"` → `"3.2.0"`
- LGS mode guard in `loop_smb()`: `max_iob < 0.001` → `iobThPercent = 0.0`
- `autoIsfValues` reset at start of each `invoke()` (prevents stale AIV data in DB)
- Exercise mode: `calculateIobArrayForSMB` passes `highTemptargetRaisesSensitivity` instead of `SMBDefaults.exercise_mode`
- Weight system (acce_ISF, bg_ISF, pp_ISF, drift_ISF, dura_ISF): identical to apex, no changes needed

### 4. Autosens Toggle

**File:** `BooleanKey.kt`

- Removed `negativeDependency = ApsUseDynamicSensitivity` from `ApsUseAutosens`
- Toggle visible regardless of DynISF state

### 5. Preference Keys (UI/Export)

All restored keys added to `getPreferenceScreenContent()` and `configuration()`/`applyConfiguration()`:
`ApsDynIsfVelocity`, `ApsDynIsfBgCap`, `ApsDynIsfUseProfileSens`, `ApsDynIsfProfilePercentage`, `ApsAutoIsfHighTtRaisesSens`, `ApsAutoIsfLowTtLowersSens`, `ApsAutoIsfHalfBasalExerciseTarget`

### 6. original/dev Merge

20 commits merged from `original/dev`. 5 conflicts resolved:
- `ElementType.kt`: Took original/dev version (MANAGEMENT category + visibility)
- `strings.xml` (core/ui, sync, ui): Kept HEAD's AutoISF strings + original's new strings
- `SecondaryGraphCompose.kt`: Kept HEAD's AutoISF series types
- Added missing sync strings: `status`, `no_write_permission`

---

## Commits (chronological)

1. `fix(DynamicCR): normalize ratio to 1.0 at target glucose, simplify insulinFactor API`
2. `fix(DynamicCR): update remaining test call to use insulinFactor`
3. `fix(DynamicCR): simplify logarithmic ratio, fix test expectations to match iAPS behavior`
4. `fix(DynamicCR): blend adjustmentFactor into logarithmic ratio while preserving target invariant`
5. `feat(DynISF): restore velocity, bgCap, TT-scaling, profile fallback, SMB delivery ratio`
6. `fix(DynISF): replace consoleError with aapsLogger`
7. `feat(AutoISF): bump autoIsfVersion to 3.2.0`
8. `feat(autosens): remove negativeDependency so toggle is visible in DynISF mode`
9. `fix(safety): CRITICAL - fix .apply{} coercion bug, add hard-limits, fix TT unit conversion`
10. `fix(DynISF): restore ApsDynIsfProfilePercentage toggle and use_TDD_for_predictions`
11. `fix(AutoISF): restore LGS mode guard, autoIsfValues reset, exercise mode parameter`
12. `fix(sync): add missing string resources from original/dev merge`
13. `docs: DynamicCR + DynISF restoration report`
14. `Merge remote-tracking branch 'original/dev'`
15. `chore: update generated key bin files after merge`

---

## Verification

- `DynamicCarbRatioCalculatorTest`: 17/17 pass
- `compileFullDebugKotlin`: BUILD SUCCESSFUL
- `assembleFullRelease`: BUILD SUCCESSFUL (121M APK)

---

## Known Remaining Items

- DynamicCR logarithmic formula uses normalized blend (not iAPS raw formula) — directionally correct, magnitude differs
- Missing edge case tests for glucose=0, insulinFactor=0, reversed autosens limits
- `variable_carb_ratio` field removed from OapsProfileAutoIsf (pre-computed into `carb_ratio`)
- AutoISF `preprocessPreferences()` removed in 4.0 migration (Compose UI doesn't support it)
