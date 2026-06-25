# БАГ: Диалог введения болюса остаётся открытым после завершения болюса

**Веток:** `beta-apex-with-fixes`  
**Компоненты:** `ApexService.kt`, `BolusProgressDialog.kt`, `BolusProgressData.kt`, `EventOverviewBolusProgress.kt`  
**Статус:** 🔴 Критичный (диалог зависает без возможности закрыть)

---

## Описание проблемы

Экран введения болюса (BolusProgressDialog) остаётся открытым на неопределённое время после того, как болюс уже был успешно введён на помпу Apex. Диалог невозможно закрыть вручную (`isCancelable=false`), что блокирует пользователя.

### Проявляется в сценариях:
- ✅ **Ручной болюс** через Wear OS / автоматизацию (запускает `BolusProgressHelperActivity`)
- ❓ **SMB-болюс** при приложении на фоне (в логе не видно открытия диалога, нужно проверить)

---

## Анализ кода

### Баг 1: Несинхронизированная рассылка EventOverviewBolusProgress vs BolusProgressData.percent

**Файл:** `/pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`, строка 1013–1029

```kotlin
private fun onBolusCompleted(dose: Double) {
    aapsLogger.debug(LTag.PUMPCOMM, "bolus completed")
    pump.inProgressBolus?.let {
        it.currentDose = dose
        it.lockHistory = false

        status.removeAction(...)
        
        BolusProgressData.delivered = BolusProgressData.insulin
        rxBus.send(EventOverviewBolusProgress.apply {
            percent = 100                                      // ← Устанавливает EventOverviewBolusProgress.percent
            status = rh.gs(R.string.status_delivered, dose)
        })
        
        // ❌ НЕ устанавливает BolusProgressData.percent = 100 ← ЭТО ПРОБЛЕМА
    }
}
```

**EventOverviewBolusProgress:** объект-синглтон (строка 3 в `EventOverviewBolusProgress.kt`):
```kotlin
object EventOverviewBolusProgress : Event() {
    var status = ""
    var t: Treatment? = null
    var percent = 0  // ← Локальное поле синглтона
    ...
}
```

**BolusProgressDialog подписчик:** (`BolusProgressDialog.kt`, строки 133–145)
```kotlin
disposable += rxBus
    .toObservable(EventOverviewBolusProgress::class.java)
    .observeOn(aapsSchedulers.main)
    .subscribe {
        aapsLogger.debug(LTag.UI, "Status: ${BolusProgressData.status} Percent: ${BolusProgressData.percent}")
        binding.status.text = BolusProgressData.status
        binding.progressbar.progress = BolusProgressData.percent
        updateCancelableState()
        if (BolusProgressData.percent == 100) {                // ← Читает BolusProgressData.percent, НЕ EventOverviewBolusProgress.percent
            binding.stop.visibility = View.INVISIBLE
            scheduleDismiss()  // ← Это вызовет dismiss() через 5 секунд
        }
    }
```

**Следствие:** 
- `ApexService.onBolusCompleted()` устанавливает `EventOverviewBolusProgress.percent = 100`
- `BolusProgressDialog` читает `BolusProgressData.percent` (остаётся на 67% из последнего прогресс-события)
- Условие `if (BolusProgressData.percent == 100)` **НИКОГДА не срабатывает** → `scheduleDismiss()` не вызывается → диалог не закрывается автоматически через 5 секунд

---

### Баг 2: EventDismissBolusProgressIfRunning игнорируется из-за неинициализированного id

**Файл:** `/ui/src/main/kotlin/app/aaps/ui/activities/BolusProgressHelperActivity.kt`, строки 8–15

```kotlin
class BolusProgressHelperActivity : TranslatedDaggerAppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BolusProgressDialog()
            .setHelperActivity(this)
            .setInsulin(intent.getDoubleExtra("insulin", 0.0))  // ✅ Есть
            .setId(intent.getLongExtra("id", 0L))               // ✅ Есть
            .show(supportFragmentManager, "BolusProgress")
    }
}
```

Вроде бы всё хорошо, но...

**Файл:** `/pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`, строка 556

