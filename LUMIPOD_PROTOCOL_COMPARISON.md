# Lumipod Protocol vs Equil (AndroidAPS) — Comparison

## Sources

| Source | Description |
|--------|-------------|
| `Lumipod.apk` | Production app for MicroTech MD insulin pump. Decompiled to `/Users/jetcat/Projects/Dia/Lumipod_decompiled/`. Uses **native library** `libblecomm-lib.so` for core protocol. |
| `pump/equil/` | Equil pump driver in AndroidAPS. Pure Kotlin/Java reimplementation of the **same MicroTech MD protocol**. |

**Conclusion: Lumipod = Equil — they are the same pump hardware using the identical MicroTech MD BLE protocol.** The name "Equil" is the pump branding, "Lumi" is the CGM sensor branding in the MicroTech ecosystem.

---

## 1. Architectural Overview

### Lumipod APK — Layered Architecture

```
┌──────────────────────────────────────────┐
│  App Layer (Java/Kotlin)                 │
│  PumpManager / PumpModel / CgmManager    │
├──────────────────────────────────────────┤
│  Native JNI Bridge                       │
│  PumpController / PumpParser /           │
│  BleAdapter / BleController              │
├──────────────────────────────────────────┤
│  Native C/C++ library                    │
│  libblecomm-lib.so                       │
│  ┌────────────────────────────────────┐  │
│  │ LibFrame_Pack / LibFrame_Unpack    │  │
│  │ LibChecksum_GetChecksum8Bit        │  │
│  │ DevComm setStage / setSequrity     │  │
│  │ AES-GCM encryption/decryption      │  │
│  └────────────────────────────────────┘  │
├──────────────────────────────────────────┤
│  Android BLE GATT (PdaBleAdapter3)       │
│  Service: 0000F000-...-00805F9B34FB     │
│  Char:    0000F001-...-00805F9B34FB     │
└──────────────────────────────────────────┘
```

### Equil (AndroidAPS) — Pure Kotlin Reimplementation

```
┌──────────────────────────────────────────┐
│  Command Layer (Kotlin)                  │
│  CmdBasalSet / CmdTempBasalSet /         │
│  CmdLargeBasalSet / CmdHistoryGet ...    │
├──────────────────────────────────────────┤
│  Encryption (Kotlin)                     │
│  AESUtil.aesEncrypt() / decrypt()        │
│  AES-256-GCM, 12-byte IV, 16-byte tag   │
├──────────────────────────────────────────┤
│  Packet Framing (Kotlin)                 │
│  EquilPacketCodec.buildPackets()         │
│  EquilPacketCodec.parseModel()           │
│  16-byte BLE packets, CRC-8 Maxim        │
├──────────────────────────────────────────┤
│  BLE Transport (Kotlin)                  │
│  EquilBleTransportImpl                   │
│  Service: 0000F000-...-00805F9B34FB     │
│  Char:    0000F001-...-00805F9B34FB     │
└──────────────────────────────────────────┘
```

---

## 2. BLE Layer

### Service/Characteristic UUIDs

| Item | Lumipod | Equil (AAPS) |
|------|---------|-------------|
| **Service UUID** | `0000F000-0000-1000-8000-00805F9B34FB` | `0000F000-0000-1000-8000-00805F9B34FB` |
| **Characteristic UUID** | `0000F001-0000-1000-8000-00805F9B34FB` | `0000F001-0000-1000-8000-00805F9B34FB` |
| **CCC Descriptor** | `00002902-0000-1000-8000-00805F9B34FB` | `00002902-0000-1000-8000-00805F9B34FB` |
| **Scan Filter UUIDs** | `0000F000`, `0000181F`, `0000FFE0` | `0000F000` |

**Verdict: Identical UUIDs.**

### BLE Write Timing

| Parameter | Lumipod | Equil (AAPS) |
|-----------|---------|-------------|
| **Inter-packet delay** | 20ms (`mInterval=20`) or 50ms | Configurable |
| **Inter-command delay** | N/A (native handles it) | 500ms (`EQUIL_BLE_NEXT_CMD`) |
| **Write timeout** | N/A | 20ms (`EQUIL_BLE_WRITE_TIME_OUT`) |
| **Connection timeout** | 60s (`TIME_BLE_CONNNECT`) | 15s (`connectTimeOut`) |
| **Command timeout** | N/A | 22s (`timeOut`) |

---

## 3. Packet Framing

### Lumipod (Native Library)

The native library `libblecomm-lib.so` exposes these key functions (discovered via `strings`):

