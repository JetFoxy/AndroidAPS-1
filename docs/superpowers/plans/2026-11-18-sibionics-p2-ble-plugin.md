# Sibionics Native Source — P2: BLE Driver + Source Plugin

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the ported Sibionics corpus live: connect to a transmitter over BLE, stream readings into AAPS as a native BG source, with persisted per-sensor state, notifications and one-active-sensor semantics.

**Architecture:** All new code lives in the existing `plugins/source/sibionics` module: `jvmSharedMain` keeps the P1 corpus untouched; `androidMain` gains (1) a registry over AAPS `Preferences` with module-local composed key enums, (2) `SibionicsGattClient` — a self-contained `BluetoothGattCallback` connection manager owning the FF30 link, (3) `SibionicsBleManager` — the ported phase machine/protocol pipeline with `SuperGattCallback`/`Natives`/`SensorBluetooth`/managed-framework hooks replaced by the new transport and AAPS persistence, (4) `SibionicsPlugin` — self-registering BG source. Setup UI stays in P3; P2 pairing is via a QR/serial + BLE-address preference entry.

**Tech Stack:** Kotlin/KMP (`kmp-android-library`), Android BLE (`android.bluetooth`), AAPS `Preferences` + Metro DI + `PersistenceLayer`, JUnit5/JUnit4 + Robolectric.

**Spec:** `docs/superpowers/specs/2026-11-17-sibionics-native-source-design.md` — P2 section. P1 (portable corpus, 259 green tests) is already committed on this branch.

## Global Constraints

- Work in `/Users/jetcat/Projects/Dia/AndroidAPS-sibionics`, branch `4.0-sibionics-source`. Source of truth for the driver being adapted: `/Users/jetcat/Projects/Dia/JugglucoNG/Common/src/main/java/tk/glucodata/drivers/sibionics/SibionicsBleManager.kt` + `SibionicsRegistry.kt` (read-only).
- P1 corpus under `jvmSharedMain` is **not modified** except additive seams (e.g. exposing an internal function to `androidMain`). Re-run `:plugins:source:sibionics:jvmTest` — 259/259 must stay green after every task.
- Pure Kotlin holds for the ported algorithms: no native libs, no C++ (spec rule). Android APIs confined to `androidMain`.
- `java.io` stays in `jvmSharedMain`/`androidMain` (ios targets only see the empty commonMain).
- One streaming sensor at a time (user decision); registry may hold multiple records for replacement.
- STOCK is the default algorithm selection; AAPS `LinearCalibrationPlugin` is the primary user-calibration path; `*_CALIBRATED` selections stay advanced opt-in (no stacking).
- Sensor id format `SIBI:...`, variant ids, QR gating and probe sensitivity semantics preserved from JugglucoNG.
- Repo rules: English strings only; `stringResource()` in composables; `clearFocusOnTap` on text-field screens; explicit imports; no new `apks/`, build outputs, or personal data in commits. `allCommitted` gate: commit before full-suite runs.
- Never install the app or run `connectedAndroidTest` without explicit permission. Physical verification is a later, separate step with real transmitters.
- AAPS-wide touchpoints touched here: `SourceSensor` (+ Room twin + converter), `Sources` (+ Room twin + converter), `UserEntryPresentationHelperImpl` (icon/color), `NotificationId`, `prefs-schema.txt`, `StringOwnerModules.kt`, `settings.gradle` (already done in P1).

## Review Focus