```kotlin
BolusProgressData.set(insulin = dbi.insulin, isSMB = dbi.bolusType == BS.Type.SMB, id = dbi.id)
```

`BolusProgressData.id` устанавливается в `ApexService` при старте болюса.

**Файл:** `/pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`, строка ~1500 (в CommandBolus.execute(), примерно):

```kotlin
rxBus.send(EventDismissBolusProgressIfRunning(r.success, detailedBolusInfo.id))
```

**BolusProgressDialog подписчик** (`BolusProgressDialog.kt`, строки 126–132):
```kotlin
disposable += rxBus
    .toObservable(EventDismissBolusProgressIfRunning::class.java)
    .observeOn(aapsSchedulers.main)
    .subscribe {
        aapsLogger.debug(LTag.PUMP, "Running id $id. Close request id  ${it.id}")
        if (it.id == null || it.id == id)  // ← Проверка: локальный id диалога vs переданный в событии
            if (running) dismiss()
    }
```

**Проблема:** Если `detailedBolusInfo.id` был непредвиденно изменён или обнулён после открытия диалога, то условие `it.id == id` не сработает → диалог не закроется через этот путь.

**Дополнение:** Даже если id совпадает, этот путь работает только если болюс запущен из CommandQueue. Для SMB-болюса логика может быть иной.

---

### Баг 3: onBolusProgress() не обновляет BolusProgressData.percent

**Файл:** `/pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`, строки 984–1011

```kotlin
private fun onBolusProgress(dose: Double) {
    aapsLogger.debug(LTag.PUMPCOMM, "bolus progress $dose")
    pump.inProgressBolus?.let {
        it.currentDose = dose
        val isSMB = it.detailedBolusInfo.bolusType == BS.Type.SMB

        status.updateOrAddAction(...)

        BolusProgressData.delivered = dose
        rxBus.send(EventOverviewBolusProgress.apply {
            percent = (it.currentDose / it.requestedDose * 100).roundToInt()  // ← Устанавливает EventOverviewBolusProgress.percent
            status = rh.gs(R.string.status_delivering, dose)
        })
        // ❌ НЕ устанавливает BolusProgressData.percent ← ЭТО ПРОБЛЕМА
    }
}
```

Результат:
- Первое событие прогресса (33%): `EventOverviewBolusProgress.percent = 33`, но `BolusProgressData.percent = 0`
- Второе событие (67%): `EventOverviewBolusProgress.percent = 67`, но `BolusProgressData.percent = 0`
- Завершение (100%): `EventOverviewBolusProgress.percent = 100`, но `BolusProgressData.percent = 67` (остался от последнего прогресса)

BolusProgressDialog читает `BolusProgressData.percent`, поэтому процент прогресс-бара показывается правильно, но финальное условие никогда не срабатывает.

---

## Хронология в логе

Пример из `AndroidAPS.2026-06-02.99.log`:

```
09:12:44 CommandSMBBolus added to queue
09:12:48-51 Болюс вводится (прогресс 0% → 33% → 67%)
09:12:51.065 onBolusCompleted() — EventOverviewBolusProgress(percent=100) отправлен
09:12:51.071 EventOverviewBolusProgress(percent=100) — но BolusProgressData.percent остаётся 67%
09:12:52.796 CommandSMBBolus.execute() завершён (success=true)
09:13:27 Пользователь вернулся в приложение
09:13:29 Открыт CareDialog, но BolusProgressDialog всё ещё открыт (невидим в логе, но пользователь не может закрыть)
```

Дополнительно: в логе не видно `"Dialog opened: BolusProgress"`, потому что SMB-болюс может не запускать полноценный диалог (особенно при приложении на фоне).

---

## Исправления

### Исправление 1: Синхронизировать BolusProgressData.percent в onBolusProgress()

**Файл:** `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`

В методе `onBolusProgress()` добавить:

```kotlin
private fun onBolusProgress(dose: Double) {
    aapsLogger.debug(LTag.PUMPCOMM, "bolus progress $dose")
    pump.inProgressBolus?.let {
        it.currentDose = dose
        val isSMB = it.detailedBolusInfo.bolusType == BS.Type.SMB

        status.updateOrAddAction(...)

        BolusProgressData.delivered = dose
        val progress = (it.currentDose / it.requestedDose * 100).roundToInt()
        
        // Синхронизировать оба источника данных
        BolusProgressData.percent = progress  // ← ДОБАВИТЬ ЭТУ СТРОКУ
        
        rxBus.send(EventOverviewBolusProgress.apply {
            percent = progress
            status = rh.gs(R.string.status_delivering, dose)
        })
    }
}
```

### Исправление 2: Синхронизировать BolusProgressData.percent в onBolusCompleted()

**Файл:** `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`

В методе `onBolusCompleted()` добавить:

```kotlin
private fun onBolusCompleted(dose: Double) {
    aapsLogger.debug(LTag.PUMPCOMM, "bolus completed")
    pump.inProgressBolus?.let {
        it.currentDose = dose
        it.lockHistory = false

        status.removeAction(...)
        
        BolusProgressData.delivered = BolusProgressData.insulin
        BolusProgressData.percent = 100  // ← ДОБАВИТЬ ЭТУ СТРОКУ
        
        rxBus.send(EventOverviewBolusProgress.apply {
            percent = 100
            status = rh.gs(R.string.status_delivered, dose)
        })

        Thread { getBoluses("ApexService-onBolusCompleted") }.start()
    }
}
```

### Исправление 3: Проверять процент в onResume() (дополнительная защита)

**Файл:** `ui/src/main/kotlin/app/aaps/ui/dialogs/BolusProgressDialog.kt`

В методе `onResume()` после создания подписок добавить дополнительную проверку:

```kotlin
override fun onResume() {
    super.onResume()
    aapsLogger.debug(LTag.UI, "onResume")
    if (!commandQueue.bolusInQueue())
        BolusProgressData.bolusEnded = true

    if (BolusProgressData.bolusEnded) dismiss()
    else running = true

    // Дополнительная защита: если процент уже 100 при открытии, закрыть сразу
    if (BolusProgressData.percent == 100 || BolusProgressData.delivered >= BolusProgressData.insulin) {
        binding.stop.visibility = View.INVISIBLE
        scheduleDismiss()  // Закроет через 5 секунд, или раньше если процент достигнет 100
    }

    disposable += rxBus
        .toObservable(EventPumpStatusChanged::class.java)
        .observeOn(aapsSchedulers.main)
        .subscribe { binding.status.text = it.getStatus(requireContext()) }
    
    // ... остальные подписки
}
```

---

## Влияние

**Серьёзность:** 🔴 Критичный
- Диалог невозможно закрыть вручную (`isCancelable=false`)
- Блокирует дальнейшее взаимодействие с приложением на 5+ секунд (ждём срабатывания `scheduleDismiss()`)
- Проявляется при ручных болюсах через Wear OS / автоматизацию

**Версии:** beta-apex-with-fixes  
**Тест:** Ручной болюс 0.5 Ед с Apple Watch → диалог остаётся открытым вместо автоматического закрытия

---

## Технические детали

| Параметр | Значение |
|----------|----------|
| EventOverviewBolusProgress.percent | Устанавливается, но не используется диалогом |
| BolusProgressData.percent | Остаётся на последнем значении прогресса (обычно 67%), не достигает 100 |
| EventDismissBolusProgressIfRunning | Может быть проигнорирована при неправильном id |
| BolusProgressDialog.isCancelable | false — пользователь не может закрыть вручную |
| scheduleDismiss() | Вызывается через 5 сек при BolusProgressData.percent == 100, но это условие не срабатывает |

---

## Ссылки на файлы

- `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt` (строки 984–1034)
- `ui/src/main/kotlin/app/aaps/ui/dialogs/BolusProgressDialog.kt` (строки 133–145)
- `core/interfaces/src/main/kotlin/app/aaps/core/interfaces/pump/BolusProgressData.kt`
- `core/interfaces/src/main/kotlin/app/aaps/core/interfaces/rx/events/EventOverviewBolusProgress.kt`
- `ui/src/main/kotlin/app/aaps/ui/activities/BolusProgressHelperActivity.kt`

