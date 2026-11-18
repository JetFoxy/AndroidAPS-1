# Sibionics Native Source — P3: Setup UX

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Let a user pair a Sibionics transmitter from inside AAPS: scan FF30 devices, paste a QR/serial (camera/gallery or manual), pick the variant, and start streaming without editing preferences by hand.

**Architecture:** New `SibionicsSetupActivity` (androidMain, `ComponentActivity` + Compose) in `plugins/source/sibionics`, launched from the plugin's `composeContent`. QR decoding uses ZXing on a gallery-picked bitmap; BLE scan uses `BluetoothLeScanner` with an FF30 service filter. Pairing writes the P2 preference keys (`QrPayload`, `BleAddress`, `Variant`) and restarts the plugin via `onStop/onStart`. The plugin's preference screen gains algorithm-selection and sensitivity override entries backed by the registry.

**Tech Stack:** Kotlin/KMP Android, Compose Multiplatform, ZXing core, Android BLE scan, AAPS Preferences.

**Spec:** `docs/superpowers/specs/2026-11-17-sibionics-native-source-design.md` (P3). P1/P2 are committed on this branch; 259 jvmTest + 13 androidHostTest green, app graph compiles.

## Global Constraints

- Working dir `/Users/jetcat/Projects/Dia/AndroidAPS-sibionics`, branch `4.0-sibionics-source`.
- Compose rules: `stringResource()` in composables, theme values over hardcoded styling, `Modifier.clearFocusOnTap(focusManager)` on the text-field screen, no Android attrs in composables.
- No new inter-module dependency; only existing catalog libs (`zxing-core`, `activity-compose`, compose runtime/material3).
- Keep P1/P2 test gates green after every task; commit before full-suite runs (`allCommitted` gate).
- No camera permission flow in this pass (gallery pick + manual entry cover QR input); no reset policy UI (P4).

## Review Focus

- **Wrong variant pairing** — a Sibionics 2 serial under EU variant yields a sensor that connects but never streams. Test: `buildIdentity` gating via registry with P2 tests; UI keeps variant selection explicit.
- **Stale scan results after permission denial** — a denied BLUETOOTH_SCAN must not leave an empty list presented as "no sensors". Test: scan helper state assertion.
- **Double pairing** — pressing pair twice must not create duplicate records; registry `addSensorAndStart` reuses by identity (P2), test asserts one record.

---

### Task 0: Setup activity, QR decode, BLE scan, pairing

**Files:**
- Modify: `plugins/source/sibionics/build.gradle.kts` — add compose compiler/multiplatform plugins, `libs.androidx.activity.compose`, `libs.com.google.zxing.core`, compose runtime/material3 to `commonMain`, `androidResources` already enabled
- Create: `plugins/source/sibionics/src/androidMain/AndroidManifest.xml` — `<uses-permission BLUETOOTH_SCAN/CONNECT>` and `SibionicsSetupActivity` (`exported=false`)
- Create: `SibionicsQrDecoder.kt` — `fun decode(bitmap: Bitmap): String?` via ZXing `MultiFormatReader`
- Create: `SibionicsSetupActivity.kt` — `ComponentActivity` + `setContent`: FF30 scan list (start/stop with lifecycle), gallery-pick QR, manual QR/serial + BLE address fields, variant dropdown, Pair button writing P2 prefs and finishing
- Create test: `SibionicsQrDecoderTest.kt` (androidHostTest) — decode a generated QR bitmap; null on blank bitmap

**Interfaces:**
- Consumes: P2 `SibionicsRegistry`, `SibionicsPluginKey`.
- Produces: activity launched by plugin; pairing stored through existing preference keys.

- [ ] **Step 1:** Write failing QR decoder test; run `testAndroidHostTest --tests '*SibionicsQrDecoderTest'` — Expected: FAIL (class missing).
- [ ] **Step 2:** Implement decoder + activity + manifest + deps; run test — Expected: PASS.
- [ ] **Step 3:** Run `./gradlew :app:compileFullDebugKotlin` — Expected: BUILD SUCCESSFUL (manifest/DI intact).
- [ ] **Step 4:** Run `:plugins:source:sibionics:jvmTest` + `testAndroidHostTest` — Expected: 259/259 + green host tests.
- [ ] **Step 5:** Commit.

### Task 1: Launch from plugin + algorithm/sensitivity preferences

**Files:**
- Create: `keys/SibionicsAdvancedKey.kt` — `StringPreferenceKey` for algorithm selection (entries from `SibionicsAlgorithmSelection`) and sensitivity override (text field)
- Modify: `SibionicsPlugin.kt` — `composeContent` renders a setup button (LocalContext startActivity) + reuse `BgSourceComposeContent` equivalent kept local (simple text/button, no new dependency); `getPreferenceScreenContent` adds the two advanced keys; `onStart` applies selection/override to registry before creating manager
- Modify: strings.xml (English only)
- Test: extend `SibionicsPluginTest` — selection/override applied to registry round-trip

**Interfaces:**
- Consumes: Task 0 activity, P2 registry/manager.
- Produces: user-accessible setup and advanced settings.

- [ ] **Step 1:** Write failing test for selection/override registry round-trip via plugin keys; run — Expected: FAIL.
- [ ] **Step 2:** Implement keys + plugin wiring — Expected: PASS.
- [ ] **Step 3:** Full verification: jvmTest 259/259, host tests green, app compile green; regenerate prefs-schema via snapshot test, commit snapshot.
- [ ] **Step 4:** Commit.

### Final review

Self-review or fresh reviewer if available; fix Critical/Important with RED→GREEN; then integration menu.
