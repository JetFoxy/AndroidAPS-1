# Libre 2 open driver — port notes

Base branch: **`4.1-dev41-port`** (the upstream AAPS 4.1 dev branch). It was first built on
`4.0-apex-integration` and rebased onto dev41 on 2026-12-02; only `settings.gradle` and
`StringOwnerModules.kt` conflicted.

Source of truth: `ctqvva/JugglucoNG` commit **`d54709218`** (merge of PR #937,
«Remove the Libre 1/2 vendor library»). File paths below are relative to that commit.

Licence: the ported code is **GPL-3.0-or-later**, (C) 2021 Jaap Korthals Altes (Juggluco).
AAPS is AGPL-3.0; GPLv3 §13 allows combining the two. Every ported file keeps its provenance
line. Do not strip it.

Test task for the portable core: `./gradlew :plugins:source:libre2:jvmTest --configure-on-demand`.
Android target only: `./gradlew :plugins:source:libre2:assembleAndroidMain --configure-on-demand`
(a worktree needs its own untracked `local.properties` with `sdk.dir`).

## Shape

| Upstream | Here | Status |
|---|---|---|
| `Common/src/main/java/tk/glucodata/drivers/libre2/Libre2Gen2Crypto.kt` | `Libre2Gen2Crypto.kt` | ported, tested |
| `…/Libre2Gen2Protocol.kt` | `Libre2Gen2Protocol.kt` | ported |
| `…/Libre2Gen2Nfc.kt` | `Libre2Gen2Nfc.kt` | ported (transport is an interface) |
| `…/Libre2Gen1Crypto.kt` | `Libre2Gen1Crypto.kt` | ported |
| `…/Libre2ManagedDriver.kt` | — | **not ported by design**: it is Juggluco's `NfcV`/`Natives` glue. AAPS supplies its own transport and state store. |

`libre2_imp/processing` (header-only, 2002 lines):

| Upstream | Here | Status |
|---|---|---|
| `patch_profile.hpp` | `Libre2PatchProfile.kt` | ported |
| `persistent_state.hpp` | `Libre2PersistentState.kt` | ported |
| `input_window.hpp` | `Libre2InputWindow.kt` | ported |
| `factory_lookup.hpp` | `Libre2FactoryLookup.kt` | generated from upstream by `tools/generate_factory_lookup.py` |
| `recovered_components.hpp` | `Libre2RecoveredComponents.kt` | ported |
| `factory_activation.hpp` | `Libre2FactoryActivation.kt` | ported |
| `reference_cache.hpp` | `Libre2ReferenceCache.kt` | ported |
| `eu_crypto.hpp` | `Libre2EuCrypto.kt` | ported |
| `nfc_payload.hpp` | `Libre2NfcPayload.kt` | ported |
| `decoded_inputs.hpp` | `Libre2DecodedInputs.kt` | ported |
| `temporal_components.hpp` | `Libre2TemporalComponents.kt` | ported |
| `temporal_current.hpp` | `Libre2TemporalCurrent.kt` | ported |
| `temporal_history.hpp` | `Libre2TemporalHistory.kt` | ported |
| `numeric_pipeline.hpp` | `Libre2NumericPipeline.kt` | ported |
| `nfc_processing.hpp` | `Libre2NfcProcessing.kt` | ported |
| `ble_processing.hpp` | `Libre2BleProcessing.kt` | ported |
| `activation.hpp` | `Libre2Activation.kt` | ported |
| `backend.cpp` | — | not ported: its JNI wrappers are replaced by the Kotlin entry points |

Float fidelity rules for the remaining files (from `recovered_components.hpp`):
compile the C++ reference **without fast-math and with `-ffp-contract=off`**; in Kotlin keep the
same widths — `Float` where upstream is `float`, `Double` where upstream is `double` — and keep the
native operation order. `std::pow(double, …)` is `Math.pow`, `std::log` is `Math.log`,
`std::lround` is `Math.round`.

## Exclusions (initial log)

