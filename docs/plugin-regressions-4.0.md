# Plugin Regressions: beta-3.4.2.3-apex → 4.0-apex-integration

## Summary

При мердже upstream `original/dev` (AAPS 4.0, Compose/suspend migration) в `4.0-apex-integration` была потеряна кастомная DynISF-логика, добавленная командой в 3.4.2.x. Апстрим полностью переписал `OpenAPSSMBPlugin.kt`, и командные изменения не были перенесены.

---

## 1. Lost: DynISF Formula — velocity, bgCap, TT-scaling

### Source commits (team, on 3.4.2.x branch):
- `4e576c2d66` — `DynISF: add bg cap`
- `e5e00ea2eb` — `smb: fix dynisf velocity calculation, add more logging`
- `3ac0838593` — `OpenAPSSMB: allow sensitivity being dependent on TT`
- `9ba0910ebc` — `Implement non-TDD DynamicISF`
- `8877824206` — `DynISF: add profile percentage toggle`
- `1415261e62` — `Verify DynISF factor before using DynISF`

### What was removed:

#### `capGlucose()` — кепирование глюкозы для DynISF
```kotlin
private fun capGlucose(glucoseStatus: GlucoseStatus): Double {
    val bgCap = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.ApsDynIsfBgCap))
    return if (glucoseStatus.glucose > bgCap)
        bgCap + ((glucoseStatus.glucose - bgCap) / 3)
    else glucoseStatus.glucose
}
```
**Preference key:** `UnitDoubleKey.ApsDynIsfBgCap`

#### `calculateRawDynIsf()` — старый метод (полностью)

Весь метод заменён на упрощённую версию. Удалены:
1. **`profileMultiplier`** — `preferences.get(BooleanKey.ApsDynIsfProfilePercentage)` больше не учитывается
2. **`useTDD` / `useProfileSens`** — `preferences.get(BooleanKey.ApsDynIsfUseProfileSens)` удалён. Старая логика: если TDD нет И useProfileSens=false → фолбек на SMB. С useProfileSens=true → использовать профильную ISF. Новая логика: только TDD-based, без фолбека.
3. **TT sensitivity scaling** — удалён весь блок:
   ```kotlin
   if (isTempTarget) {
       if ((prefs.ApsAutoIsfHighTtRaisesSens && targetBg > normalTarget)
           || (prefs.ApsAutoIsfLowTtLowersSens && targetBg < normalTarget)) {
           val c = prefs.ApsAutoIsfHalfBasalExerciseTarget - normalTarget
           if (c * (c + targetBg - normalTarget) > 0.0) {
               // scale baseSensitivity by TT ratio
           }
       }
   }
   ```
   **Preference keys lost:** `BooleanKey.ApsAutoIsfHighTtRaisesSens`, `BooleanKey.ApsAutoIsfLowTtLowersSens`, `IntKey.ApsAutoIsfHalfBasalExerciseTarget`

4. **`velocity`** — `preferences.get(IntKey.ApsDynIsfVelocity) / 100.0`. Старая формула:
   ```kotlin
   val sbg = ln((glucose / dynIsfResult.insulinDivisor) + 1)
   val scaler = ln((normalTarget / dynIsfResult.insulinDivisor) + 1) / sbg
   val ratio = 1 - (1 - scaler) * velocity
   dynIsfResult.variableSensitivity = baseSensitivity * ratio
   ```
   Новая формула — без velocity, просто `1800 / (tdd * ln(glucose / insulinDivisor + 1))`.
   **Preference key:** `IntKey.ApsDynIsfVelocity`

5. **Quick TDD** — `tddQuickCalculated()` удалён. При неполных TDD-данных старый код использовал 4h+8to4h. Новый — возвращает null.

---

## 2. Lost: SMB Variable Delivery Ratio (`getSmbRatio()`)

**Source:** team commit `8e26a795b9` — `OpenAPSSMB: add SMB delivery settings from AutoISF`

