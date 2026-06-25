# Blueberry "Flax" Algorithm — Reverse Engineering & AutoISF Integration Proposal

> Источник: статический анализ `bb412-erwin.apk` (strings из libapp.so + jadx декомпиляция Java-слоя).
> Всё ниже выведено из строк Dart snapshot и UI-ключей — бинарный код не читался полностью.

---

## 1. Обзор архитектуры Flax

Blueberry называет свой алгоритм **Flax** (класс `FlaxImpl`).
Это **PID-контроллер** поверх слоя прогнозирования + safety-слой.

```
┌─────────────────────────────────────────────────────────────────┐
│                    FlaxImpl.suggest()                           │
│                                                                 │
│  Входы                                                          │
│  ├─ currentGlucose      (текущий CGM)                          │
│  ├─ forecastGlucose     (прогноз ~30 мин)                      │
│  ├─ IOB (basalIob + bolusIob)                                  │
│  ├─ COB + UAM-детекция                                         │
│  └─ AutoISF.effectiveIsf                                       │
│                                                                 │
│  Шаг 1: Взвешенный сигнал ошибки                               │
│  finalGlucose = w·forecastBG + (1-w)·currentBG                │
│  error = finalGlucose - targetBg                               │
│  (если |error| < deadband → error := 0)                        │
│                                                                 │
│  Шаг 2: PID                                                     │
│  P = kp × error                                                 │
│  I = integralState + ki × error × Δt    (+ freeze/decay/limit) │
│  D = kd × slope(BG)                                            │
│  pidBasal = profileBasal + P + I + D                           │
│                                                                 │
│  Шаг 3: Коррекции                                              │
│  insulinRequired = pidBasal                                     │
│                    − iobCorrection                              │
│                    − cobCorrection                              │
│                    × autoIsfRatio                               │
│                                                                 │
│  Шаг 4: safeDose = clamp(insulinRequired, 0, maxBasal)         │
│                                                                 │
│  Шаг 5: Safety layer (maxIob / forceZero / postHypo / rateLimit)│
│                                                                 │
│  Шаг 6: AutoBolus — отдельный триггер поверх TBR              │
└─────────────────────────────────────────────────────────────────┘
```

---

## 2. Компоненты PID подробно

### 2.1 Взвешенный вход (forecastWeight)

```
finalGlucose = forecastWeight × forecastGlucose + (1 - forecastWeight) × currentGlucose
```

Параметр `forecastWeight` настраивается пользователем (0.0–1.0).

**Стратегии (presets):**
| Preset | Описание |
|--------|----------|
| `Reactive` | forecastWeight → 0: реагирует на текущий BG |
| `Balanced` | forecastWeight ≈ 0.5: компромисс |
| `Proactive` | forecastWeight → 1: реагирует на прогноз |

Специальные сценарии:
- `High current + Low predicted` → сдвигает к forecast чтобы не переколоть
- `Low current + High predicted` → сдвигает к current для гипо-защиты
- `Falling glucose` → повышает вес forecast (proactive)
- `Critical hypo risk` → 100% forecast weight

### 2.2 Deadband (мёртвая зона)

```
if deadbandGlucoseMin ≤ finalGlucose ≤ deadbandGlucoseMax:
    error = 0     ← никаких действий внутри зоны
```

Нет соответствия в oref1 — там алгоритм всегда корректирует, если вне target.

### 2.3 P-компонента (Proportional)

```
P = kp × error
```

Отображается как:
- `controlBarAutopilotProportionalIncreasing` / `Decreasing` / `Neutral`
- Сила реакции: `ReactionMinimal → Moderate → Strong → Maximum`

### 2.4 I-компонента (Integral) — ключевая особенность

```
I_new = I_old + ki × error × Δt
```

**4 состояния интеграла:**

| Состояние | Когда | Что происходит |
|-----------|-------|----------------|
| `Active` | BG стабильно вне цели | Накапливает |
| `Frozen` | После болюса/еды | Заморожен, не изменяется |
| `Decaying` | При движении к цели | Медленно стремится к нулю |
| `Limited` | При достижении maxI | Зажат по абсолютному значению |
| `Reset` | При смене инсулина / профиля | Сброшен в 0 |

**Критически важно:** состояние `integralState` **персистентно** — хранится в `aps.pid_state` JSON и переживает перезапуск приложения.

### 2.5 D-компонента (Derivative)

```
D = kd × d(BG)/dt
```

UI-состояния:
- `DerivativeBraking` — BG падает, D уменьшает дозу (тормозит)
- `DerivativeAccelerating` — BG растёт, D увеличивает дозу
- `DerivativeNeutral` — стабильно

