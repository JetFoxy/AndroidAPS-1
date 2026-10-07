# AARUY pump protocol (reverse-engineered)

Source: PR nightscout/AndroidAPS#4982 (`pump/aaruy/libs/mylibrary-release.aar`).
The AAR is pure JVM (no `.so`), 78 classes, decompiled with `jadx`. This document
records the wire protocol so the driver can be reimplemented without the binary.

Class map (original names recovered from SMAP where present):

| Obfuscated | Role |
|---|---|
| `com.aaruy.mylibrary.AABleUtil` | BLE transport + command API (Nordic BleManager) |
| `com.aaruy.mylibrary.open.data.*` | readable data models (BasalInfo, StatusInfo, …) |
| `com.base.a` | constants/util (time base, milli-unit encode) |
| `com.base.i`, `com.base.j` | little-endian byte reader / slice |
| `com.base.b`, `com.base.c`, `com.base.d` | basal item / basal info / BasalSetting |
| `com.base.e` | BasicParamSetting |
| `com.base.g` | BolusSetting |
| `com.base.n` | TempBasal |
| `com.base.o` | action command |
| `com.base.p` | CurrentStatus parser |
| `com.base.c0` | ReportDeviceInfo |
| `com.base.d0` | UUID / opcode constants |

## Transport

- BLE, Nordic UART Service (NUS):
  - service `6e400001-b5a3-f393-e0a9-e50e24dcca9e`
  - write (RX) `6e400002-b5a3-f393-e0a9-e50e24dcca9e`
  - notify (TX) `6e400003-b5a3-f393-e0a9-e50e24dcca9e`
- Device Information `0000180a-…`: firmware `00002a26`, model `00002a27`.
- CCCD `00002902-0000-1000-8000-00805f9b34fb`.
- DFU: service `0000fe59`, control `8ec90001`, packet `8ec90002`.
- Connect: autoConnect off, timeout 15 s, 2 retries; then `requestMtu(517)`,
  enable notifications, read firmware/model.

## Framing

Wire (both directions):

```
0x55 | uint16_le encryptedLen | AES-ECB-PKCS5( plaintext )
```

Plaintext (little-endian):

```
uint16_le len          // payload.len + 5
uint8     type         // 0 = read request, 1 = write request
uint16_le opcode/paramId
uint16_le seq          // per-link counter, increments per frame, wraps 0xFFFF
payload[...]
```

AES-128 ECB / PKCS5Padding, key = ASCII `Aaruyyiliao12345`
(bytes `41 61 72 75 79 79 69 6c 69 61 6f 31 32 33 34 35`).
Encrypt for TX, decrypt for RX. Encrypted payload is always a multiple of 16.

Read requests carry no payload (`len == 5`). Writes carry `payload`.

## Time base

`settingTime` / `offset` fields are **seconds since 2021-01-01 00:00 UTC**
(`1609430400000` ms), computed as `(nowMs - base) / 1000`. This value is also the
"serial" written into every command as the first `uint32` field.

## Unit encoding

- Insulin amounts and basal rates: `uint16 = round(value_U * 1000)` (milli-units).
- Durations: `uint16` minutes.

## Request opcodes (`paramId`)

| id | dir | command | payload |
|---|---|---|---|
| 0 | read | BasicParamSetting | – |
| 1 | read | BasalSetting #1 | – |
| 2 | read | BasalSetting #2 | – |
| 3 | read | BasalSetting #3 | – |
| 4 | read | BolusSetting | – |
| 6 | read | CurrentStatus | – |
| 15 | read | RealData | – |
| 21 | read | SerialNumber | – |
| 1 | write | SetupBasalInfo | BasalSetting(8) + BasalInfo |
| 4 | write | Start bolus | BolusSetting(16) |
| 5 | write | Set pump time | uint32 seconds |
| 7 | write | Start basal | uint32 time, u8=1, u8=0 |
| 8 | write | Set/cancel temp basal | TempBasal(9) |
| 9 | write | Cancel bolus | uint32 time, u8=0 |
| 10 | write | Action | uint32 time, u8 action[, u8 extra] |
| 11 | write | Clear all | u8=0 |
| 13 | write | History request | uint32 offset, u8=0, u8 kind |
| 16 | write | Confirm reply | u8 (1→0 else 1) |
| 24 | write | Set closed mode | u8 (0/1) |
| -2 | write | Enter DFU | u8=1 |
| -3 | write | Unbind | u8=1 |

