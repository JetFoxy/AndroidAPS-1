# Apex Pump Protocol — Статус верификации команд

> Источник: Blutter-анализ `bb412-erwin.apk` + статический анализ `xindanna_aps_.apk` + логи реального устройства (fw 1.1 / proto 4.12).
> Файл локальный, в git не входит.

---

## Формат пакета

```
[type:1][length:1][flags:1][commandId:1][valueId:1][paddingValue:1][authBlock:N][additionalData:M][CRC16:2]
```

| Поле | Значения |
|------|---------|
| `type` | `0xAA` (стандартный пакет) |
| `commandId` | `0xA1`=SetValue, `0xA3`=GetValue, `0xA5`=Heartbeat |
| `type` поля данных | `0x35`=стандартный, `0x55`=ring-buffer/history |
| `paddingValue` | `0xAA` (стандарт) или `0x01` (search-команды: LatestBoluses, TempBasalSearch) |
| CRC16 | от начала пакета до CRC-байт |

---

## GET-команды (ApexReadCommandId / GetValue)

| Blueberry idx | name | valueId | type | Наш статус | Примечание |
|---|---|---|---|---|---|
| 0x00 | statusV1 | 0x00 | 0x35 | ✅ **GetValue.StatusV1** | Полностью декодирован, 90 байт |
| 0x01 | bolus | 0x01 | 0x55 | ✅ **GetValue.BolusHistory** | Ring-buffer. BolusEntry декодирован |
| 0x02 | basal | 0x02 | 0x55 | ❌ **Нет** | История доставки базала. Структура неизвестна |
| 0x03 | alarm | 0x03 | 0x55 | ✅ **GetValue.Alarms** | Ring-buffer. AlarmObject декодирован |
| 0x04 | fill | 0x04 | 0x55 | ❌ **Нет** | История заправки резервуара |
| 0x05 | daily | 0x06 | 0x55 | ✅ **GetValue.TDDs** | Ring-buffer. TDDEntry декодирован |
| 0x06 | wizard | 0x07 | 0x35 | ⚠️ **GetValue.WizardStatus** | Parser есть, НЕ вызывается в ApexService |
| 0x07 | basalPattern | 0x08 | 0x35 | ✅ **GetValue.BasalProfiles** | BasalProfile декодирован |
| 0x09 | currentTempBasal | 0x0a | 0x35 | ❌ **Нет** | Текущий TBR. Поля: rate, duration, remaining. Дублирует часть StatusV1[82-88] |
| 0x0a | lastTempBasal | 0x0b | 0x35 | ❌ **Нет** | Последний завершённый TBR |
| 0x0b | statusV2 | 0x0c | 0x35 | ✅ **GetValue.StatusV2** | Байты 0-7 декодированы; bytes 8+ неизвестны |
| 0x0c | bolusSearch | 0x21 | 0x35 | ✅ **GetValue.LatestBoluses** | Работает. paddingValue=0x01 |
| 0x10 | dailySearch | 0x26 | 0x35 | ⚠️ **GetValue.LatestTemporaryBasals** | valueId=0x26 верифицировано HCI-логом (fw 4.12). Blueberry-таблица называет это "dailySearch", но реально помпа возвращает TBR-историю. Возврат null в ApexService, команда НЕ шлётся пока |
| 0x11 | tempBasalSearch | 0x27 | 0x35 | ❌ **Нет** | Второй вариант TBR-поиска? Не верифицировано |
| 0x12 | getVersion | 0x31 | 0x35 | ✅ **GetValue.Version** | Version декодирован |

### ℹ️ LatestTemporaryBasals — valueId=0x26 верифицирован HCI-логом

```kotlin
// GetValue.kt — ПРАВИЛЬНО (верифицировано реальным HCI-логом fw 4.12):
LatestTemporaryBasals(0x26),   // paddingValue=0x01
```

Blueberry-таблица называет 0x26 как "dailySearch (TDD by date)", но HCI-лог с реального устройства показал что именно этот valueId возвращает историю TBR. Возможно Blueberry-маппинг idx→valueId был прочитан неверно при Blutter-анализе.

Команда сейчас возвращает null в `ApexService.intGetValue()` — НЕ шлётся. Нужна реализация парсера ответа.

---

## SET-команды (ApexWriteCommandId / SetValue)