```
LibFrame_Initialize      - Initialize frame configuration
LibFrame_Pack            - Pack message into BLE frame
LibFrame_Unpack          - Unpack BLE frame into message
LibFrame_SetConfig       - Set frame parameters (port, op, etc.)
LibFrame_GetConfig       - Get frame parameters
LibChecksum_GetChecksum8Bit       - CRC-8
LibChecksum_GetChecksum16Bit      - CRC-16
LibChecksum_GetChecksum16Bit_CCITT - CRC-16 CCITT
LibChecksum_GetChecksum32Bit      - CRC-32
LibChecksum_GetChecksumPartial8Bit  - Partial CRC-8 update
LibChecksum_GetChecksumPartial16Bit - Partial CRC-16 update
```

The exact packet format is opaque (in native code), but from the Java side:

```java
// BleCommand = the logical command before framing
class BleCommand {
    int port;     // PORT_* (0=system, 1=comm, 2=shell, 3=glucose, 4=delivery, 5=monitor)
    int op;       // OPERATION_* (0=event, 1=set, 2=get, etc.)
    int param;    // Pump operation code (e.g., 9218=SET_BASAL_PROFILE, 4096=GET_DEVICE_INFO)
    byte[] data;  // Payload
}
```

Encryption and pairing key exchange is also done in native code via `DevComm`:
```
DevComm::setSequrityChannel(BleController*)
DevComm::setStage(BleController*, SequrityStage, const uint8_t*, size_t)
DevComm::setPacketLength(uint8_t)
DevComm::setFrameOn(bool)
```

### Equil (AAPS) — Reimplemented in Kotlin

**16-byte BLE packet format** (reconstructed in `EquilPacketCodec.kt`):

```
Byte 0-1:    Header        (0x00, 0x00) — reserved
Byte 2:      Packet length  (0x10 for full, variable for last)
Byte 3:      Payload offset (10 * i for packet i)
Byte 4:      Control byte   bit 7: end flag | bits 0-5: packet index
Byte 5:      CRC-8 Maxim    over bytes 0-4
Byte 6-15:   Payload data   (max 10 bytes per packet)
```

**First packet special payload** (bytes 6-15):
- Bytes 6-9:  First 4 bytes of encrypted payload
- Bytes 10-11: CRC-16 MODBUS of full payload (little-endian)
- Bytes 12-15: Next 4 bytes of encrypted payload

**Full payload before packetization** (`EquilCmdModel`):
```
[port: 2 bytes hex] [tag: 16 bytes hex] [iv: 12 bytes hex] [ciphertext: N bytes hex]
```

Example: `0404` + tag + iv + ciphertext

**Payload formats** (data before encryption):

| Command | Data format |
|---------|------------|
| Basal Set | `[reqIndex:4] [0x01,0x02] [48 entries × 2 bytes each = 96 bytes]` |
| Temp Basal Set | `[reqIndex:4] [0x01,0x04] [step:4] [duration_seconds:4]` |
| Temp Basal Get | `[reqIndex:4] [0x01,0x05]` |
| Bolus Set (LargeBasal) | `[reqIndex:4] [0x01,0x06] [step_value:4] [duration_zero:4]` |
| History Get | `[reqIndex:4] [0x00,0x03,0x01]` |
| Running Mode Get | `[reqIndex:4] [0x00,0x01,0x01]` |
| Confirm/Ack | `[reqIndex:4] [0x00,0xXX,0x01]` |

---

## 4. CRC/Checksum Algorithms

### Equil (AAPS) — CRC-8 Maxim (per-packet)

```kotlin
// Polynomial: 0x8C (reversed 0x31)
// Init: 0x00
// RefIn: true, RefOut: true
// XOR Out: 0x00
fun crc8Maxim(source: ByteArray): Int {
    var crc = 0x00
    val poly = 0x8C
    for (b in source) {
        crc = crc xor (b.toLong() and 0xFFL).toInt()
        repeat(8) {
            if ((crc and 0x01) != 0)
                crc = (crc shr 1) xor poly
            else
                crc = crc shr 1
        }
    }
    return crc xor 0x00
}
```

### Equil (AAPS) — CRC-16 MODBUS (full payload)

```kotlin
// Polynomial: 0xA001
// Init: 0xFFFF
fun getCRC(bytes: ByteArray): ByteArray {
    var crc = 0xFFFF
    for (b in bytes) {
        crc = crc xor (b.toInt() and 0xFF)
        repeat(8) {
            if ((crc and 1) != 0)
                crc = (crc shr 1) xor 0xA001
            else
                crc = crc shr 1
        }
    }
    return crc.toBytes() // little-endian
}
```