### Removed method:
```kotlin
private fun getSmbRatio(target: Double): Double {
    val fixedRatio = preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatio)
    val mappedRatioMin = preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioMin)
    val mappedRatioMax = preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioMax)
    var mappedRatioBG = if (preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange) < 10.0)
        preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange) * GlucoseUnit.MMOLL_TO_MGDL
    else preferences.get(DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange)

    val glucoseStatus = glucoseStatusProvider.glucoseStatusData
    if (glucoseStatus == null || mappedRatioBG == 0.0) return fixedRatio

    val bg = glucoseStatus.glucose
    if (bg < target) return mappedRatioMin
    if (bg > target + mappedRatioBG) return mappedRatioMax

    val ratio = mappedRatioMin + (mappedRatioMax - mappedRatioMin) * (bg - target) / mappedRatioBG
    return ratio
}
```
**Preference keys:** `DoubleKey.ApsAutoIsfSmbDeliveryRatio`, `DoubleKey.ApsAutoIsfSmbDeliveryRatioMin`, `DoubleKey.ApsAutoIsfSmbDeliveryRatioMax`, `DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange`

### Impact:
- `DetermineBasalSMB.determine_basal()` → параметр `smb_ratio: Double` удалён (was line 154)
- Вместо `Math.floor(Math.min(insulinReq * smb_ratio, maxBolus) * roundSMBTo) / roundSMBTo` теперь `Math.floor(Math.min(insulinReq / 2, maxBolus) * roundSMBTo) / roundSMBTo` — всегда 50% вместо adaptive 0.0–1.0
- `rT.reason.append(" insulinReq $insulinReq (smbRatio $smb_ratio)")` удалён

---

## 3. Lost: `variable_carb_ratio` in OapsProfile / DetermineBasalSMB

**OapsProfile field `variable_carb_ratio: Double?`** — удалён из data class в 4.0.

### Impact in DetermineBasalSMB:
```kotlin
// OLD (3.4.2.3):
val effectiveCR = profile.variable_carb_ratio ?: profile.carb_ratio
val csf = sens / effectiveCR

// NEW (4.0):
val csf = sens / profile.carb_ratio
// effectiveCR = variableCR ?: baseCR — теперь считается в OpenAPSSMBPlugin.invoke() и передаётся как profile.carb_ratio
```
Логика работает (CR предрасчитан), но потеряна диагностика:
```kotlin
// REMOVED:
if (profile.variable_carb_ratio != null) {
    consoleError.add("Dynamic CR active: baseCR=${profile.carb_ratio} -> variableCR=${profile.variable_carb_ratio}")
}
```

---

## 4. Lost: `use_TDD_for_predictions` in OapsProfile

**OapsProfile field `use_TDD_for_predictions: Boolean`** — удалён.

### Impact in DetermineBasalSMB:
Все блоки `if (dynIsfMode && profile.use_TDD_for_predictions == true)` заменены на `if (dynIsfMode)` — TDD-режим теперь всегда активен при DynISF, без возможности использовать профильную ISF для предикшенов.

---

## 5. Lost: Preference keys removed from UI/export

Следующие ключи удалены из `getPreferenceScreenContent()` (UI) и `configuration()`/`applyConfiguration()` (синхронизация):

| Key | Used in |
|-----|---------|
| `IntKey.ApsDynIsfVelocity` | velocity calculation |
| `UnitDoubleKey.ApsDynIsfBgCap` | capGlucose() |
| `BooleanKey.ApsDynIsfUseProfileSens` | useTDD fallback |
| `BooleanKey.ApsDynIsfProfilePercentage` | profileMultiplier |
| `BooleanKey.ApsAutoIsfHighTtRaisesSens` | TT sensitivity scaling |
| `BooleanKey.ApsAutoIsfLowTtLowersSens` | TT sensitivity scaling |
| `IntKey.ApsAutoIsfHalfBasalExerciseTarget` | TT sensitivity + IOB array |
| `DoubleKey.ApsAutoIsfSmbDeliveryRatio` | getSmbRatio() |
| `DoubleKey.ApsAutoIsfSmbDeliveryRatioMin` | getSmbRatio() |
| `DoubleKey.ApsAutoIsfSmbDeliveryRatioMax` | getSmbRatio() |
| `DoubleKey.ApsAutoIsfSmbDeliveryRatioBgRange` | getSmbRatio() |