- **Double-calibration hazard** — if a `*_CALIBRATED` selection is used while AAPS linear calibration is active, the user gets a doubly-corrected BG. Expected: STOCK default + warning in plugin description/settings. Test: Task 4 default-selection assertion + Task 0 description string present.
- **Duplicate CGM with Si App broadcast sources** — two sources streaming the same sensor is a dosing hazard. Expected: IMPORTANT warning notification when both are enabled (spec), no silent double insert. Test: Task 4 notification assertion.
- **Unit drift at persistence boundary** — corpus emits mg/dL; `GV.value` must receive it unchanged (no second ×18). Expected: `GV.value == emitted glucoseMgdl`. Test: Task 3 pipeline unit test with a known replay sample.
- **Registry state loss on restart** — algorithm checkpoint/sensor record must survive process death; expected: save/restore round-trip including base64 checkpoint. Test: Task 1 registry round-trip test.
- **Stale/late GATT callbacks from a previous connection** — writing into a new connection with old handles corrupts the stream; expected: generation guard rejecting stale callbacks. Test: Task 2 state-machine test.
- **Auth key rotation** — per-variant baked keys with fallback groups; expected: same key order as JugglucoNG. Test: Task 3 key-order test (ported constants + VariantLock tests from P1 already cover selection; add manager-level assertion).

---

### Task 0: AAPS-wide wiring for a new BG source