### 2.6 PID Presets

| Preset | Описание |
|--------|----------|
| `conservative` | Низкие kp/ki/kd, широкий deadband |
| `balanced` | Умеренные параметры |
| `sport` | Повышенная D, меньше I (быстрые изменения) |
| `active` | Максимальная скорость реакции |
| `custom` | Ручная настройка |

---

## 3. IOB и COB коррекции

```
insulinRequired = pidOutput − iobCorrection − cobCorrection
```

- **iobCorrection**: текущий суммарный IOB (`basalIob + bolusIob`) вычитается из требуемой дозы — чтобы не «стекировать» инсулин
- **cobCorrection**: если есть активные углеводы (COB > 0), уменьшает коррекцию т.к. глюкоза будет расти от еды

### UAM (Unannounced Meal Detection)

Детектор необъявленной еды по интегралу дельт BG:

```
if Σ(deltaBG) > maxDeltaBgIntegral:
    detected → cobUam estimation
```

5 уровней агрессивности:
`VeryLow → Low → Medium → High → VeryHigh`

При обнаружении UAM: добавляется `cobUam` как COB, AutoBolus может сработать.

---

## 4. Слой безопасности

| Ограничение | Условие | Действие |
|-------------|---------|----------|
| `maxIob` | IOB ≥ maxIob | Обрезает TBR: `adjusted = ...` |
| `maxBasal` | pidOutput > maxBasal | Обрезает до maxBasal |
| `forceZeroBasal` | Hypo prediction | TBR = 0 U/h |
| `postHypoBasalLimit` | 15 мин после выхода из гипо | TBR ≤ profileBasal |
| `rateLimited` | Слишком быстрые изменения | Плавное изменение |
| `conservativeProtection` | BG < target | Лимитирует базал вниз |

---

## 5. AutoBolus (отдельная система)

```
if insulinRequired > threshold
   AND currentGlucose > minGlucoseLevel
   AND timeSinceLastBolus > intervalMinutes:
      dose = min(insulinRequired × fraction, maxBolusSize)
      dose = min(dose, 50% × pumpMaxBolus)
      deliver(dose)
```

Параметры: `maxBolusSize`, `intervalMinutes`, `minGlucoseLevel`

---

## 6. Сравнение Flax vs oref1

| Аспект | Blueberry Flax | oref1 (AndroidAPS) |
|--------|---------------|-------------------|
| **Архитектура** | Явный PID-контроллер | MPC с физиологической IOB-моделью |
| **Входной сигнал BG** | `w·forecast + (1-w)·current` | `eventualBG` из IOB activity кривых |
| **P-компонента** | `kp × error` явно | Пороговые решения (нет явного kp) |
| **I-компонента** | Персистентный, freeze/decay/limit | **Отсутствует** |
| **D-компонента** | `kd × slope(BG)` явно | `delta` / `avgDelta` неявно |
| **Modель IOB** | Subtraction: `−iobCorrection` | Детальная activity-кривая (DIA/peak) |
| **COB модель** | Subtraction + UAM | Физиологический decay (min5max45) |
| **AutoISF** | Встроен, масштабирует ISF | Внешний плагин |
| **SMB/AutoBolus** | Отдельный `auto_bolus` триггер | SMB интегрирован в oref1 |
| **Hypo protect** | force zero + 15 мин post-hypo | Zero TBR по порогу threshold |
| **Deadband** | Явная зона — нет реакции | Нет, всегда корректирует |
| **Персистентность** | `pid_state` JSON (restart safe) | Нет между циклами |
| **Strategy presets** | conservative/balanced/sport/active | Нет — через ISF/target |
| **Объяснимость** | P/I/D каждый цикл в UI | Меньше деталей |

**Где Flax сильнее:**
- Persistent I-term: устраняет систематическую ошибку (хронически высокий/низкий BG без причины)
- Явный deadband: меньше микро-коррекций
- Forecast blending: тонкая настройка реактивность vs проактивность

**Где oref1 сильнее:**
- IOB activity curve: более физиологически точная модель инсулинового действия
- SMB: эффективнее TBR для коррекции болюсами
- Autosens: статистическая адаптация через sliding window BG deviations
- Проверен на тысячах пользователей, открытый исходный код

---

## 7. Предложение: Добавить концепции Flax в AutoISF 3.2

### 7.1 Persistent I-term (наиболее ценное)