### Lumipod — CRC in Native

The native library has multiple CRC variants:
- `LibChecksum_GetChecksum8Bit` — CRC-8 table-based (likely same Maxim variant)
- `LibChecksum_GetChecksum16Bit` — CRC-16 MODBUS
- `LibChecksum_GetChecksum16Bit_CCITT` — CRC-16 CCITT (likely for CGM)
- `LibChecksum_GetChecksum32Bit` — CRC-32
- `LibChecksum_GetChecksumPartial8Bit/16Bit` — Streaming CRC

The exact CRC-8 polynomial would be verified by analyzing the `.rodata` section.

---

## 5. Encryption

### Both: AES-256-GCM

| Parameter | Lumipod | Equil (AAPS) |
|-----------|---------|-------------|
| **Algorithm** | AES/GCM/NoPadding | AES/GCM/NoPadding |
| **IV length** | 12 bytes | 12 bytes |
| **Tag length** | 128 bits (16 bytes) | 128 bits (16 bytes) |

### Key Derivation

**Both use the same key derivation:**

```kotlin
// Step 1: SHA-256 of "Equil" (8 bytes)
val defaultKey = SHA256("Equil").slice(2..17)  // 16 bytes from offset 2

// Step 2: SHA-256 of user password
val passwordKey = SHA256(userPassword).slice(2..17)  // 16 bytes from offset 2

// Step 3: Concatenate
val aesKey = defaultKey + passwordKey  // 32 bytes = AES-256
```

**Lumipod** does this in native code (`setKey()`, `pair()`).
**Equil** does this in Kotlin (`AESUtil.getEquilPassWord()`).

### Pairing/Key Exchange

The Lumipod native library handles pairing via `DevComm`:
```
DevComm::setSequrityChannel(controller)
DevComm::setStage(controller, stage, key_data, key_len)
```

This involves multiple stages of key exchange between phone and pump.

---

## 6. Port-Based Addressing

Both use the concept of **ports** to address different pump subsystems:

| Port | Name | Purpose |
|------|------|---------|
| 0 | PORT_SYSTEM | Device info, busy state, memory |
| 1 | PORT_COMM | RF state, signal, BLE bond state |
| 2 | PORT_SHELL | Log/system access |
| 3 | PORT_GLUCOSE | CGM glucose data |
| 4 | PORT_DELIVERY | **Insulin delivery control** — basal, bolus, temp basal |
| 5 | PORT_MONITOR | Status, history, battery, events |

**In Lumipod**, the `BleCommand` explicitly carries a `port` field.
**In Equil (AAPS)**, the port is encoded as the first 2 bytes of the hex payload:
- `port = "0404"` for delivery port (0x04 = PORT_DELIVERY, repeated? or `port + 0x0F0F` mask?)
- `port = "0F0F"` in `DEFAULT_PORT`

---

## 7. Pump Command Set (DELIVERY Port Operations)

### Lumipod — PumpOperation Codes

**GET commands (read from pump):**

| Constant | Code | Description |
|----------|------|-------------|
| `GET_DEVICE_INFO` | 4096 (0x1000) | Serial, firmware version, capacity |
| `GET_MODE` | 5120 (0x1400) | Run mode (0=SUSPEND, 1=RUN, 2=STOP) |
| `GET_DELIVERY_BUSY` | 5121 | Check if pump is delivering |
| `GET_BASAL_PROFILE` | 5122 | 48 half-hour basal rates |
| `GET_BOLUS` | 5123 | Active bolus info |
| `GET_TEMPORARY_PROFILE` | 5124 | Active temp basal |
| `GET_SETTING` | 5125 | Pump settings |
| `GET_HISTORY` | 5377 (0x1501) | Event history log |
| `GET_CAPACITY` | 5385 | Insulin reservoir capacity |
| `GET_SMART_MODE` | 4871 | Auto mode settings |
| `GET_LOWGLUCOSE_PAUSE` | 4875 | Low glucose pause status |
| `GET_AUTO_FUNCTION` | 4878 | Auto function state |
| `GET_AUTO_HYPE_THRESHOLD` | 4879 | Hyper threshold |
| `GET_AUTO_ACTIVE_STATE` | 4364 | Auto active state |
| `GET_OCCLUSION` | 13570 | Occlusion status |

**SET commands (write to pump):**