| Blueberry idx | name | valueId | type | Наш статус | Примечание |
|---|---|---|---|---|---|
| 0x00 | setBasal | 0x00 | 0x35 | ✅ **SetBasalProfile** = `UpdateBasalProfileRates.kt` | additionalData = 48 × u16 LE в тактах (полный суточный профиль). Верифицировано HCI-логом: записи профиля с нечётными тактами видны сразу в StatusV1. Класс в коде шлёт `valueId=0x00` — см. примечание ниже про идентификатор 0x03/0x04 |
| 0x01 | setTempBasal | 0x02 | 0x35 | ✅ **TemporaryBasal** | `[isAbsolute:1][duration:1][value:2]`. Верифицировано |
| 0x04 | cancelTempBasal | 0x05 | 0x35 | ✅ **CancelTemporaryBasal** | Нет additionalData. Верифицировано |
| 0x05 | cancelBolus | 0x02 | **0x55** | ⚠️ **CancelBolus** | type=0x55 ✓. additionalData=`[0,0]` — **неверифицировано**, смысл неизвестен |
| 0x07 | setBolus | 0x12 | 0x35 | ✅ **Bolus** | `[dose:2][bgReminderDelay:1]`. Верифицировано |
| 0x08 | setExtendedBolus | 0x13 | 0x35 | ✅ **ExtendedBolus** | `[dose:2][duration:2]`. Логически верно, не верифицировано на устройстве |
| 0x09 | setDualBolus | 0x14 | 0x35 | ✅ **DualBolus** | `[first:2][second:2][interval:2]`. Логически верно, не верифицировано |
| 0x0a | setBolusWizard | 0x15 | 0x35 | ❌ **Нет** | Болюс через wizard помпы. Payload неизвестен |
| 0x0b | suspend | 0x21 | 0x35 | ✅ **UpdateSystemState** | Верифицировано |
| 0x0c | setSystemTime | 0x31 | 0x35 | ✅ **SyncDateTime** | `[YY][MM][DD][HH][mm][ss]`. Верифицировано |
| 0x0d | setSettingsV1 | 0x32 | 0x35 | ✅ **UpdateSettingsV1** | 16 байт, верифицировано |
| 0x0e | setNotify | 0x33 | 0x35 | ✅ **RequestHeartbeat** | Blueberry: `setNotify`. Верифицировано |
| 0x0f | setSettingsV2 | 0x34 | 0x35 | ⚠️ **UpdateSettingsV2** | 35 байт. Bytes 0-15 = V1. **Bytes 16-17 (audioBolusSwitch/Step) — инferred, не верифицировано** |
| — | — | 0x04 | 0x35 | ✅ **UpdateUsedBasalProfile** | Активация профиля (переключение индекса). Верифицировано |

### ℹ️ Blueberry idx 0x03 ("setBasalPattern") — убрана, дублировала idx 0x00

Таблица раньше утверждала, что `UpdateBasalProfileRates` (полная запись 48 тактов) шлётся на
`valueId=0x04` ("верифицировано на устройстве"). Это была ошибка маппинга — реальный класс
`UpdateBasalProfileRates.kt` шлёт `valueId=0x00`, что и подтвердил HCI-лог (см. idx 0x00 выше).
`valueId=0x04` на самом деле занят другой, отдельной командой — `UpdateUsedBasalProfile`
(переключение активного профиля), строка сразу над этой. Похоже, Blueberry-таблица когда-то
сопоставила idx 0x03 не с тем valueId при декомпиляции; реальных два разных write-пути на
`0x00` (полный профиль) и `0x04` (переключение индекса), а не три.

### ✅ SetConnectionProfile (0x11) — РЕШЕНО: ставит пресеты болюсов

```kotlin
// SetConnectionProfile.kt
override val valueId = 0x11
// additionalData: [1,0,2,0,3,0,4,0,5,0,6,0,7,0,8,0] — пары (индекс пресета 1-8, значение)
```

Команда записывает 8 пресетов доз болюса (`presetBreakfastA/B`, `presetDinnerA/B`, `presetSupperA/B`, `presetNightA/B` из StatusV1). `additionalData` — пары `[индекс:1][значение:1]` для пресетов 1..8, все со значением 0.

**Вызов удалён из ApexService** (был в `onInitialConnection()`, т.е. слался при каждом первом подключении нового серийника и молча обнулял все пресеты на помпе — то, что AAPS не должен делать от имени пользователя без явного намерения). Класс команды оставлен как документация протокола, нигде не вызывается — можно переиспользовать позже, если появится осознанный UI для управления пресетами.

**Для пользователей, уже использующих старые сборки** (пресеты уже обнулены этим вызовом): после установки сборки без этого вызова нужно вручную проставить нужные значения (или 0, если не используются) в пресетах через меню самой помпы — драйвер их больше не трогает.