---

## 6. Lost: `exposedType` in DynIsfResult (AutoCR support)

В 3.4.2.3 `DynIsfResult` имел поле `exposedType` для поддержки AutoCR-режима. В 4.0 удалён.

---

## 7. Partially lost: `high_temptarget_raises_sensitivity`, `low_temptarget_lowers_sensitivity`, `half_basal_exercise_target`

Сами поля в `OapsProfile` **сохранены** в 4.0 (в `core/interfaces/aps/OapsProfile.kt`), но их значения захардкожены:

```kotlin
// 4.0 OpenAPSSMBPlugin.invoke():
high_temptarget_raises_sensitivity = false,           // was: preferences.get(BooleanKey.ApsAutoIsfHighTtRaisesSens)
low_temptarget_lowers_sensitivity = false,             // was: preferences.get(BooleanKey.ApsAutoIsfLowTtLowersSens)
half_basal_exercise_target = SMBDefaults.half_basal_exercise_target,  // was: preferences.get(IntKey.ApsAutoIsfHalfBasalExerciseTarget)
```

Сами значения **используются** в `DetermineBasalSMB` (TT-driven basal scaling, exercise mode) — но с захардкоженными false/defaults вместо пользовательских настроек.

---

## 8. What to restore — priority order

### HIGH (меняет логику алгоритма):
1. **`calculateRawDynIsf()`** — перенести старую формулу с velocity, bgCap, TT-scaling, useProfileSens/useTDD, profileMultiplier, quickTDD
2. **`getSmbRatio()`** — перенести adaptive SMB delivery ratio
3. **`capGlucose()`** — перенести bgCap + /3 scaling
4. **TT sensitivity fields** — разхардкодить `high_temptarget_raises_sensitivity`, `low_temptarget_lowers_sensitivity`, `half_basal_exercise_target`
5. **`use_TDD_for_predictions`** — вернуть поле в OapsProfile, использовать в predBGI/ZTpredBGI/UAMpredBGI ветках

### MEDIUM (диагностика / качество жизни):
6. **Preference keys** — добавить в `getPreferenceScreenContent()` и `configuration()`/`applyConfiguration()`
7. **`variable_carb_ratio` logging** — вернуть consoleError о Dynamic CR
8. **`exposedType` in DynIsfResult** — для AutoCR

---

## 9. Other Plugin Issues (non-DynISF)

### StepService — не потокобезопасен
`plugins/aps/.../StepService.kt` (object, SensorEventListener):
- `stepsMap = LinkedHashMap<Long, Int>()` — изменяется из `onSensorChanged` (произвольный поток), читается из `getRecentStepCount15Min()`. Нет synchronized.
- Нет регистрации `SensorEventListener` в `SensorManager` — если сенсор не зарегистрирован, шаги всегда 0.

### ActivityClassifier — restingHr дефолт
`ActivityClassifier.kt:23` — `restingHr: Int = 60`. При `steps15m < 30` и HR > 75 → RESISTANCE. Для людей с высоким resting HR — ложные срабатывания.

### QuickWizard — cooldown race
`QuickWizardEntry.kt:131-141` — `markAsUsed()` сохраняет `lastUsed` через `quickWizardProvider.get().save()`. Между вызовом `markAsUsed()` и следующим `isActive()` — если `save()` не форсит мгновенный flush, `isActive()` может вернуть `true` повторно.

### TriggerCycleDay — нет валидации cycleStart
`TriggerCycleDay.kt` — `sp.getLong("period_calendar_cycle_start", 0L)` без проверки границ. `diffDays` может быть отрицательным → `coerceIn(1, 99)` спасает, но логика хрупкая.

### LinearCalibrationPlugin — параллельный источник калибровки
Создаёт собственную Room БД (`CalibrationDatabase`) параллельно с основным `PersistenceLayer`. При активных обоих — потенциальная рассинхронизация данных калибровки.