| Constant | Code | Description |
|----------|------|-------------|
| `SET_SELF_MODE` | 8194 | Self-test mode |
| `SET_ALARM_TEST` | 8195 | Test alarm |
| `SET_MODE` | 9216 (0x2400) | Set run mode |
| `SET_BASAL_PROFILE` | 9218 | Write 48 basal rates |
| `SET_BOLUS_PROFILE` | 9219 | Configure bolus settings |
| `SET_TEMPORARY_PROFILE` | 9220 | Set temp basal |
| `SET_TEMPORARY_PROFILE_` | 9228 | Alternative temp basal? |
| `SET_SETTING` | 9221 | Write pump settings |
| `SET_REWINDING` | 9222 | Rewind/reset motor |
| `SET_PRIMING` | 9223 | Prime/fill infusion set |
| `SET_PLUNGER_POSITION` | 9224 | Motor plunger position |
| `SET_BOLUS_RATIO` | 9226 | Bolus ratio |
| `SET_FACTORY_MODE` | 9235 | Factory/test mode |
| `SET_DATETIME` | 9472 | Set pump time |
| `SET_EVENT_CONFIRMED` | 9474 | Confirm event receipt |
| `SET_SMART` | 8960 | Smart/Auto mode config |
| `SET_SMART_GLUCOSE` | 8963 | Auto mode glucose target |
| `SET_SLF` | 8964 | Self-adjustment flag |
| `SET_GLUCOSE_SLEEP` | 8965 | Sleep target config |
| `SET_GLUCOSE_SPORT` | 8966 | Exercise target config |
| `SET_SUBMIT_GLUCOSE` | 8968 | Submit glucose value for auto mode |
| `SET_EVENT_INSULIN_TIME` | 8969 | Insulin event time |
| `SET_EVENT_INSULIN` | 8970 | Insulin event |
| `SET_LOWGLUCOSE_PAUSE` | 8971 | Low glucose pause config |
| `SET_AUTO_HYPE_THRESHOLD` | 8975 | Hyper threshold |
| `SET_AUTO_ACTIVE_STATE` | 8460 | Auto active state |
| `SET_CGMS_SN` | 8458 | CGM sensor serial number |

### Equil (AAPS) — Command Mapping

The Equil driver maps to the same operations but uses a different data encoding approach:

| AAPS Command Class | Equivalent PumpOperation | Data Format |
|-------------------|------------------------|-------------|
| `CmdBasalSet` | SET_BASAL_PROFILE (9218) | `[idx:4][0x01,0x02][96 bytes basal rates]` |
| `CmdBasalGet` | GET_BASAL_PROFILE (5122) | `[idx:4][0x00,0x02,0x01]` |
| `CmdTempBasalSet` | SET_TEMPORARY_PROFILE (9220) | `[idx:4][0x01,0x04][step:4][time_sec:4]` |
| `CmdTempBasalGet` | GET_TEMPORARY_PROFILE (5124) | `[idx:4][0x01,0x05]` |
| `CmdLargeBasalSet` (bolus) | SET_BOLUS_PROFILE (9219) | `[idx:4][0x01,0x06][step:4][0x00:4]` |
| `CmdExtendedBolusSet` | SET_TEMPORARY_PROFILE (9220) | `[idx:4][0x01,0x04][step:4][time_sec:4]` |
| `CmdRunningModeGet` | GET_MODE (5120) | `[idx:4][0x00,0x01,0x01]` |
| `CmdHistoryGet` | GET_HISTORY (5377) | `[idx:4][0x00,0x03,0x01]` |
| `CmdSettingSet` | SET_SETTING (9221) | `[idx:4][0x01,0x03][settings:12]` |
| `CmdTimeSet` | SET_DATETIME (9472) | `[idx:4][0x01,0x09][datetime:4]` |
| `CmdModelSet` | SET_SELF_MODE (8194) | `[idx:4][0x01,0x07]` |
| `CmdStepSet` | SET_PRIMING/REWINDING | `[idx:4][0x01,0x08][step:2]` |
| `CmdPair` | PAIR (BleOperation=4) | `[idx:4][0x01,0x00][password:16]` |
| `CmdUnPair` | UNPAIR (BleOperation=5) | `[idx:4][0x02]` |

---

## 8. Command/Response Flow

### Lumipod (Native)

```
┌──────┐                  ┌──────┐     ┌──────────────┐     ┌──────┐
│ App  │   PumpController │native│     │ libblecomm-lib │     │ Pump │
│      │  .getBasalProfile() ────►     │                │     │      │
│      │                  │      │     │ frame(port,op,  │     │      │
│      │                  │      │     │  param, data)   │────►│      │
│      │                  │      │     │ encrypt (AES)   │     │      │
│      │                  │      │     │ packetize (BLE) │     │      │
│      │                  │      │     │                 │     │      │
│      │                  │      │     │                 │◄────│      │
│      │                  │      │     │ depacketize     │     │      │
│      │                  │      │     │ decrypt         │     │      │
│      │                  │      │     │ validate CRC    │     │      │
│      │  MessageCallback ◄────────    │                 │     │      │
│      │  .onReceive(port,             │                 │     │      │
│      │    success, data)             │                 │     │      │
└──────┘                  └──────┘     └──────────────┘     └──────┘
```