---

## Структуры ответов

### StatusV1 (valueId=0x00) — ВЕРИФИЦИРОВАНО
```
byte[2]  : batteryLevel  (enum)
byte[3]  : alarmType     (enum)
byte[4]  : deliverySpeed (enum: 0=Normal,1=Low,2=High)
byte[5]  : brightness    (enum)
byte[6]  : bolusFlags    (bit1=advancedBolus, bit2=bgReminder)
byte[7]  : keyboardLockEnabled (bool)
byte[8]  : autoSuspendEnabled  (bool)
byte[9]  : autoSuspendDuration (×30 min)
byte[10] : lowReservoirThreshold (U)
byte[11] : lowReservoirTimeLeftThreshold (×30 min)
byte[12] : isDefaultBasal (bool)
byte[12] : isLocked (bool)  ← note: same byte!
byte[14] : currentBasalPattern (0-7)
byte[15] : totalDailyDoseLimitEnabled (bool)
short[16]: screenTimeout (×0.1s)
uint[18] : totalDailyDose (×0.025U)
uint[22] : maxTDD (×0.025U)
short[26]: maxBasal (×0.025 U/h)
short[28]: maxBolus (×0.025U)
short[30]: presetBreakfastA (×0.025U)  5:00-7:00
short[32]: presetBreakfastB (×0.025U)  7:00-10:00
short[34]: presetDinnerA   (×0.025U)  10:00-12:00
short[36]: presetDinnerB   (×0.025U)  12:00-15:00
short[38]: presetSupperA   (×0.025U)  15:00-18:00
short[40]: presetSupperB   (×0.025U)  18:00-22:00
short[42]: presetNightA    (×0.025U)  22:00-0:00
short[44]: presetNightB    (×0.025U)  0:00-5:00
bytes[46-51]: dateTime (YY MM DD HH mm ss, decimal-not-hex)
byte[52] : language (enum)
byte[53] : isTemporaryBasalActive (bool)
uint[54] : reservoir (last 3 digits = decimals, e.g. 15025 = 15.025U)
short[58-75]: alarms[0..8] (9 × 2 bytes, 0=empty)
short[78]: currentBasalRate (×0.025 U/h)
byte[80] : currentBasalEndHour
byte[81] : currentBasalEndMinute
short[82]: temporaryBasalRate (×0.025 U/h if absolute, % if relative)
byte[84] : temporaryBasalRateIsAbsolute (bool)
short[86]: temporaryBasalRateDuration (minutes)
short[88]: temporaryBasalRateElapsed (minutes)
```

### StatusV2 (valueId=0x0c) — ЧАСТИЧНО верифицировано
```
short[2] : absoluteInsulin (×0.025U) — pump-calculated absolute insulin
byte[4]  : alarmLength (enum)
byte[5]  : batteryVoltage (÷100 → V)
byte[6]  : audioBolusEnabled (bool) ← verified from device logs
byte[7]  : audioBolusStep (enum)    ← verified from device logs
byte[8+] : UNKNOWN — требует HCI-лог
```

### BolusEntry (valueId=0x01, type=0x55) — ВЕРИФИЦИРОВАНО
```
byte[1]  : index (ring-buffer slot 0-N)
bytes[2-7]: dateTime (YY MM DD HH mm ss, hex BCD)
short[8] : standardDose     (×0.025U, requested)
short[10]: standardPerformed (×0.025U, actual)
short[12]: extendedDose     (×0.025U, requested)
short[14]: extendedPerformed (×0.025U, actual)
```

Пустой слот: standardDose=0 AND extendedDose=0 AND standardPerformed=0 AND extendedPerformed=0.
Empty болюс история: objectData[2-3] = 0xFF 0xFF.

### UpdateSettingsV1 additionalData (valueId=0x32) — ВЕРИФИЦИРОВАНО
```
byte[0]  : functionFlags
           bit0 = LowBolusSpeed
           bit1 = KeyboardLock
           bit2 = AutoSuspend
           bit4 = LockPump
           bit5 = TDDLimit
           bit6 = EnglishLanguage
byte[1]  : alarmType (enum)
byte[2]  : screenBrightness (enum)
byte[3]  : 0x01 (constant)
byte[4]  : lowReservoirThreshold (U)
byte[5]  : lowReservoirDurationThreshold (×30 min)
byte[6]  : bolusFlags
           bit0 = AdvancedBolus
           bit1 = BGReminder
byte[7]  : alarmLength (enum)
short[8] : screenDisableDuration (×0.1s)
short[10]: maxTDD (×0.025U, as short)
short[12]: maxBasalRate (×0.025 U/h)
short[14]: maxSingleBolus (×0.025U)
```