**Files:**
- Modify: `core/data/src/commonMain/kotlin/app/aaps/core/data/model/SourceSensor.kt` — add `SIBIONICS_NATIVE("SibionicsNative")` after `SIBIONIC_GS3` (keep existing bridge entries untouched)
- Modify: `database/impl/src/commonMain/kotlin/app/aaps/database/entities/GlucoseValue.kt` (Room twin enum), `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/SourceSensorExtension.kt` (both `when`s)
- Modify: `core/data/src/commonMain/kotlin/app/aaps/core/data/ue/Sources.kt` (`Sibionics`), `database/impl/src/commonMain/kotlin/app/aaps/database/entities/UserEntry.kt` (twin), `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/SourcesExtension.kt` (both `when`s)
- Modify: `implementation/src/commonMain/kotlin/app/aaps/implementation/userEntry/UserEntryPresentationHelperImpl.kt` (icon + color `when`s), `implementation/src/commonMain/kotlin/app/aaps/implementation/utils/TranslatorImpl.kt` (optional case)
- Modify: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/notifications/NotificationId.kt` — add `SIBIONICS_SENSOR_ERROR`, `SIBIONICS_SENSOR_EXPIRED`, `SIBIONICS_SIGNAL_LOST` to the CGM group (pattern: AIDEX_*)
- Modify: `buildSrc/src/main/kotlin/StringOwnerModules.kt` — add `StringOwnerModule("sibionics", "app.aaps.plugins.source.sibionics")`
- Modify: `plugins/source/sibionics/build.gradle.kts` — enable `androidResources { enable = true }`, `withHostTest { isIncludeAndroidResources = true; isReturnDefaultValues = true }`, `registerKeyStrings("sibionics")`, `commonMain` deps `core:data/core:interfaces/core:keys/core:ui/core:utils`, `androidMain` deps from `plugins/source` minus compose/work, `getByName("androidHostTest")` deps pattern from `plugins/source` (shared:tests, kotlin("test"), junit5, mockito, truth, robolectric, vintage)
- Create: `plugins/source/sibionics/src/androidMain/res/values/strings.xml` — `sibionics` (plugin name), `description_source_sibionics` (mentions STOCK default, linear calibration recommendation, no stacking), `sibionics_status_*` as needed
- Regenerate `app/src/testFull/resources/prefs-schema.txt` via its snapshot test if new key enums appear (Task 1), commit both

**Interfaces:**
- Consumes: P1 module.
- Produces: `SourceSensor.SIBIONICS_NATIVE`, `Sources.Sibionics`, NotificationId constants, generated `SibionicsStrings`, androidHostTest source set + all deps. Later tasks use these exact names.

- [ ] **Step 1:** Edit enums/converters/whens; run `./gradlew :database:persistence:compileKotlinJvm :database:persistence:jvmTest` — Expected: BUILD SUCCESSFUL (exhaustive `when`s compile).
- [ ] **Step 2:** Add NotificationId constants + icon/color cases (reuse `IcGenericCgm` from `core/ui` unless `IcPluginSibionics` is added in P3), run `./gradlew :implementation:compileKotlinJvm` — Expected: success.
- [ ] **Step 3:** Add `StringOwnerModules` entry + build-file deps/resources; run `./gradlew --configure-on-demand :plugins:source:sibionics:compileKotlinAndroid` — Expected: success, generated strings available.
- [ ] **Step 4:** Run `./gradlew :plugins:source:sibionics:jvmTest` — Expected: 259/259 still green.
- [ ] **Step 5:** Commit.

### Task 1: Sensor registry on AAPS Preferences

**Files:**
- Create in `plugins/source/sibionics/src/androidMain/kotlin/app/aaps/plugins/source/sibionics/`: `keys/SibionicsRegistryKey.kt` (enums implementing `StringNonPreferenceKey`/`LongNonPreferenceKey`/`BooleanNonPreferenceKey`/`IntNonPreferenceKey` plus composed variants for per-sensor state), `SibionicsRegistry.kt`
- Test: `plugins/source/sibionics/src/androidHostTest/kotlin/app/aaps/plugins/source/sibionics/SibionicsRegistryTest.kt`
- Modify: `app/src/testFull/resources/prefs-schema.txt` (regenerated snapshot)

**Interfaces:**
- Consumes: `Preferences` (core:keys), `SibionicsConstants.Variant`, `SibionicsAlgorithmSelection` (P1).
- Produces: `object SibionicsRegistry` with JugglucoNG-equivalent signatures minus Context (Preferences injected): `data class SensorRecord(sensorId, address, displayName, variant, shortCode, bleName, protocolMode, startTimeMs, ...)`, `SetupIdentity`, `isSupportedQrPayload`, `buildIdentity(rawInput, bleName, variant): SetupIdentity`, `ensureSensorRecord`, `addSensorAndStart(rawInput, address, variant, bleName): SensorRecord`, `persistedRecords(): List<SensorRecord>`, `findRecord(sensorId)`, `removeSensor(sensorId, preserveResumeState)`, `save/loadLastIndex`, `saveAlgorithmCheckpoint/loadAlgorithmState`, `saveSessionRestart`, `load/saveAlgorithmSelection`, `load/saveSensitivityOverride`, `load/saveRebuildFingerprint`, `load/saveIntegratedCalibrationBaseline`, `load/saveStartTimeMs`, `load/saveProtocolMode`, `load/saveVariant`, `load/saveShortCode/ProbeCode`, `save/loadLastReading`, `activeSensorId()/setActiveSensorId()` (P2 single-active), `createManager(record): SibionicsBleManager` (Task 3).

- [ ] **Step 1: Write the failing test** `SibionicsRegistryTest`: round-trip two records; save/load a base64 algorithm checkpoint with nextIndex; set active sensor A then B and assert only one active; QR gating accepts a P1-format QR from the JugglucoNG test corpus and rejects a random payload.
- [ ] **Step 2: Run the test** `./gradlew --configure-on-demand :plugins:source:sibionics:testDebugUnitTest --tests '*SibionicsRegistryTest'` (verify exact host-test task name with `tasks --all` if needed) — Expected: FAIL (class missing).
- [ ] **Step 3: Implement the registry** by porting JugglucoNG `SibionicsRegistry.kt` functions listed above; drop all native mirror (`Natives.*`), legacy migration, managed-framework adapter and UiRefreshBus sections; replace `Context.getSharedPreferences` with `Preferences.get/put` on module-local keys (composed per-sensor keys where available); preserve record encoding and QR regex.
- [ ] **Step 4: Run the test** — Expected: PASS.
- [ ] **Step 5: Regenerate prefs-schema snapshot** via `./gradlew :app:testFull --tests '*PreferenceKeySnapshotTest'` (or the documented task), commit the regenerated file.
- [ ] **Step 6:** Run `./gradlew :plugins:source:sibionics:jvmTest` — Expected: 259/259 unchanged.
- [ ] **Step 7:** Commit.

### Task 2: GATT transport and connection state machine

**Files:**
- Create: `SibionicsGattClient.kt` (androidMain) — owns `BluetoothGatt`, `BluetoothGattCallback`, handler thread, connect/discover/CCCD notify/write/read battery, connection generation guard, reconnect/watchdog scheduling; exposes `interface Listener { onConnected, onServicesReady(notifyChar, writeChar), onPacket(ByteArray), onWriteResult(ok), onBattery(Int?), onDisconnected(status) }`
- Test: `SibionicsGattClientTest.kt` (androidHostTest) — inject a fake GATT handle via a small internal seam, assert generation guard rejects stale callbacks and write queue keeps only one in-flight write

**Interfaces:**
- Consumes: `SibionicsConstants` FF30/FF31/FF32/CCCD and battery UUIDs (P1), Android BLE.
- Produces: `class SibionicsGattClient(context, serial, address, handler, listener)` with `connect(delayMillis)`, `disconnect()`, `write(bytes): Boolean`, `readBattery()`, `generation: Long`. `SibionicsBleManager` calls these instead of `SuperGattCallback` hooks.

- [ ] **Step 1: Write failing tests** for: stale-generation callback rejected (call `listener.onPacket` with old generation → no dispatch), one in-flight write, CCCD enable order (discover → notify → CCCD write → services ready).
- [ ] **Step 2: Run** the host test task — Expected: FAIL (class missing).
- [ ] **Step 3: Implement** `SibionicsGattClient` with the policies above; port timeouts/reconnect intervals from JugglucoNG `SibionicsBleManager` (`RECONNECT_DELAY_MS 8000`, 1500 backlog, 1000 journal; auth/handshake/streaming watchdogs).
- [ ] **Step 4: Run tests** — Expected: PASS.
- [ ] **Step 5:** Run `./gradlew :plugins:source:sibionics:jvmTest` — Expected: 259/259.
- [ ] **Step 6:** Commit.

### Task 3: BLE manager port — protocol, phases and reading pipeline

**Files:**
- Create: `SibionicsBleManager.kt` (androidMain) — port of JugglucoNG's 3256-line manager with the substitutions below; `SibionicsManagerListener.kt` (callback to plugin: readings, status, battery, errors)
- Test: `SibionicsBleManagerProtocolTest.kt` (androidHostTest) — feed captured notification bytes (fixtures ported from JugglucoNG tests where available) through the dispatcher and assert emitted `EmittedReading` values match P1 exact-core output; assert auth packet bytes for the EU variant against the JugglucoNG reference.

**Interfaces:**
- Consumes: Task 1 registry, Task 2 transport, P1 corpus (`SibionicsProtocol`, `SibionicsAlgorithmContext`, `SibionicsSampleJournal`, `SibionicsNotificationDispatcher`, `SibionicsAdvertisementRecovery`), `PersistenceLayer` (injected from plugin, not from manager — manager emits readings only).
- Produces: `class SibionicsBleManager(record: SensorRecord, registry: SibionicsRegistry, gattFactory: (address) -> SibionicsGattClient, listener: SibionicsManagerListener)` with `start()`, `stop()`, `onPacket(bytes)`, `restoreState()`, plus `data class EmittedReading(sampleMs, glucoseMgdl, rawMgdl, temperatureC, impedance, index, live, uncertainty)` (same shape as JugglucoNG).

**Substitutions (port everything else 1:1):**
- `SuperGattCallback.connectDevice/disconnect/markLocalReadingAccepted/noteLossOfSignal/processExternalCurrentReading` → `SibionicsGattClient` + listener callbacks
- `Natives.ensureSensorShell/addGlucoseStreamBatchWithRawTemp/setSensorManagedFamily/NightscoutUploadWake/HistorySyncAccess` → remove; manager emits `EmittedReading` batches only; plugin persists (Task 4)
- `SibionicsRegistry.*(context, ...)` → Task 1 Preferences registry
- `UiRefreshBus/Applic/MainActivity/R` → listener statuses / AAPSLogger
- managed-framework `Managed*`/`terminateManagedSensor`/`getManagedUiSnapshot` → drop (P3 UI reads registry + listener statuses)
- `SibionicsAdvertisementRecovery` port (Android BLE scan) stays; it calls `gatt.connect()` on advertisement hit

- [ ] **Step 1: Write failing protocol test** (auth bytes + emitted reading from a notification fixture).
- [ ] **Step 2: Run** — Expected: FAIL.
- [ ] **Step 3: Port the manager** in one pass, applying the substitutions above; keep phase machine, retry/backlog/journal/startup-recovery logic byte-equivalent where possible. `MGDL_PER_MMOLL` conversion stays in the P1 algorithm layer — do not convert here.
- [ ] **Step 4: Run test** — Expected: PASS; then `./gradlew :plugins:source:sibionics:jvmTest` — Expected: 259/259.
- [ ] **Step 5:** Commit.

### Task 4: Source plugin, persistence and notifications

**Files:**
- Create: `SibionicsPlugin.kt` (androidMain) — self-registering `@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>()) @IntKey(410) @SingleIn(AppScope::class) @Inject`, extends `AbstractBgSourcePlugin`-equivalent (copy the base's minimal shape locally if depending on `plugins:source` is unwanted — no new inter-module dependency), implements `BgSource`
- Create: `SibionicsManagerListener` implementation inside the plugin: GV creation (`GV(timestamp = sampleMs, value = glucoseMgdl, raw = rawMgdl, noise = null, trendArrow = TrendArrow.NONE, sourceSensor = SourceSensor.SIBIONICS_NATIVE)`), `runBlocking { persistenceLayer.insertCgmSourceData(Sources.Sibionics, gvs, emptyList(), null) }` (mirror `GlunovoPlugin.handleNewData`), notification dispatch, battery state, `hasSensorError()`.
- Test: `SibionicsPluginTest.kt` (androidHostTest) — plugin registration, STOCK default selection, GV unit passthrough from a synthetic `EmittedReading`, Si-App duplicate warning when a broadcast source is also enabled.

**Interfaces:**
- Consumes: Task 3 manager/listener, Task 1 registry, Task 0 enums/notifications/strings.
- Produces: `SibionicsPlugin` — the user-visible BG source; `onStart()` restores/starts the active sensor's manager, `onStop()` stops it.

- [ ] **Step 1: Write failing plugin tests** (registration + GV passthrough + default STOCK + duplicate warning).
- [ ] **Step 2: Run** — Expected: FAIL.
- [ ] **Step 3: Implement** the plugin and listener; on start: read active record from registry (if none, build one from the module-local `qrPayload`/`bleAddress` StringPreferenceKeys exposed in the preference screen — P2's minimal pairing path; P3 replaces this with the scan/QR wizard), create manager, attach; on reading batch: insert GVs, save registry lastIndex/checkpoint via manager; on sensor error: `NotificationManager` + `NotificationId.SIBIONICS_*`; check enabled broadcast sources for the Si-App duplicate warning.
- [ ] **Step 4: Run tests** — Expected: PASS.
- [ ] **Step 5: Full verification:** `./gradlew :plugins:source:sibionics:jvmTest` (259/259), plus `:app:compileFullReleaseKotlin` or the module's Android compile task and `:database:persistence:jvmTest`; commit `prefs-schema.txt` if changed.
- [ ] **Step 6:** Commit.

### Final review

- Whole-branch review from the original P1 base (`0beedae7c8`) with the spec + plan + Review Focus; fix Critical/Important with RED→GREEN; ledger rulings; then present the integration menu (merge / PR / keep).