### Equil (AAPS) — Explicit Kotlin Flow

```
┌──────┐          ┌──────┐    ┌────────────┐    ┌──────┐    ┌──────┐
│Manager│  Cmd*  │AESUtil│    │PacketCodec │    │BLE   │    │ Pump │
│      │────────►│      │    │            │    │      │    │      │
│      │  data   │encrypt│    │            │    │      │    │      │
│      │         │(AES)  │    │            │    │      │    │      │
│      │         │tag+iv │    │            │    │      │    │      │
│      │         │+cipher│    │            │    │      │    │      │
│      │         ├──────►│    │            │    │      │    │      │
│      │         │       │pkt │            │    │      │    │      │
│      │         │       │16B │ write()    │    │      │    │      │
│      │         │       │──────┬────────►│    │──────►│      │
│      │         │       │      │          │    │      │      │
│      │         │       │      │          │◄───│◄─────│      │
│      │         │       │      │validate  │    │      │      │
│      │         │       │      │CRC-8     │    │      │      │
│      │         │       │◄─────┘reassemble│    │      │      │
│      │         │       │      │payload   │    │      │      │
│      │         │decrypt│◄─────┤          │    │      │      │
│      │         │◄──────┤      │          │    │      │      │
│      │◄────────┤       │      │          │    │      │      │
│      │ decode  │       │      │          │    │      │      │
└──────┘         └──────┘    └────────────┘    └──────┘    └──────┘
```

---

## 9. Data Encoding

### Insulin Units

**Both use the same unit conversion:**

| Item | Conversion |
|------|-----------|
| **Basal rate step** | `1 step = 0.00625 U/h` (factor `1/160`) |
| **Bolus step** | `1 step = 0.05 U` (factor `1/20`) |

### Basal Rate Encoding (Equil)

```kotlin
// Rate in U/h -> step value
fun decodeSpeedToUH(rateUH: Double): Int {
    return (rateUH / 0.00625).toInt()
}

// Step value -> Rate in U/h
fun internalDecodeSpeedToUH(step: Int): Float {
    return step * 0.00625f
}
```

### Temp Basal / Bolus Step Encoding (Equil)

```kotlin
// Bolus: insulin_amount -> step
step = (insulin / 0.05 * 8).toInt() / 2

// Temp basal: insulin rate -> step
step = (rateUH / 0.05 * 8).toInt() / 2
```

### Date/Time Encoding

**Pump datetime format** (from history/decodeData):
```
Bytes 0-5:   Date (year offset from 2000, month, day, hour, minute, second) [big-endian]
Bytes 6-9:   Battery / insulin / rate / index [little-endian multi-byte]
Bytes 10-15: Port / type / level / parameter / reserved / reserved
```

---

## 10. Event/Alarm Types

### Lumipod — PumpEventType

| Event | Code | Description |
|-------|------|-------------|
| `ALARM_PUMP_CAPACITY_EMPTY` | 327682 | Insulin reservoir empty |
| `ALARM_PUMP_RESERVOIR_EMPTY` | 262402 | Reservoir depleted |
| `ALARM_PUMP_OCCLUSION` | 262658 | Occlusion detected |
| `ALARM_PUMP_MOTOR_ERROR` | 262914 | Motor failure |
| `ALARM_PUMP_ABNORMAL_DELIVER_STOP` | 327938 | Abnormal delivery stop |
| `ALARM_PUMP_AUTO_OFF` | 263682 | Auto-off triggered |
| `ALARM_PUMP_BUTTON_ERROR` | 328194 | Button malfunction |
| `NOTIFICATION_PUMP_PRIMING` | 263936 | Priming in progress |
| `NOTIFICATION_PUMP_REWINDING` | 264192 | Rewinding/resetting |
| `NOTIFICATION_PUMP_TEMPBASEL_BEGIN` | 264704 | Temp basal started |
| `NOTIFICATION_PUMP_TEMPBASEL_END` | 264960 | Temp basal ended |
| `NOTIFICATION_AUTO_LOW_GLUCOSE` | 199936 | Low glucose (auto mode) |
| `EVENT_RECORD_BOLUS` | 2100 | Bolus delivered (history record) |
| `NOTIFICATION_PUMP_DELIVER_RATE_CHANGED` | 262144 | Rate change |
| `WARNING_SMART_GLUCOSE_MISS` | 197633 | No recent CGM reading |
| `WARNING_PUMP_CAPACITY_LOW` | 327681 | Low insulin warning |
| `WARNING_PUMP_RESERVOIR_LOW` | 262401 | Low reservoir warning |