### UpdateSettingsV2 additionalData (valueId=0x34) — ИНFERRED
```
bytes[0-15]:  идентично V1 (см. выше)
byte[16]: audioBolusEnabled (0=off, 1=on)   ← inferred from binary analysis
byte[17]: audioBolusStep (enum)              ← inferred from binary analysis
bytes[18-34]: reserved/unknown (zeros)
```
⚠️ **Bytes 16-34 требуют верификации через HCI-лог с fw 6.29+.**

### TemporaryBasal additionalData (valueId=0x02) — ВЕРИФИЦИРОВАНО
```
byte[0]  : isAbsolute (0=relative%, 1=absolute U/h)
byte[1]  : duration (×15 min, e.g. 4 = 1 hour)
short[2] : value (×0.025 U/h if absolute, or % if relative)
```

### Механика доставки базала — измерена по HCI-логам

Помпа **не округляет получасовые окна вверх**: при 0.325 Ед/ч (13 такт, нечёт) за 2 часа
подряд`isTemporaryBasalActive=0` доставлено ровно 26 такт (= номинал), слоты получили
7/6/7/6 такт. При 0.975 Ед/ч — 39 такт за час = номинал. Дозирование идёт пульсами по 1 такту
с частотой «таков в час» (~4.6 мин при 13 такт/ч). Гипотеза «ловушки полтакта»
(перелив ~7.7%) **опровергнута**. Подробно, с сырыми числами и списком болюсов:
[`apex-basal-tact-delivery.md`](apex-basal-tact-delivery.md).

Побочно из тех же логов: резервуар в StatusV1 — **u32 × 0.001 Ед** (не ×0.025);
секунды даты/времени всегда 0 (точность метки — минута); часы помпы = UTC;
`SetValue vid=0x12` = болюс, доза в тактах, подтверждено 253 раза записями самой помпы
(`GetValue vid=0x21` = «последний болюс»: время + доза в тактах).

---

## Неверифицированные команды — что нужно для HCI-лога

### Приоритет 🔴 (разблокирует важные функции)

**1. currentTempBasal (0x0a) — GET**
- Standalone запрос текущего TBR без полного StatusV1
- Нужен чтобы не тащить весь StatusV1 при проверке TBR
- Структура: вероятно rate + duration + elapsed (≈ StatusV1[82-88])

**2. LatestTemporaryBasals (0x27) — GET (WRONG: у нас 0x26)**
- История последних TBR без полного ring-buffer
- Нужна для синхронизации после реконнекта
- После fix: valueId=0x27, paddingValue=0x01

**3. UpdateSettingsV2 (0x34) — SET**
- Bytes 16-34: audioBolusSwitch/Step позиции
- Нужен HCI-лог с fw 6.29+: открыть настройки → сохранить → захватить пакет

### Приоритет 🟡 (улучшение истории)

**4. lastTempBasal (0x0b) — GET**
- Последний завершённый TBR
- Полезен при реконнекте для проверки что пропустили

**5. CancelBolus additionalData (0x02, type=0x55)**
- У нас `[0, 0]` — смысл неизвестен
- Возможно: `[bolusId:2]` или просто padding

### Приоритет 🟢 (nice to have)

**7. basal history (0x02, type=0x55)**
- История баз. доставок
- Структура BasalEntry неизвестна

**8. fill history (0x04, type=0x55)**
- История заправок резервуара

**9. setBolusWizard (0x15)**
- Болюс через wizard помпы
- Нужен если хотим поддержать wizard-режим

---

## Сценарии для HCI-лога

```bash
# Без рута — через logcat на телефоне с Blueberry
adb logcat -c
adb logcat -v threadtime | grep "bt_stack\|attp_cl_send_cmd\|att_cl" > capture.log &
# ... сделать операции в Blueberry (30-60 сек)
kill %1
grep "opcode: 0x" capture.log | sort | uniq -c
```

**Нужные операции в Blueberry:**
1. Подключиться → захватить init sequence (getVersion + setNotify)
2. Открыть настройки → сохранить → захватить setSettingsV2
3. Установить TBR → захватить setTempBasal
4. Проверить текущий TBR → захватить currentTempBasal
5. Посмотреть историю TBR → захватить tempBasalSearch (0x27)
