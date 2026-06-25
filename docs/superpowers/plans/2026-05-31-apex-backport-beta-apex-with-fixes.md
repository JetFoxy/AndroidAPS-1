# Apex Backport to beta-apex-with-fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Backport all functional Apex pump fixes from `beta-3.4.2.2-apex` (v3.4.2.2) to `beta-apex-with-fixes` (v3.3.2.0), adapting for API differences.

**Architecture:** Cherry-pick logic (not commits) file-by-file. API differences between branches (Preferences import path, batteryLevel nullability, lastDataTime signature, Instantiator vs Provider, EventOverviewBolusProgress singleton) must be preserved — port only the functional changes.

**Tech Stack:** Kotlin, Android, Dagger 2, RxJava 3, AAPS pump API v3.3.2

**Worktree:** `/tmp/beta-apex-with-fixes-build` (branch `beta-apex-with-fixes`)

---

## API Difference Reference

Keep these as-is in beta-apex-with-fixes (DO NOT change to match production):

| Production (3.4.2.2) | beta-apex-with-fixes (3.3.2.0) |
|---|---|
| `import app.aaps.core.keys.interfaces.Preferences` | `import app.aaps.core.keys.Preferences` |
| `batteryLevel: Int?` | `batteryLevel: Int` (with `?: 0`) |
| `override val lastDataTime: Long` | `override fun lastDataTime(): Long` |
| `pumpEnactResultProvider: Provider<PumpEnactResult>` | `instantiator: Instantiator` |
| `pumpSpecificShortStatus()` | `shortStatus()` |
| `updateExtendedJsonStatus()` as override | keep as private |
| No `getJSONStatus()` | keep existing implementation |
| `ownPreferences = listOf(...)` constructor param | not in PumpPluginBase 3.3.2 — omit |
| `EventOverviewBolusProgress(rh, delivered=..., id=...)` | `EventOverviewBolusProgress.apply { percent=...; status=... }` |
| `preferences` as constructor param in PumpPluginBase | not passed — keep `private val preferences` |

---

## Files Modified

| File | Tasks |
|---|---|
| `pump/apex/src/main/kotlin/app/aaps/pump/apex/connectivity/ApexBluetooth.kt` | 1 |
| `pump/apex/src/main/kotlin/app/aaps/pump/apex/utils/keys/ApexStringKey.kt` | 2 |
| `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt` | 2, 3, 4, 5 |
| `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexPumpPlugin.kt` | 2, 6, 7 |
| `pump/apex/src/main/res/values/strings.xml` | 7 |
| `pump/apex/src/main/res/values-ru-rRU/strings.xml` | 7 |

---

## Task 1: ApexBluetooth.kt — BT status 147 fix + unconditional BLE logging

**File:** `pump/apex/src/main/kotlin/app/aaps/pump/apex/connectivity/ApexBluetooth.kt`