`Action` byte: `1` continue inject, `2` stop basal, `3` replace device,
`4` needle push air (+ extra byte), `5` push position.
`History kind`: `0` log, `1` daily.

## Response opcodes (after decrypt, header `opcode`)

| id | payload |
|---|---|
| 0 | BasicParamSetting(32) |
| 1 | BasalInfo (`uint16 injectPerDay, u8 segment, u8 totalArea, N×3B`) |
| 2,3,4 | basal #2/#3 / bolus setting |
| 6 | CurrentStatus |
| 12 | Error (`u8 a, u8 b`) |
| 14 | LogInfo (history log) |
| 15 | RealData (`u8, …`) |
| 16 | ConfirmWarn (uint) |
| 17 | ReportDeviceInfo(8) |
| 20 | DailyInfo |
| 21 | SerialNumber (uint16) |
| 24 | ClosedMode (uint) |
| -20,-21,19 | special/no-op |

## Payload structures

BasicParamSetting (32 B):
```
uint32 settingTime
uint8  bInit
uint16 precision            // default 25
uint16 maxBasal             // ×1000, default 2000 = 2.00 U/h
uint16 originBasal          // default 500
uint8  tempBasalState
uint16 maxBolus             // ×1000, default 10000 = 10 U
uint8  bolusStep            // default 2
uint16 bolusInc             // default 2
uint8  bolusDelayState
uint16 fastBolusStep
uint16 lowAlert             // default 20
uint8  noOperateWarning
uint8  noRunWarning
uint8  closeInjectSound
uint8  softNeedleType
uint8  storageCapacity
uint8  pumpType
uint8  dailyLimit
uint8  timeZoneCorrection
uint8[2] reserved
```

CurrentStatus:
```
uint32 settingTime
uint16 remainAmount
uint8  runningStatus
// status 1 (basal) / 2 (temp basal):
u8 index, u16 curValue, u16 remainTime, u16 runningTime, [u8 basalType]
// status 3 (bolus):
u8 state, u16 curBolusNow, u16 curBolusDelay, u16 remainTime, [u8 bolusType]
// status 7 / 8 (pause/stop):
u8 index, uint32 pauseOrStopTime
```
`runningStatus`: 0 idle/ready, 1 basal, 2 temp basal, 3 bolus, 7 suspend, 8 stop.

BolusSetting (16 B):
```
uint32 settingTime
uint16 bolus          // total requested
uint16 bolusReserved[3]
uint16 bolusNow       // immediate
uint16 bolusDelayTime // extended part, minutes
```

TempBasal (9 B):
```
uint32 settingTime
uint8  state   // 1 = set, 0 = cancel
uint16 rate    // ×1000
uint16 duration// minutes
```

BasalSetting (write, id 1):
```
uint32 settingTime
uint8  totalBasal
uint8  curIndex
uint8[2] reserved
BasalInfo: uint16 injectPerDay, u8 segment, u8 totalArea, N×{u8 startTime, u16 speed×1000}
```

ReportDeviceInfo (8 B):
```
uint32 settingTime
uint8  deviceType
uint8  version
uint16 serial
```

History request (id 13): `uint32 offset, u8 0, u8 kind`.

## Not yet mapped

- Pairing/binding handshake (device scan filter, bind, PIN `getPinStr`/
  `getCode` substitution) – no separate bind command found yet.
- History log/daily record layouts (`com.base.w`, `com.base.u`) and the
  `open.data` mapping.
- RealData (`com.base.a0`), Error (`com.base.s`) semantics.
- ReportDeviceInfo flow (opcode 17) and the `x`/`pumpType` feature flag
  (`com.base.a.r()`) that toggles the extra action byte.
- Chunking of payloads larger than MTU, DFU update procedure.
- Handshake ordering observed at runtime (which frames the pump pushes after
  connect) – needs a btsnoop capture or emulator.

## Verification

- AES/framing are deterministic; implement and round-trip test.
- Command payload layouts above come from the decompiled builders whose
  `toString()` carries the field names; cross-check against a real capture
  before trusting dosing paths.