### Equil (AAPS) — Event Constants

The Equil driver decodes events from port/type/level bytes (see `EquilManager.decodeData()`):
```
Byte 25: port
Byte 26: level
Byte 27: type (parm)
```

Events routed through `EventEquilAlarm`, `EventEquilDataChanged`, `EventEquilModeChanged`.

---

## 11. Run Modes

### Both

| Mode | Code | Description |
|------|------|-------------|
| SUSPEND | 0 | Delivery suspended |
| RUN | 1 | Normal delivery |
| STOP | 2 | Delivery stopped |

### Lumipod Additional Modes

The native library tracks `PumpRunState` and `PumpAutoModeState`:
- **Auto Mode**: Smart closed-loop delivery (values from pump event history)
- **Auto states**: AUTO_SLEEP, AUTO_SPORT, etc.

---

## 12. Native Library Functions

### libblecomm-lib.so — Key Exports

| Function | Purpose |
|----------|---------|
| `PumpController` | All JNI pump methods (get/set) |
| `CgmController` | All JNI CGM methods |
| `BgmController` | All JNI BGM methods |
| `AidexXController` | AiDEX X CGM methods |
| `PumpParser` | Parse raw bytes to pump entities |
| `CgmParser` | Parse raw bytes to CGM entities |
| `BgmParser` | Parse raw bytes to BGM entities |
| `AidexXParser` | Parse raw bytes to AiDEX X entities |
| `BleAdapter` | JNI bridge for BLE callbacks |
| `LibFrame_*` | Packet framing (pack/unpack/config) |
| `LibChecksum_*` | CRC calculations (8/16/32 bit) |
| `DevComm::*` | Device communication (security, framing, packet length) |

---

## 13. Security/Pairing Flow

### Lumipod (Native)

```
1. setHostAddress(deviceId_md5)     — Set app identifier
2. pair()                           — Initiate pairing sequence
3. DevComm::setSequrityChannel()    — Establish encrypted channel
4. DevComm::setStage(stage1, ...)   — Key exchange stage 1
5. DevComm::setStage(stage2, ...)   — Key exchange stage 2
6. register()                       — Register with pump
7. Messages now encrypted/decrypted automatically by native lib
```

### Equil (AAPS) — Reimplemented

```
1. CmdPair(password)                — [idx:4][0x01,0x00][password:16]
2. Pump responds with confirmation
3. Manual AES key construction: SHA256("Equil") + SHA256(password)
4. All subsequent messages encrypted with AESUtil.aesEncrypt()
5. Messages decrypted with AESUtil.decrypt()
```

---

## 14. Key Difference: Native vs Reimplemented

| Aspect | Lumipod APK | Equil (AAPS) |
|--------|-------------|-------------|
| **Implementation** | Native C/C++ (libblecomm-lib.so) | Pure Kotlin |
| **Packet framing** | `LibFrame_Pack`/`Unpack` (native) | `EquilPacketCodec` (Kotlin) |
| **Encryption** | Built into native DevComm | `AESUtil` (Kotlin) |
| **CRC** | Multiple variants in native lib | CRC-8 Maxim + CRC-16 MODBUS |
| **Command interface** | `PumpOperation` constants + native methods | `Cmd*` classes + manual payload construction |
| **Response parsing** | `PumpParser` native methods | Manual byte parsing in `EquilManager` |
| **Pairing** | Native multi-stage key exchange | Single `CmdPair` + manual AES key |
| **CGM support** | Full AiDEX X / G7 CGM integration | Only pump control |
| **Auto mode** | Full closed-loop with CGM | Basic temp basal + bolus |
| **Codebase size** | Native .so + Java wrappers | ~50 Kotlin files |

---

## 15. Equil Data Flow Details (AAPS)

### Sending a Command