Production has two changes here: removes `BuildConfig.DEBUG` guards so BLE data is always logged (diagnostic value), and auto-clears the stored BT address when disconnect status 147 occurs (pump thinks it's already connected elsewhere — forces fresh discovery).

- [ ] **Step 1: Remove BuildConfig.DEBUG guards from BLE data logging**

Find in `ApexBluetooth.kt` the two lines guarded by `BuildConfig.DEBUG`:
```kotlin
if (app.aaps.pump.apex.BuildConfig.DEBUG) aapsLogger.debug(LTag.PUMPBTCOMM, "DEVICE[$start] -> ${chunk.toHex()}")
```
and
```kotlin
if (app.aaps.pump.apex.BuildConfig.DEBUG) aapsLogger.debug(LTag.PUMPBTCOMM, "PUMP <- ${value.toHex()}")
```

Replace both with unconditional logging (remove the `if (BuildConfig.DEBUG)` wrapper):
```kotlin
aapsLogger.debug(LTag.PUMPBTCOMM, "DEVICE[$start] -> ${chunk.toHex()}")
```
```kotlin
aapsLogger.debug(LTag.PUMPBTCOMM, "PUMP <- ${value.toHex()}")
```

- [ ] **Step 2: Add BT status 147 auto-recovery in onConnectionStateChange**

Find the `onConnectionStateChange` override. Locate the section that handles `status != BluetoothGatt.GATT_SUCCESS` (non-zero disconnect status). Add the status 147 branch BEFORE the existing disconnect handling:

```kotlin
if (status == 147 && preferences.get(ApexStringKey.BluetoothAddress).isNotEmpty()) {
    aapsLogger.warn(LTag.PUMPBTCOMM, "Device already connected elsewhere (status 147). Clearing stored BT address and will rediscover pump.")
    preferences.put(ApexStringKey.BluetoothAddress, "")
}
```

The exact location: this block should be inside the `newState == BluetoothProfile.STATE_DISCONNECTED` branch, right before or at the start of the error-status handling block.

- [ ] **Step 3: Verify it compiles**

```bash
cd /tmp/beta-apex-with-fixes-build
./gradlew :pump:apex:compileFullReleaseKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 4: Commit**

```bash
cd /tmp/beta-apex-with-fixes-build
git add pump/apex/src/main/kotlin/app/aaps/pump/apex/connectivity/ApexBluetooth.kt
git commit -m "fix(apex): BT status 147 auto-recovery + unconditional BLE logging

Co-Authored-By: Claude Sonnet 4.6 <noreply@anthropic.com>"
```

---

## Task 2: BolusSpeed preference — ApexStringKey + ApexService listener + ApexPumpPlugin UI

**Files:**
- `pump/apex/src/main/kotlin/app/aaps/pump/apex/utils/keys/ApexStringKey.kt`
- `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`
- `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexPumpPlugin.kt`

`BolusDeliverySpeed` enum already exists in `PumpObjects.kt`. `UpdateSettingsV1` already takes a `bolusSpeed` parameter. What's missing: the preference key, the listener reaction, the `updateSettings()` wiring, the preference UI, and the bolus timeout calculation.

- [ ] **Step 1: Add BolusSpeed to ApexStringKey.kt**

Add at the end of the enum (before closing `}`):
```kotlin
BolusSpeed("apex_bolus_speed", BolusDeliverySpeed.Standard.name),
```

Add the import at the top of the file:
```kotlin
import app.aaps.pump.apex.connectivity.commands.pump.BolusDeliverySpeed
```

- [ ] **Step 2: Add BolusSpeed listener in ApexService.kt PreferencesListener**

In `ApexService.kt`, find the `PreferencesListener` block that has:
```kotlin
ApexStringKey.AlarmSoundLength.key -> if (pump.lastV2?.alarmLength?.name != preferences.get(ApexStringKey.AlarmSoundLength)) updateSettings("ApexService-PreferencesListener-AlarmSoundLength")
```

Add after it:
```kotlin
ApexStringKey.BolusSpeed.key -> updateSettings("ApexService-PreferencesListener-BolusSpeed")
```

- [ ] **Step 3: Wire BolusSpeed into updateSettings() in ApexService.kt**

Find `fun updateSettings(caller: String)`. The `toUpdateSettingsV1` call currently passes `enableAdvancedBolus = false` as the last named arg, with no `bolusSpeed`. Add `bolusSpeed`:

Replace:
```kotlin
val command = pump.lastV1!!.toUpdateSettingsV1(
    apexDeviceInfo,
    alarmLength,
    maxSingleBolus = maxBolus,
    maxBasalRate = maxBasal,
    enableAdvancedBolus = false,
)
```

With:
```kotlin
val bolusSpeed = BolusDeliverySpeed.entries.find { it.name == preferences.get(ApexStringKey.BolusSpeed) }
    ?: BolusDeliverySpeed.Standard
val command = pump.lastV1!!.toUpdateSettingsV1(
    apexDeviceInfo,
    alarmLength,
    maxSingleBolus = maxBolus,
    maxBasalRate = maxBasal,
    enableAdvancedBolus = false,
    bolusSpeed = bolusSpeed,
)
```

Add the import at the top of `ApexService.kt`:
```kotlin
import app.aaps.pump.apex.connectivity.commands.pump.BolusDeliverySpeed
```

- [ ] **Step 4: Add BolusSpeed preference to UI in ApexPumpPlugin.kt**

Find the `addPreference` block for `ApexStringKey.AlarmSoundLength` in `additionalPreferences()`. Add after it:

```kotlin
addPreference(AdaptiveListPreference(
    ctx = context,
    stringKey = ApexStringKey.BolusSpeed,
    title = R.string.apex_bolus_delivery_speed,
    entries = arrayOf(rh.gs(R.string.apex_bolus_speed_standard), rh.gs(R.string.apex_bolus_speed_low)),
    entryValues = arrayOf(BolusDeliverySpeed.Standard.name, BolusDeliverySpeed.Low.name)
))
```

Add the import for `BolusDeliverySpeed` in `ApexPumpPlugin.kt`:
```kotlin
import app.aaps.pump.apex.connectivity.commands.pump.BolusDeliverySpeed
```

- [ ] **Step 5: Fix bolus timeout calculation for BolusSpeed in ApexPumpPlugin.kt**

Find in `deliverTreatment()` the `maxReasonableBolusTime` calculation. It currently has a comment `// Pump sets boluses in steps of 0.025U/s for boluses <=1U, 0.05U/s for boluses >1U`. Replace the whole calculation:

```kotlin
// Pump sets boluses in steps of 0.025U per step; Standard=1s/step, Low=5s/step.
val stepSeconds = when (preferences.get(ApexStringKey.BolusSpeed)) {
    BolusDeliverySpeed.Low.name -> 5L
    else -> 1L
}
val maxReasonableBolusTime = (
    if (detailedBolusInfo.insulin <= 1.0)
        (detailedBolusInfo.insulin / 0.025).toLong() * stepSeconds
    else
        (detailedBolusInfo.insulin / 0.05).toLong() * stepSeconds
) + 45L + 8L
```

Note: `preferences` is `private val preferences` in the beta-apex-with-fixes `ApexPumpPlugin` constructor.

- [ ] **Step 6: Verify it compiles**

```bash
cd /tmp/beta-apex-with-fixes-build
./gradlew :pump:apex:compileFullReleaseKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 7: Commit**

```bash
cd /tmp/beta-apex-with-fixes-build
git add pump/apex/src/main/kotlin/app/aaps/pump/apex/utils/keys/ApexStringKey.kt \
        pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt \
        pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexPumpPlugin.kt
git commit -m "feat(apex): add BolusSpeed preference + fix bolus timeout for Low speed

Co-Authored-By: Claude Sonnet 4.6 <noreply@anthropic.com>"
```

---

## Task 3: ApexService.kt — Bolus guard + bidirectional profile format fallback

**File:** `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`

Two separate fixes in the bolus path:
1. Guard against starting a bolus when one is already in progress (was missing — could cause race)
2. Bidirectional fallback for `UpdateUsedBasalProfile`: if proto4.11 format fails, try proto4.10, and vice versa (was unidirectional: only 4.11→4.10)

- [ ] **Step 1: Add in-progress bolus guard in bolus()**

Find `fun bolus(dbi: DetailedBolusInfo, caller: String): Boolean`. After the first debug log and `cancelRequested = false` line, add:

```kotlin
if (pump.inProgressBolus != null) {
    aapsLogger.error(LTag.PUMPCOMM, "[bolus caller=$caller] Bolus already in progress, refusing new bolus")
    return false
}
```

- [ ] **Step 2: Improve bolus Invalid response handling**

Find this block in `bolus()`:
```kotlin
if (response.code == CommandResponse.Code.Invalid) {
    aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Cannot begin bolus while in special mode")
    createSpecialModeAlarm()
    return false
}
```

Replace with:
```kotlin
if (response.code == CommandResponse.Code.Invalid) {
    if (pump.inProgressBolus != null) {
        aapsLogger.warn(LTag.PUMPCOMM, "[caller=$caller] Pump rejected bolus: bolus already delivering")
    } else {
        aapsLogger.error(LTag.PUMPCOMM, "[caller=$caller] Cannot begin bolus: pump in special mode")
        createSpecialModeAlarm()
    }
    return false
}
```

- [ ] **Step 3: Make updateBasalPatternIndex fallback bidirectional**

Find `fun updateBasalPatternIndex` (or similar — searches the `UpdateUsedBasalProfile` usage). The current code:

```kotlin
val proto411 = pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) == true
var response = executeWithResponse(UpdateUsedBasalProfile(apexDeviceInfo, id, proto411Plus = proto411))

// Fallback: if proto4.11+ format (0x34) returns Invalid, try proto4.10 format (0x04)
if (response != null && response.code == CommandResponse.Code.Invalid && proto411) {
    aapsLogger.warn(LTag.PUMPCOMM, "[updateBasalPatternIndex caller=$caller] proto4.11 format (0x34) returned Invalid, retrying with proto4.10 format (0x04)")
    response = executeWithResponse(UpdateUsedBasalProfile(apexDeviceInfo, id, proto411Plus = false))
}
```

Replace with bidirectional version:
```kotlin
var proto411 = pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) == true
var response = executeWithResponse(UpdateUsedBasalProfile(apexDeviceInfo, id, proto411Plus = proto411))