**Проблема которую решает:** Если у пользователя хронически высокий BG и AutoISF уже на максимуме — дальнейшей коррекции нет. I-компонента накапливала бы эту систематическую ошибку и аккуратно увеличивала базал.

**Где добавить:** `DetermineBasalAutoISF.kt` — после расчёта `rate` добавить `iTermContribution`.

```kotlin
// В AutoISF state (новый data class или поля в AutoisfStorageManager)
data class AutoIsfIntegralState(
    val iSum: Double = 0.0,         // накопленный интеграл
    val frozenUntil: Long = 0L,     // заморожен до этого времени (ms)
    val decaying: Boolean = false,   // режим затухания
    val lastUpdateTime: Long = 0L
)

// В цикле расчёта:
val bgError = bg - target  // мг/дл
val iContribution = when {
    iState.frozenUntil > System.currentTimeMillis() -> 0.0  // после болюса/еды
    abs(bgError) < DEADBAND_MG_DL -> 0.0                    // внутри deadband
    iState.decaying -> iState.iSum * DECAY_RATE              // затухает к нулю
    else -> iState.iSum + KI * bgError * CYCLE_MINUTES / 60.0
}
val iTermRate = clamp(iContribution, -MAX_I_CONTRIBUTION_U_H, MAX_I_CONTRIBUTION_U_H)
rate += iTermRate
```

**Когда замораживать:**
- После доставки болюса (на `dia × 0.3` минут, например 90 мин при DIA=5)
- При COB > MIN_COB_FOR_FREEZE
- При активном SMB

**Когда сбрасывать:**
- При смене профиля
- При смене инсулина
- При Manual disconnect (пользователь взял управление)

**Безопасность:**
- Жёсткий clamp: `±MAX_I_CONTRIBUTION_U_H` (например ±0.5 U/h)
- Только когда Autosens уже на максимуме (`sensitivityRatio > 1.1`)
- Отдельная настройка включения (disabled by default)

### 7.2 Deadband (простое улучшение)

```kotlin
// В DetermineBasalAutoISF — перед расчётом коррекции
val DEADBAND_MG_DL = preferences.get(AutoisfDoubleKey.DeadbandMgDl)  // default 5 мг/дл
if (abs(bg - target) < DEADBAND_MG_DL) {
    // Не корректируем — мы уже достаточно близко к цели
    return currentProfileRate
}
```

Снизит количество микро-изменений TBR, уменьшит «шум».

### 7.3 Forecast blending (экспериментально)

AutoISF уже использует `eventualBG` из oref1. Можно добавить параметр:

```kotlin
val forecastWeight = preferences.get(AutoisfDoubleKey.ForecastWeight)  // 0.0–1.0
val effectiveBG = forecastWeight * eventualBG + (1 - forecastWeight) * currentBG
```

Это позволит пользователю выбрать насколько агрессивно реагировать на прогноз.
При `forecastWeight = 1.0` — поведение как сейчас (eventualBG).
При `forecastWeight = 0.5` — компромисс.

### 7.4 Post-hypo basal limitation (safety)

```kotlin
// Уже частично есть в oref1, но можно сделать явнее:
val POST_HYPO_LIMIT_MINUTES = 15
if (timeSinceHypoPredictionExit < POST_HYPO_LIMIT_MINUTES * 60 * 1000) {
    rate = min(rate, profileBasalRate)  // не превышаем профиль 15 мин после гипо
}
```

### Приоритет внедрения

| Фича | Сложность | Польза | Приоритет |
|------|-----------|--------|-----------|
| Deadband | Низкая | Средняя | ⭐⭐⭐ Сначала |
| Post-hypo limit | Низкая | Высокая | ⭐⭐⭐ Сначала |
| Forecast blending | Средняя | Средняя | ⭐⭐ Потом |
| Persistent I-term | Высокая | Высокая | ⭐ Исследование |

---

## 8. Что нужно для полноценного реверса

Для детального анализа алгоритма (точные формулы, коэффициенты по умолчанию) нужен Blutter:

```bash
# Запустить Blutter на libapp.so
python3 blutter.py /tmp/bb412-apk/lib/arm64-v8a /tmp/bb412-out
# → /tmp/bb412-out/asm/ — ASM-файлы каждой Dart-функции
# → /tmp/bb412-out/pp.txt — object pool (строки, числа, объекты)
# Искать: FlaxImpl, PidController, DoseCalculator, IobCalculator
```

Текущий анализ (строки) даёт ~80% понимания архитектуры.
Blutter даст точные константы (kp/ki/kd defaults), формулы расчёта forecast, decay-коэффициенты.
