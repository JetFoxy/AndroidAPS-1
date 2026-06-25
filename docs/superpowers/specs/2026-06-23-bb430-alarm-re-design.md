# bb430 Alarm Error Handling RE — Design

**Date:** 2026-06-23  
**Branch:** 4.0-apex-integration  
**RE source:** `/Users/jetcat/Projects/Dia/apex-re-bb430/` (outside git)

---

## Goal

Extract two things from the decompiled Blueberry 4.30 (bb430) Flutter/Dart app:

1. **Alarm taxonomy** — which `AlarmType` codes the official app treats as urgent (sound + full-screen) vs. warning (silent notification) vs. info. Output feeds `ALARM_UNIFICATION_PLAN.md` Phase 3 deferred item: "Apex driver alarm taxonomy."

2. **Protocol / ACK map** — whether bb430 sends a BLE write command to the pump after an alarm is received (dismiss / acknowledge), and if so, which `ApexWriteCommandId` value and packet format. Output feeds `ApexService.kt` (currently sends no ACK after alarm receipt).

---

## What we already have (from prior Blutter run)

- **`objs.txt`** — complete `AlarmType` enum (all 27 values + codes confirmed against AAPS `Alarm.kt`)
- **`pp.txt`** — Russian UI strings for every alarm type; `pump_alarm_channel` channel config object; `setupCriticalNotificationChannel` function reference; `ApexWriteCommandId.` string (enum exists but values not yet extracted)
- **`asm/`** — 711 pseudo-decompiled Dart files (many bodies are stubs, `size: -0x1`)
- **`blutter_frida.js`** — Frida hook stubs with function addresses from Blutter

Tools available:
- `/opt/homebrew/Cellar/binutils/2.46.1/bin/objdump` (GNU Binutils 2.46.1)
- `libapp.so` at `apex-re-bb430/libs/arm64-v8a/libapp.so`

---

## Pipeline A — Taxonomy

### Steps

1. **Extract notification importance refs** from `objs.txt`  
   Find the `eGa@59ea71` / `eGa@59ea91` objects referenced in `pump_alarm_channel` config — they hold the Android `NotificationImportance` value.

2. **Find alarm dispatch class in `asm/`**  
   Grep for references to `AlarmType` enum class (class tag `VI`) in asm files — the class that switches on `AlarmType` and calls the notification builder.

3. **`objdump` the alarm notification builder**  
   Using the address from the asm file, disassemble the function that creates the pump alarm notification. Look for: channel assignment (`pump_alarm_channel` vs a silent channel), `fullScreenIntent` flag, and any per-alarm-code branch.

### Expected output

Table: `AlarmCode → severity` with `urgency` column (`URGENT` / `WARNING` / `INFO`):

| AlarmType | Code | Preliminary | Confirmed by |
|-----------|------|-------------|--------------|
| NoDosage, NoDelivery | 0x10d, 0x108 | URGENT | objdump |
| DeadBattery, BatteryError | 0x105, 0x106 | URGENT | objdump |
| NoReservoir | 0x10f | URGENT | objdump |
| ResetError, CommunicationError | 0x109, 0x10a | URGENT | objdump |
| MotorError, MotorAbnormal, MotorPowerAbnormal | 0x10b, 0x206, 0x207 | URGENT | objdump |
| BolusOrBasalDoseAbnormal, PressureAbnormal | 0x208, 0x20b | URGENT | objdump |
| LowBattery, LowReservoir | 0x101, 0x104 | WARNING | objdump |
| ButtonError, ScreenError | 0x103, 0x201 | WARNING | objdump |
| TDDLimitTriggered, ConnectionAnomaly | 0x10e, 0x209 | WARNING | objdump |
| CheckGlucose | 0x102 | WARNING | objdump |
| FRAMError, ClockError, EncoderError, TimeError, TimeAnomalyError | 0x202, 0x204, 0x10c, 0x107, 0x203 | **TBD** | objdump |
| Reserved1, Reserved2 | 0x205, 0x20a | INFO | — |

---

## Pipeline B — Protocol / ACK

### Steps

1. **Extract `ApexWriteCommandId` enum values** from `objs.txt`  
   Pattern: same structure as `AlarmType` (` Super!_Enum { off_8: int(<index>), off_10: "<name>" }, off_14: int(<code>)`).

2. **Find alarm response function in `asm/`**  
   Grep for files that reference the alarm handler + any BLE write immediately after. Also grep for function names containing "ack", "clear", "dismiss", "alarm" + "write" or "send".

3. **`objdump` the alarm dismiss / write path**  
   Disassemble the function that fires after user interaction with an alarm card. Look for: call to the BLE write characteristic, `ApexWriteCommandId` constant loaded into register.

### Three scenarios to distinguish

| Scenario | Description | AAPS action needed |
|----------|-------------|-------------------|
| No ACK | Pump clears alarm on next heartbeat; app only reads | None — current AAPS behaviour is correct |
| Explicit ACK | App writes `clearAlarm(code)` to pump via BLE | Add write command to `ApexService.onAlarmsChanged()` |
| Embedded ACK | ACK baked into heartbeat or Status request | Verify AAPS heartbeat already covers it |

---

## Deliverables

### RE findings (in `doc/apex-re/`, gitignored)

```
doc/apex-re/bb430-alarm-error-handling.md
```

Contains: completed taxonomy table + confirmed ACK scenario + ApexWriteCommandId enum (if found).

### Repository changes (done by opencode)

**1. `ALARM_UNIFICATION_PLAN.md`** — new section:

```markdown
## Apex Alarm Taxonomy (from bb430 RE)

<taxonomy table from findings>

These severity assignments close the Phase 3 deferred item
"per-driver pump-alarm taxonomy" for the Apex driver.
```

**2. Execute `fix-apex-alarm-button-error.md`** — mechanical edit already fully specified:
- `ApexService.kt` — add explicit `when` branches for all unnamed alarms
- `ApexService.kt` — correct `isUrgent` using taxonomy table
- `pump/apex/src/main/res/values/strings.xml` — add 9 new alarm strings + fix `%s` format

**3. If ACK needed (Scenario 2)** — add note to `ApexService.kt` plan:
- Call to-be-added `sendAlarmAck(alarm)` inside `onAlarmsChanged()` after notification is posted.

### Opencode task file

```
doc/apex-re/opencode-task.md
```

Self-contained instructions for opencode to consume findings and execute the two repository changes above without needing the full bb430 RE context.

---

## Constraints

- RE files stay in `doc/` (gitignored). Never commit decompile artifacts to the repo.
- Only `values/strings.xml` (English) is touched. No translated files.
- `Alarm` enum in `PumpObjects.kt` is NOT changed — all codes are already correct.
- `Reserved1` / `Reserved2` stay in the `else` branch of the `when` — do not add explicit cases for unknown codes.
- Compile check after edit: `./gradlew :pump:apex:compileDebugKotlin --quiet --no-daemon 2>&1 | tail -30`