// Fallback: if got Invalid response, try opposite format
if (response != null && response.code == CommandResponse.Code.Invalid) {
    if (proto411) {
        // proto4.11+ (0x34) failed, retry with proto4.10 format (0x04)
        aapsLogger.warn(LTag.PUMPCOMM, "[updateBasalPatternIndex caller=$caller] proto4.11 format (0x34) returned Invalid, retrying with proto4.10 format (0x04)")
        proto411 = false
        response = executeWithResponse(UpdateUsedBasalProfile(apexDeviceInfo, id, proto411Plus = false))
    } else {
        // proto4.10 (0x04) failed, retry with proto4.11+ format (0x34)
        aapsLogger.warn(LTag.PUMPCOMM, "[updateBasalPatternIndex caller=$caller] proto4.10 format (0x04) returned Invalid, retrying with proto4.11 format (0x34)")
        proto411 = true
        response = executeWithResponse(UpdateUsedBasalProfile(apexDeviceInfo, id, proto411Plus = true))
    }
}
```

- [ ] **Step 4: Verify it compiles**

```bash
cd /tmp/beta-apex-with-fixes-build
./gradlew :pump:apex:compileFullReleaseKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 5: Commit**

```bash
cd /tmp/beta-apex-with-fixes-build
git add pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt
git commit -m "fix(apex): bolus guard + bidirectional profile format fallback

Co-Authored-By: Claude Sonnet 4.6 <noreply@anthropic.com>"
```

---

## Task 4: ApexService.kt — Remove fw 1.1 workarounds + improve onConnect logging

**File:** `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`

The fw 1.1 specific skips for SyncDateTime and RequestHeartbeat were temporary workarounds. Production removed them — the protocol handles these gracefully now. Also: improve error messages to include serial number, add PUMP_UNREACHABLE dismiss on successful connect, add connected confirmation log.

- [ ] **Step 1: Remove SyncDateTime fw 1.1 skip in onConnect()**

Find this block in `onConnect()`:
```kotlin
// Skip SyncDateTime for fw 1.1 - it returns Invalid
if (version.firmwareMajor != 1 || version.firmwareMinor != 1) {
    if (!syncDateTime("BLE-onConnect")) {
        aapsLogger.error(LTag.PUMPCOMM, "Failed to sync date and time - disconnecting.")
        return disconnect(isReconnect = true, force = true)
    }
} else {
    aapsLogger.debug(LTag.PUMPCOMM, "Skipping SyncDateTime for fw 1.1 (not compatible)")
}
```

Replace with:
```kotlin
if (!syncDateTime("BLE-onConnect")) {
    aapsLogger.error(LTag.PUMPCOMM, "SyncDateTime failed for pump ${apexDeviceInfo.serialNumber}")
    return disconnect(isReconnect = true, force = true)
}
```

- [ ] **Step 2: Remove RequestHeartbeat fw 1.1 skip in requestHeartbeat()**

Find in `fun requestHeartbeat(caller: String)`:
```kotlin
// Skip RequestHeartbeat for fw 1.1 - returns Invalid
if (pump.firmwareVersion?.firmwareMajor == 1 && pump.firmwareVersion?.firmwareMinor == 1) {
    aapsLogger.debug(LTag.PUMPCOMM, "Skipping RequestHeartbeat for fw 1.1 (not compatible)")
    return true
}
```

Delete this block entirely (6 lines).

- [ ] **Step 3: Improve serial number in error logs + add PUMP_UNREACHABLE dismiss**

In `onConnect()`, find:
```kotlin
if (version !is Version) {
    aapsLogger.error(LTag.PUMPCOMM, "Failed to get version - disconnecting.")
```
Replace the log message with:
```kotlin
    aapsLogger.error(LTag.PUMPCOMM, "Failed to get version - disconnecting. Serial: ${apexDeviceInfo.serialNumber}")
```

Find:
```kotlin
aapsLogger.error(LTag.PUMPCOMM, "Unsupported protocol v${version.protocolMajor}.${version.protocolMinor} - disconnecting.")
```
Replace with:
```kotlin
aapsLogger.error(LTag.PUMPCOMM, "Unsupported protocol v${version.protocolMajor}.${version.protocolMinor} for pump ${apexDeviceInfo.serialNumber}")
```