* `recovered_components.hpp: classify_temperature` — upstream #937 already removed the native
  20–40 °C skin-temperature rejection; the port keeps that behaviour, so temperatures outside the
  band never drop a reading.
* `prepare_trend_signals` — the `average_delta` / `peak_delta` spike filters are ignored on purpose
  (upstream keeps the mean; a jumpy slope only leaves the rate unknown).
* Vendor library and its loader: nothing vendored, no `libcalibrate.so` / `libcalibrat2.so`, no
  pinned APK download.
* Juggluco app concepts: managed sensor shells, `SensorHandover*`, LibreView/xDrip exports of the
  other fork, Libre 3 (#839).

## Policy decisions carried over from #937 (need review before P5)

* Readings start at minute 10, not 45/60.
* Rejected: newest minute without a measurement; newest ADC at or below baseline; a non-positive
  curve result (current reading and every history point); the first 10 minutes; before minute 60 a
  value outside 40–500 mg/dL.
* Kept: spike/noise flags, slope disagreement > 6 mg/dL/min (rate becomes unknown), one flagged
  older record, temperature outside 20–40 °C.
* Bluetooth grace past nominal wear is **12 h** (`172cb632b` on `origin/main` reverted the 24 h part
  of #937). A scan carrying the sensor's final readings keeps 24 h. Implemented as
  `Libre2InputWindow.WEAR_GRACE_MINUTES = 12 h` plus `Libre2NfcProcessing.FINAL_SCAN_GRACE_MINUTES`.
* Known open finding: a phone clock moving forward during the grace can produce a false
  "Replace sensor?" after three refused frames.

### Gen2 hardware known-answer test (2026-12-02)

The captured Gen2 BLE session in `iglucco/tools/libre2-replay-debug/libre2_ble_session_20260723_1702.md`
holds a real sensor's UID, enable-streaming record, 14-byte challenge, the vendor's 19-byte login
request, the 25-byte proof and one 46-byte ciphertext with the vendor plaintext. Replayed locally
against this port (temporary test, deleted afterwards — the capture is personal data and does not
enter the repo):

| Step | Result |
|---|---|
| Decrypt the vendor's login request with the derived sensor key and nonce | plaintext = host random, command echo `0xE0`, the record's `extra`, the sensor random from the challenge |
| `Libre2Gen2Exchange.buildBleRequest` with the recovered host random | byte-identical to the vendor request |
| `acceptAuthentication(proof)` | accepted |
| `decryptBleFrame(ciphertext46)` | byte-identical to the vendor plaintext |

That covers Speck-64/128, the CMAC KDF, the nonce layout, the CTR keystream, the session key and BLE
frame decryption against real hardware. It does **not** cover the FRAM block decrypt, the numeric
result for that frame (which needs the sensor's saved state) or anything on the NFC side.

## Parity check against `premnirmal/AndroidAPS` `libre2plus` (2026-12-02, branch head `1b1d850`)

Both branches carry the same `libre2_imp` open backend; that one calls it through JNI, this module
is a Kotlin port.

| Behaviour | `libre2plus` | Here |
|---|---|---|
| Stream silence watchdog, re-armed per frame | yes, 180 s (`armWatchdog`, armed at streaming start and after every frame) | yes, 150 s (the window PR #937 chose) |
| Disconnect deadline, because Android may omit `DISCONNECTED` | **missing**: `dropConnection` only calls `disconnect()`, and `retryLater` waits for `gatt == null`, which only `onConnectionStateChange` sets | no state waits for that callback: `close()` disconnects and closes synchronously, and the stream/handshake deadlines cover a link that dies silently |
| Repeated `onServicesDiscovered` restarts the login | **missing**: no phase guard, the auth branch runs again | returns unless the stage is `DISCOVERING` |
| 10-byte legacy login record | **missing**: `provisioning.size != 12` drops the link | accepted; `usableRootSlot(null)` is slot 1 |
| Pairing lost after repeated login failures | yes, `UNLOCK_FAILURE_LIMIT = 2`, and status 19 right after enable-data; stops until an NFC scan | ported: two consecutive pre-stream failures, or status 19 on a first-generation link with no frame, stop the client until the sensor is scanned again |
| One line per link with its end reason | no | yes |

Differences that are not defects: `libre2plus` labels 15-day patches "Libre 2 Plus" and ships a
HealthConnect export; this module derives the wear from the patch profile and has no HealthConnect
path.

## Driver shell status

Implemented in `androidMain`:

* `Libre2BleSession` — GATT sequence from PR #937 with the Kotlin crypto: Gen2 subscribe/login,
  `0x20` challenge request, 14-byte challenge, 19-byte Speck request, 7 + 18 proof, RAW frames
  decrypted in place; first generation writes the unlock payload and gets clear frames. 150 s
  stream watchdog, 30 s handshake deadline, ≥ 5 s before we reconnect after our own close.
* `Libre2Client` — connects on plugin start, feeds frames to `Libre2BleProcessing`, persists the
  13 664-byte state after every accepted frame, emits `SourceSensor.LIBRE_2` readings once per
  sensor minute, retries 10 s after a failure.
* `Libre2Store` — pairing record and state file outside `SharedPreferences` export (the auth record
  is the sensor's login secret). Atomic state write.
* `Libre2Plugin` — `BGSOURCE`, `@IntKey(570)`, experimental, with a card that opens the setup screen.
* `Libre2NfcBootstrap` — read the patch info, activate when asked (Gen2 `0x1b`, Gen1 payload), read
  the FRAM (Gen2 authenticated blocks, Gen1 raw blocks + legacy cipher), build the initial state,
  enable streaming and take the BLE address and login record. Bootstrap only: no NFC reading path.
* `Libre2Provisioning` + `Libre2SetupActivity` — NFC reader mode, one screen, saves the pairing and
  the state and hands the sensor to a running client.
* Tests: `Libre2NfcBootstrapTest` runs the whole Gen1 bootstrap against a scripted sensor whose FRAM
  is the synthetic fixture re-encrypted with the legacy cipher.
* Sensor start is carried through the pairing record (algorithm seconds → wall time) and passed as
  the sensor-change time when `BgSourceCreateSensorChange` is on.

Still missing:

* Own preference keys (enable/reconnect) and the `prefs-schema.txt` entry; today the plugin uses
  only the shared `BgSourceUploadToNs` / `BgSourceCreateSensorChange` keys.
* Gen2 bootstrap has no test: it needs the Speck challenge answered by a scripted sensor.
* The full application build (only `:plugins:source:libre2:*` tasks have been run).
* A hardware run. Nothing here is proven on a sensor.

## Independent review (2026-12-02)

A reviewer subagent compared every ported file against `d54709218` and re-ran the numeric core
against the C++ headers on a parameter grid (age 0-30000, factory index 0/1/512/1023, patch types
0x03/0x31/0x35/0x39/0x74, ADC 0-300, phase 1-5, plus 6 BLE payloads): every intermediate array
matched bit for bit. Its findings and what was done:

| # | Finding | Resolution |
|---|---|---|
| 1 | **Critical**: the NFC bootstrap stored a Unix `sensorStart` in a state whose clock is the algorithm epoch, so every BLE frame was refused as past wear | Fixed: `Libre2NfcBootstrap` converts to seconds since 2010-01-01 once; the test asserts the stored start is below 1e9 |
| 2 | Login-failure counter lived in the session, so it could never reach 2 | Fixed: the counter is in `Libre2Client`; two consecutive refused logins stop retries until a scan |
| 3 | No crypto known-answer tests | Fixed: `Libre2KnownAnswersTest` ports the upstream vectors (Speck block, sensor key, CRC odd-length, CTR wrap, Gen2 BLE login request, NFC enable request, NFC reply keystream, Gen1 vendor payloads and BLE frame) |
| 4 | The pipeline test only checked determinism | Fixed: the canonical lines are embedded in the test, so a plain `jvmTest` catches a numeric regression |
| 5 | State file: no fsync, the only good state could be deleted, a torn state was loaded | Fixed: fsync, previous state kept as `state.bin.prev`, `loadState` validates the configuration CRC and falls back to the backup |
| 6 | `shutdown()` was dead code | Removed; the client thread lives as long as the process by design and `stop()` closes the link |
| 7 | `connectGatt` before the permission check | Fixed: `permitted()` runs first |
| 8 | The NFC reader-mode callback wrote Compose state from a binder thread | Fixed: posted to the main thread |
| 9 | `Math.round` differs from `std::lround` for negative halves | Fixed: an `lround` helper matching C++, used at all four sites |

The multi-vector differential also caught a harness bug: the reference binary processed every
frame at a fixed minute 240 instead of the frame's own age. Fixed in `libre2-vectors.cpp`.

One deliberate deviation from the upstream Kotlin copy: `Libre2Gen1Crypto.streamingUnlockPayload`
narrows the unlock counter to 16 bits, as native 0x1a7f84 does; the two only differ past
65 535 unlocks.

## Hardware status

None. No sensor has run against this port. Nothing may be published as a reading until the
differential harness matches every vector.

## Reference harness (verified on this machine, 2026-12-01)

The upstream numeric reference builds and passes on macOS with Apple clang, so a Kotlin-vs-C++
differential run works without a device:

```
mkdir -p /tmp/libre2-src/{tools/fixtures,Common/src/main/cpp/libre2_imp/processing}
# from JugglucoNG@d54709218: tools/test-libre2-processing.py, tools/fixtures/libre2-*.cpp,
# tools/fixtures/libre2-stubs/*, Common/src/main/cpp/{SensorGlucoseData.hpp,libre2.cpp,g.cpp,sensoren.hpp},
# Common/src/main/cpp/libre2_imp/{backend.cpp,backend.hpp}, Common/src/main/cpp/libre2_imp/processing/*
python3 /tmp/libre2-src/tools/test-libre2-processing.py
```

`PASS: Libre 2 history minutes, three-frame sensor error`; `libre2-frames` passes.
`libre2-wear`/`libre2-roster` additionally need `Common/src/main/cpp/glucose.hpp` and `sizear.hpp`;
they cover app-level lifetimes, not the numeric core.

### Differential run

```
python3 plugins/source/libre2/tools/diff-reference.py --upstream /tmp/libre2-src
```

It compiles `tools/reference/libre2-vectors.cpp` against the pinned upstream headers, runs every
`src/jvmTest/resources/fram-synthetic-*.hex` through both sides
(`tools/make-synthetic-fram.py` generates them) and compares the CANONICAL lines field by field.
Floats are compared as raw bits. Pass `debug` as the reference binary's second argument to dump
the intermediate arrays (filtered history, corrections, input parameters).

Vectors (all entirely synthetic):

| File | Sensor minute | Patch type | Factory index | ADC |
|---|---|---|---|---|
| `fram-synthetic-1.hex` | 240 | 0x31 (15-day) | 512 | 120 |
| `fram-synthetic-2.hex` | 900 | 0x39 (15-day, family 3) | 200 | 140 |
| `fram-synthetic-3.hex` | 5000 | 0x74 (10-day, family 7) | 900 | 90 |

**Result 2026-12-02: MATCH, bit for bit on all three** — glucose, secondary glucose, quality,
rate, arrow, range category, temperature, history count, filtered and reported glucose, and all 31
history points (`minute:glucose:quality`) per vector. Each goes through activation →
`activationComplete` → one scan. Add vectors before extending the supported domain.

A first run of vectors 2 and 3 mismatched; the difference was in the harness, not the port: the
reference binary still processed at a fixed minute 240 instead of the frame's own age. After that
fix the histories agree even at minute 5000.

## NFC scope

Owner decision 2026-12-01: no NFC reading path. The driver streams over BLE only. One NFC
transaction stays mandatory for a *new* sensor, because it is the only source of the BLE login
record (`streamPrefix`/`salt`/`extra` from enable-streaming) and of the factory coefficients the
numeric state is built from (`make_initial_state_eu` reads the FRAM). So NFC is bootstrap only:
activate, enable streaming, read the FRAM once. No periodic scanning, no scan-card UI.