```
1. BaseCmd subclass creates plaintext payload  (e.g., CmdBasalSet.getFirstData())
2. AESUtil.aesEncrypt(key, data)
   └─> returns EquilCmdModel { tag, iv, ciphertext }
3. EquilPacketCodec.buildPackets(equilCmdModel, port, reqIndex, time)
   ├─> Assembles hex string: port + tag + iv + ciphertext
   ├─> Calculates CRC-16 MODBUS of full payload
   └─> Splits into 16-byte BLE packets with CRC-8 Maxim headers
4. EquilResponse holds list of ByteBuffer packets
5. BLE transport writes each 16-byte packet to GATT characteristic
6. Pump echoes back each packet (ACK on characteristic notification)
7. EquilPacketCodec.validatePacket() checks CRC-8 for each received packet
8. After all packets echoed, response payload is reassembled
9. AESUtil.decrypt() decrypts ciphertext -> plaintext response
10. Command.decodeEquilPacket() / decodeConfirm() interprets response
```

### Reading History

```
1. CmdRunningModeGet -> returns current run mode + event index
2. CmdHistoryGet(index) -> fetches one history event by index
3. Loop: increment index, fetch next event (max 20 iterations per cycle)
4. Each history event: 24 bytes decoded in EquilManager.decodeHistory()
   - Date/time (year-2000, month, day, hour, min, sec)
   - Battery level
   - Insulin remaining
   - Current basal rate
   - Port/type/level/parm (event type classification)
5. Stored in EquilHistoryPump database
```

---

## 16. Closed-Loop (ИПЖ) Protocol — Lumipod Smart Mode vs openAPS AMA

### 16.1 Архитектурная разница: где живёт алгоритм

| | Lumipod Smart Mode | openAPS AMA |
|---|---|---|
| **Где выполняется алгоритм** | **На помпе** (firmware) | **На телефоне/RPi** |
| **Роль телефона/приложения** | Передаёт CGM и параметры | Вычисляет дозу, отправляет команды |
| **Роль помпы** | Считает и реализует дозу | Тупо выполняет команды (temp basal) |
| **Прозрачность** | Чёрный ящик (native .so) | Открытый код (JavaScript oref) |
| **Механизм управления** | Автоматическая скорость базала | Temp basal каждые 5 минут |

Это фундаментальное отличие: **Lumipod — это in-pump closed loop**, а **openAPS — off-pump closed loop**.

---

### 16.2 Что приложение передаёт помпе в Smart Mode

Весь алгоритм живёт во встроенном ПО помпы. Приложение лишь снабжает его данными:

```
Инициализация Smart Mode:
  setIsfs(float[] ISFs)              — 48 значений ISF (чувствительность), одно на каждые 30 мин
  setActiveInsulinTime(float hours)  — DIA (длительность действия инсулина), в часах
  setInsulinCount(float TDD)         — суточная доза (TDD), в единицах
  setGlucoseTarget(112.5f, 140.40f)  — целевой диапазон глюкозы (мг/дл), обычный: 6.25–7.8 ммоль/л

Специальные режимы:
  setSleepTarget(112.5f, 120.6f, schedule[])  — цель на время сна: 6.25–6.7 ммоль/л
  setSportTarget(140.40f, 160.2f, durationSec) — цель при физнагрузке: 7.8–8.9 ммоль/л

Регулярно (от CGM):
  setGlucose(float mgDl)             — передаёт текущую глюкозу от CGM/сенсора
  setSubmitGlucose(float mgDl)       — подтверждение замера (после замера глюкометром)

Порог паузы при гипо:
  setAutoPause(int thresholdMgDl)    — автоостановка при гипогликемии
```

Помпа сама вычисляет корректировку базала и реализует её без дополнительных команд с телефона.

---

### 16.3 Параметры алгоритма — сравнение

| Параметр | Lumipod Smart Mode | openAPS AMA |
|---|---|---|
| **ISF (чувствительность к инсулину)** | 48 значений × 30 мин = сутки | Одно значение (или расписание) |
| **DIA (длит. действия инсулина)** | `setActiveInsulinTime()` в часах | `dia` в oref0, обычно 3–6 ч |
| **Суточная доза TDD** | `setInsulinCount(TDD)` | Используется в autosens / autoISF |
| **Базовый профиль** | `setBasalProfile(float[48])` | Profile в Nightscout/AAPS |
| **Целевой диапазон BG** | `setGlucoseTarget(lo, hi)` | `target_bg` / `min_bg`, `max_bg` |
| **Коэффициент углеводов (ICR/CR)** | ❌ **Не передаётся** в pump в Smart Mode | `carb_ratio` — ключевой параметр AMA |
| **IOB** | Вычисляется помпой внутри | Вычисляется oref на основе истории |
| **COB / активные углеводы** | ❌ **Нет** | ✅ Ключевая фича AMA vs MA |
| **Предсказание ГК** | ✅ Вероятно, внутри помпы | ✅ `bgFuture` прогноз в oref |
| **Микроболюсы** | ❌ Не реализованы явно | ✅ SMB (Super Micro Bolus) в oref1 |

