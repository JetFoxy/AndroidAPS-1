---
name: flax-autoisf-plan
description: Flax algorithm (from Blueberry app RE) integration plan into AutoISF 3.2 - plan written June 9 2026, status and key warnings
metadata:
  type: project
---

Plan written 2026-06-09, saved to `docs/superpowers/plans/2026-06-09-flax-autoisf-integration.md`. **Not yet implemented** — plan only.

**Why:** User wants to port 4 Flax (Blueberry PID algorithm) concepts into AutoISF 3.2.

**How to apply:** When implementing, read the plan file. Note the key warning below before touching DoubleKey/BooleanKey.

## 4 фичи в порядке приоритета

| # | Фича | Complexity | Status |
|---|------|------------|--------|
| 1 | Deadband — нет коррекции внутри ±N мг/дл от цели | Low | ⏳ Not started |
| 2 | Post-hypo basal limit — cap rate на 15 мин после гипо | Low | ⏳ Not started |
| 3 | Forecast blending — mix eventualBG + currentBG | Medium | ⏳ Not started |
| 4 | Persistent I-term — SP-based integral accumulator | High | ⏳ Not started |

## Ключевые файлы

- Algorithm: `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt`
- Plugin: `plugins/aps/src/main/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt`
- Keys: `core/keys/src/main/kotlin/app/aaps/core/keys/DoubleKey.kt`, `BooleanKey.kt`
- Test (create new): `plugins/aps/src/test/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalFlaxTest.kt`

## ⚠️ КРИТИЧНО: DoubleKey/BooleanKey формат изменился

После рефакторинга ключи **требуют** `titleResId: Int` как именованный обязательный параметр.
Старый формат `("key", default, min, max, defaultedBySM = true)` **больше не компилируется**.

Новый формат:
```kotlin
ApsAutoIsfDeadbandMgDl(
    key = "autoisf_deadband_mgdl",
    defaultValue = 0.0, min = 0.0, max = 30.0,
    titleResId = R.string.autoisf_deadband_mgdl,  // ← обязательно
    defaultedBySM = true,
    unitType = UnitType.DOUBLE
)
```

**Перед добавлением ключей** нужно сначала добавить строки в `strings.xml` и ссылаться на них через `R.string.*`.

## Источник реверс-инжиниринга

Алгоритм Flax извлечён из `bb412-erwin.apk` (Blueberry app).
Полное описание: `docs/blueberry-flax-algorithm.md`

Ветка для реализации: `4.0-apex-integration` (текущая dev ветка).