Find the block that sets `pump.isInitialized = true` and `connectionFinished = true`. After `unreachableTimerTask?.cancel()` / `unreachableTimerTask = null`, add:
```kotlin
uiInteraction.dismissNotification(Notification.PUMP_UNREACHABLE)
```

After `doNotReconnect = false`, add:
```kotlin
aapsLogger.debug(LTag.PUMPCOMM, "Connected to pump ${apexDeviceInfo.serialNumber} (FW ${pump.firmwareVersion})")
```

- [ ] **Step 4: Improve SyncDateTime payload logging**

In `fun syncDateTime(caller: String)`, find:
```kotlin
val cmd = SyncDateTime(apexDeviceInfo, DateTime.now())
aapsLogger.debug(LTag.PUMPCOMM, "Sending SyncDateTime: $cmd with serial ${apexDeviceInfo.serialNumber}")
```

Replace with:
```kotlin
val now = DateTime.now()
val cmd = SyncDateTime(apexDeviceInfo, now)
aapsLogger.debug(LTag.PUMPCOMM, "Sending SyncDateTime: $cmd with serial ${apexDeviceInfo.serialNumber}")
aapsLogger.debug(LTag.PUMPCOMM, "SyncDateTime payload: ${cmd.additionalData.toHex()} (YY=${now.year % 100} MM=${now.monthOfYear} DD=${now.dayOfMonth} HH=${now.hourOfDay} mm=${now.minuteOfHour} ss=${now.secondOfMinute})")
```

- [ ] **Step 5: Add getStatus debug logging**

Find `val hasV2 = pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_11) == true` in `getStatus()`. Add after it:
```kotlin
aapsLogger.debug(LTag.PUMPCOMM, "getStatus - $caller | hasV2=$hasV2, firmwareVersion=${pump.firmwareVersion}")
```

- [ ] **Step 6: Add new pump detection log in onConnect()**

Find in `onConnect()`:
```kotlin
if (apexDeviceInfo.serialNumber != preferences.get(ApexStringKey.LastConnectedSerialNumber)) {
    onInitialConnection()
```
Add between them:
```kotlin
    aapsLogger.debug(LTag.PUMPCOMM, "New pump detected: ${apexDeviceInfo.serialNumber}")
```

- [ ] **Step 7: Verify it compiles**

```bash
cd /tmp/beta-apex-with-fixes-build
./gradlew :pump:apex:compileFullReleaseKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 8: Commit**

```bash
cd /tmp/beta-apex-with-fixes-build
git add pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt
git commit -m "fix(apex): remove fw1.1 workarounds, PUMP_UNREACHABLE dismiss, serial logging

Co-Authored-By: Claude Sonnet 4.6 <noreply@anthropic.com>"
```

---

## Task 5: ApexService.kt — Heartbeat watchdog reset on heartbeat

**File:** `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt`

When a StatusV2 arrives (heartbeat), reset the unreachable watchdog timer so it runs from now. This prevents false "phantom connected" state when the pump silently drops BLE without a GATT callback.

- [ ] **Step 1: Add watchdog reset in onStatusV2()**

In `fun onStatusV2(status: StatusV2)`, find the section that calls `status.addAction(ApexDriverStatus.Action.Heartbeat, ...)`. Add just BEFORE that call:

```kotlin
// Reset watchdog: if the next heartbeat doesn't arrive within 3× the expected interval,
// the pump has gone silent (silent BLE drop without GATT callback). Force a reconnect so
// we don't stay stuck in a "phantom connected" state indefinitely.
unreachableTimerTask?.cancel()
unreachableTimerTask = timer.schedule(HEARTBEAT_PERIOD_MINUTES * 3 * 60000L) {
    aapsLogger.error(LTag.PUMPCOMM, "Heartbeat watchdog: no heartbeat for ${HEARTBEAT_PERIOD_MINUTES * 3} min, forcing reconnect")
    disconnect(isReconnect = true, force = true)
}
```

- [ ] **Step 2: Add V2 payload logging in onStatusV2()**

Find in `onStatusV2`:
```kotlin
aapsLogger.debug(LTag.PUMPCOMM, "Got V2 | Status updates: ${update.changes.joinToString(", ") { it.name }}")
```
Replace with:
```kotlin
val payload = status.command.objectData.joinToString("") { "%02X".format(it) }
aapsLogger.debug(LTag.PUMPCOMM, "Got V2 | Payload: $payload | Status updates: ${update.changes.joinToString(", ") { it.name }}")
```

- [ ] **Step 3: Add requestHeartbeat debug log**

In `fun requestHeartbeat(caller: String)`, after the first debug log, add:
```kotlin
aapsLogger.debug(LTag.PUMPCOMM, "requestHeartbeat: pump.firmwareVersion = ${pump.firmwareVersion}, atleastProto4.10 = ${pump.firmwareVersion?.atleastProto(ProtocolVersion.PROTO_4_10)}")
```

- [ ] **Step 4: Verify it compiles**

```bash
cd /tmp/beta-apex-with-fixes-build
./gradlew :pump:apex:compileFullReleaseKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 5: Commit**