---

### 16.4 Цикл управления — сравнение

#### Lumipod Smart Mode (цикл управления внутри помпы)

```
[CGM] --setGlucose()--> [Помпа]
                          │
                          ├── Внутренний алгоритм (firmware):
                          │   - BG + ISF → ошибка BG
                          │   - Текущий IOB (из истории доз)
                          │   - TDD → автонастройка чувствительности
                          │   - Предсказание BG
                          │   └── Новая скорость базала
                          │
                          └── Реализует базал → [Пациент]
```

Телефон не участвует в расчёте дозы. Только подаёт CGM.

#### openAPS AMA (цикл управления на телефоне, каждые 5 мин)

```
[CGM] --BG--> [oref0/AAPS]
                  │
                  ├── Вычисляет:
                  │   - delta (изменение BG)
                  │   - IOB (из истории болюсов + базала)
                  │   - COB (активные углеводы: AMA = "Advanced Meal Assist")
                  │   - eventual_BG = BG - IOB*ISF + COB*ISF/CR
                  │   - required_rate = (target - eventual_BG) / ISF * ...
                  │
                  └── setTemporaryProfile(rate, 30min) --> [Помпа]
                      Помпа тупо выполняет команду temp basal
```

---

### 16.5 Что умеет/не умеет openAPS AMA, чего нет в Smart Mode

| Возможность | Smart Mode | AMA |
|---|---|---|
| **Учёт COB (углеводов на борту)** | ❌ | ✅ Ключевое отличие AMA от MA |
| **Предотвращение постпрандиального пика** | ⚠️ Ограниченно (нет CR) | ✅ Через COB прогноз |
| **Ограничение максимального IOB** | Вероятно, да (firmware) | ✅ `max_iob` настраивается |
| **Сбой CGM → откат на базальный профиль** | Через`setAutoPause` | ✅ `suspend_zeros_iob` |
| **Открытый код** | ❌ | ✅ JavaScript oref0 |
| **Дистанционная настройка** | Через приложение | ✅ Nightscout + AAPS |
| **Микроболюсы** | ❌ | ✅ SMB (oref1/AAPS) |
| **AutoISF / DynamicISF** | ❌ | ✅ (как в нашем форке) |

---

### 16.6 Проблемы совместимости при интеграции Equil в AAPS как ИПЖ

Поскольку алгоритм Smart Mode живёт в прошивке помпы, при использовании AAPS + Equil возможны **два принципиально разных сценария**:

#### Сценарий A: AAPS управляет помпой (openAPS-стиль)
```
AAPS/oref → CmdTempBasalSet → Equil pump
```
- ✅ Полностью работает: Equil поддерживает `SET_TEMPORARY_PROFILE`
- ✅ AAPS контролирует алгоритм (AMA/SMB/AutoISF)
- ❌ Smart Mode помпы должен быть ВЫКЛЮЧЕН (он будет конкурировать)
- ❌ Equil driver не передаёт `SET_SMART` / `setAutoMode` — и это правильно

#### Сценарий B: Smart Mode помпы + AAPS как монитор
```
AAPS → setGlucose() → pump internal algorithm → basal
```
- ❌ Equil driver в AAPS этого не делает
- ❌ Конфликт: AAPS тоже будет отправлять temp basals
- ❌ Требует специальной поддержки (новые команды)

**Вывод**: текущий Equil driver в AAPS реализует Сценарий A. Smart Mode помпы и AAPS нельзя использовать одновременно — они конкурируют за управление базалом.

---

## 17. Summary

Lumipod (the APK) and Equil (the AAPS driver) use the **identical MicroTech MD BLE protocol** but with different implementation approaches:

- **Lumipod** relies on a proprietary native C/C++ library that handles all protocol details internally
- **Equil in AAPS** reimplements the full protocol stack in pure Kotlin, reverse-engineered from the BLE communication patterns

The AAPS reimplementation is functionally sufficient for diabetes management (basal profiles, temp basals, boluses, history) but lacks the native library's full feature set (CGM integration, auto mode, security key exchange stages).

Key findings for anyone working with this protocol:
1. BLE UUIDs are fixed: Service `0000F000-...`, Characteristic `0000F001-...`
2. Packet layer uses 16-byte frames with CRC-8 Maxim header
3. Payload layer uses AES-256-GCM encryption (key = SHA256("Equil")[:16] + SHA256(password)[:16])
4. Command addressing uses a port+opcode model (port=4 for delivery)
5. Insulin encoding: basal = step × 0.00625 U/h, bolus = step × 0.05 U