```bash
cd /tmp/beta-apex-with-fixes-build
git add pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexService.kt
git commit -m "fix(apex): heartbeat watchdog reset + V2 payload logging

Co-Authored-By: Claude Sonnet 4.6 <noreply@anthropic.com>"
```

---

## Task 6: ApexPumpPlugin.kt — Profile mismatch detection + applyBasalConstraints

**File:** `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexPumpPlugin.kt`

Two important fixes:
1. Detect profile mismatch after each heartbeat and re-trigger profile sync (handles temp ProfileSwitch expiry which AAPS doesn't fire an event for)
2. Expose `pump.maxBasal` as AAPS constraint so the constraint system respects the pump's configured max basal

- [ ] **Step 1: Inject ProfileFunction into ApexPumpPlugin constructor**

Find the constructor parameter list. After `private val constraintsChecker: ConstraintsChecker`, add:
```kotlin
private val profileFunction: ProfileFunction
```

Add the import:
```kotlin
import app.aaps.core.interfaces.profile.ProfileFunction
```

Also add these imports needed for the new method:
```kotlin
import app.aaps.core.interfaces.rx.events.EventProfileSwitchChanged
import app.aaps.pump.apex.events.EventApexPumpDataChanged
```

- [ ] **Step 2: Add lastProfileCheckMs field and subscribe to EventApexPumpDataChanged**

After `private val disposable = CompositeDisposable()`, add:
```kotlin
private var lastProfileCheckMs = 0L
```

In `onStart()`, after the existing `rxBus.toObservable(EventAppExit...)` subscription, add:
```kotlin
disposable += rxBus
    .toObservable(EventApexPumpDataChanged::class.java)
    .observeOn(aapsSchedulers.io)
    .subscribe({ checkProfileAfterHeartbeat() }, fabricPrivacy::logException)
```

- [ ] **Step 3: Add checkProfileAfterHeartbeat() method**

Add this method after `onStop()`:
```kotlin
private fun checkProfileAfterHeartbeat() {
    val now = System.currentTimeMillis()
    if (now - lastProfileCheckMs < 5000) return
    lastProfileCheckMs = now
    val lastWritten = pump.lastWrittenProfile ?: return
    val currentProfile = profileFunction.getProfile() ?: return
    val currentRates = currentProfile.toApexReadableProfile()
    if (currentRates.zip(lastWritten).any { (a, b) -> abs(a - b) > 0.01 }) {
        aapsLogger.debug(LTag.PUMP, "Profile mismatch detected after heartbeat, triggering resync")
        rxBus.send(EventProfileSwitchChanged())
    }
}
```

Ensure `abs` is imported — add if not present:
```kotlin
import kotlin.math.abs
```

- [ ] **Step 4: Add applyBasalConstraints() override**

Add after `checkProfileAfterHeartbeat()`:
```kotlin
override fun applyBasalConstraints(absoluteRate: Constraint<Double>, profile: Profile): Constraint<Double> {
    if (pump.maxBasal > 0) {
        absoluteRate.setIfSmaller(
            pump.maxBasal,
            rh.gs(app.aaps.core.ui.R.string.limitingbasalratio, pump.maxBasal, rh.gs(app.aaps.core.ui.R.string.pumplimit)),
            this
        )
    }
    return absoluteRate
}
```

Add the import:
```kotlin
import app.aaps.core.interfaces.constraints.Constraint
```

- [ ] **Step 5: Check DI — add ProfileFunction to the Dagger module**

Dagger needs to know how to provide `ProfileFunction` for `ApexPumpPlugin`. Check if the Apex Dagger module (`ApexModule.kt` or similar) binds `ApexPumpPlugin`. If Dagger injects it via `@Inject`, no changes needed — Dagger resolves `ProfileFunction` from the app component. Just verify the injection point exists in `AppComponent`/`PluginsListModule`.

```bash
grep -rn "ApexPumpPlugin\|bindApexPump" /tmp/beta-apex-with-fixes-build/app/src/main/kotlin/ | head -10
```

If `ApexPumpPlugin` is bound via `@ContributesAndroidInjector` or `@Binds`, Dagger will resolve all constructor params automatically — no additional module change needed.

- [ ] **Step 6: Verify it compiles**

```bash
cd /tmp/beta-apex-with-fixes-build
./gradlew :pump:apex:compileFullReleaseKotlin :app:kaptFullReleaseKotlin 2>&1 | tail -10
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 7: Commit**

```bash
cd /tmp/beta-apex-with-fixes-build
git add pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexPumpPlugin.kt
git commit -m "feat(apex): profile mismatch detection + applyBasalConstraints

Co-Authored-By: Claude Sonnet 4.6 <noreply@anthropic.com>"
```

---

## Task 7: String resources — rename setting_* to apex_* prefix

**Files:**
- `pump/apex/src/main/res/values/strings.xml`
- `pump/apex/src/main/res/values-ru-rRU/strings.xml`
- `pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexPumpPlugin.kt`

Production renamed preference title string resources from `setting_*` to `apex_*` for clarity. `ApexPumpPlugin` references these resource IDs. Add the new `apex_*` names and update the references in `ApexPumpPlugin`.

- [ ] **Step 1: Add apex_* strings to values/strings.xml**

Find the existing preference title strings (they currently use `setting_*` names). Add new `apex_*` aliases IN ADDITION to the old ones (for backward compat). Add to the English strings file:

```xml
<!-- Preference titles (apex_* prefix) -->
<string name="apex_serial_number">Pump serial number</string>
<string name="apex_firmware_ver">Firmware version</string>
<string name="apex_alarm_sound_length">Alarm length</string>
<string name="apex_calc_battery_percentage">Calculate battery percentage</string>
<string name="apex_calc_battery_type">Battery type</string>
<string name="apex_battery_low_voltage">Battery low voltage [V]</string>
<string name="apex_battery_high_voltage">Battery high voltage [V]</string>
<string name="apex_max_basal">Maximum basal rate [U/h]</string>
<string name="apex_max_bolus">Maximum bolus [U]</string>
<string name="apex_log_insulin_change">Log insulin change</string>
<string name="apex_log_battery_change">Log battery change</string>
<string name="apex_hide_serial">Hide serial number from pump screen</string>
<!-- Alarm length option labels -->
<string name="apex_alarm_length_short">Short</string>
<string name="apex_alarm_length_medium">Medium</string>
<string name="apex_alarm_length_long">Long</string>
<!-- Firmware version option labels -->
<string name="apex_fw_auto">Auto</string>
<!-- Bolus speed -->
<string name="apex_bolus_delivery_speed">Bolus delivery speed</string>
<string name="apex_bolus_speed_standard">Standard (1 step/sec, ~20 sec per 0.5U)</string>
<string name="apex_bolus_speed_low">Low (1 step/5 sec, ~100 sec per 0.5U)</string>
```

- [ ] **Step 2: Add apex_* strings to values-ru-rRU/strings.xml**

```xml
<!-- Preference titles (apex_* prefix) -->
<string name="apex_alarm_sound_length">Длительность тревог</string>
<string name="apex_serial_number">Серийный номер помпы</string>
<string name="apex_last_connected_serial">Последний подключённый серийный номер</string>
<string name="apex_bluetooth_address">Bluetooth адрес</string>
<string name="apex_max_basal">Максимальный базал [Ед/ч]</string>
<string name="apex_max_bolus">Максимальный болюс [Ед]</string>
<string name="apex_battery_low_voltage">Низкое напряжение батареи [В]</string>
<string name="apex_battery_high_voltage">Высокое напряжение батареи [В]</string>
<string name="apex_log_insulin_change">Записывать смену инсулина</string>
<string name="apex_log_battery_change">Записывать смену батареи</string>
<string name="apex_calc_battery_percentage">Рассчитывать процент заряда</string>
<string name="apex_hide_serial">Скрыть серийный номер</string>
<string name="apex_calc_battery_type">Тип батареи для расчёта</string>
<string name="apex_firmware_ver">Версия прошивки</string>
<!-- Alarm length option labels -->
<string name="apex_alarm_length_short">Короткая</string>
<string name="apex_alarm_length_medium">Средняя</string>
<string name="apex_alarm_length_long">Длинная</string>
<!-- Firmware version option labels -->
<string name="apex_fw_auto">Авто</string>
<!-- Bolus speed -->
<string name="apex_bolus_delivery_speed">Скорость доставки болюса</string>
<string name="apex_bolus_speed_standard">Стандартная (1 шаг/сек, ~20 сек на 0.5 Ед)</string>
<string name="apex_bolus_speed_low">Низкая (1 шаг/5 сек, ~100 сек на 0.5 Ед)</string>
```

- [ ] **Step 3: Update string references in ApexPumpPlugin.kt**

In the `additionalPreferences()` block, replace the `R.string.setting_*` references with `R.string.apex_*`. The following substitutions:

| Old | New |
|---|---|
| `R.string.setting_serial_number` | `R.string.apex_serial_number` |
| `R.string.firmware_version` | `R.string.apex_firmware_ver` |
| `R.string.setting_alarm_length` | `R.string.apex_alarm_sound_length` |
| `R.string.setting_alarm_length_long` | `R.string.apex_alarm_length_long` |
| `R.string.setting_alarm_length_medium` | `R.string.apex_alarm_length_medium` |
| `R.string.setting_alarm_length_short` | `R.string.apex_alarm_length_short` |
| `R.string.setting_calc_battery_title` | `R.string.apex_calc_battery_percentage` |
| `R.string.setting_calc_battery_type_title` | `R.string.apex_calc_battery_type` |
| `R.string.setting_calc_battery_low_vtg` | `R.string.apex_battery_low_voltage` |
| `R.string.setting_calc_battery_high_vtg` | `R.string.apex_battery_high_voltage` |
| `R.string.setting_max_basal` | `R.string.apex_max_basal` |
| `R.string.setting_max_bolus` | `R.string.apex_max_bolus` |
| `R.string.setting_log_insulin_change` | `R.string.apex_log_insulin_change` |
| `R.string.setting_log_battery_change` | `R.string.apex_log_battery_change` |
| `R.string.setting_hide_serial` | `R.string.apex_hide_serial` |

Also update the AlarmSoundLength `entryValues` order to match production (Short first):
```kotlin
entries = arrayOf(rh.gs(R.string.apex_alarm_length_short), rh.gs(R.string.apex_alarm_length_medium), rh.gs(R.string.apex_alarm_length_long)),
entryValues = arrayOf(AlarmLength.Short.name, AlarmLength.Medium.name, AlarmLength.Long.name)
```

Also add `R.string.auto` → `R.string.apex_fw_auto` in the FirmwareVer entries. Find the existing usage of `rh.gs(R.string.auto)` and change to `rh.gs(R.string.apex_fw_auto)` if it exists; otherwise check what the current key is.

- [ ] **Step 4: Verify it compiles**

```bash
cd /tmp/beta-apex-with-fixes-build
./gradlew :pump:apex:compileFullReleaseKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 5: Commit**

```bash
cd /tmp/beta-apex-with-fixes-build
git add pump/apex/src/main/res/ pump/apex/src/main/kotlin/app/aaps/pump/apex/ApexPumpPlugin.kt
git commit -m "refactor(apex): rename setting_* string resources to apex_* prefix

Co-Authored-By: Claude Sonnet 4.6 <noreply@anthropic.com>"
```

---

## Final: Full Release Build

- [ ] **Step 1: Build release APK**

```bash
cd /tmp/beta-apex-with-fixes-build
bash build-release.sh /Users/jetcat/Projects/Dia/AndroidAPS/signing.properties 2>&1 | tail -10
```
Expected: `BUILD SUCCESSFUL` and `✓ APK: app/build/outputs/apk/full/release/aaps-3.3.2.0-custom-*.apk`

- [ ] **Step 2: Copy APK to Downloads**

```bash
APK=$(find /tmp/beta-apex-with-fixes-build/app/build/outputs/apk/full/release/ -name "*.apk" | sort | tail -1)
cp "$APK" /Users/jetcat/Downloads/
echo "Copied: $APK"
```
