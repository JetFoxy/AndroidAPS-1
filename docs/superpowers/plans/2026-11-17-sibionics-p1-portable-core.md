# Sibionics Native Source — P1: Portable Core + Tests

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Port the pure-Kotlin Sibionics corpus (algorithm cores, protocol, policies, journal, adaptive2) from JugglucoNG into a new `plugins/source/sibionics` module with the JugglucoNG test suite ported and green, before any BLE/UI work.

**Architecture:** New KMP module `:plugins:source:sibionics` (package `app.aaps.plugins.source.sibionics`) built on the repo's `kmp-android-library` convention. P1 adds **only** `commonMain` (pure Kotlin/stdlib + `java.io`) and `commonTest`. No Android APIs, no AAPS deps, no strings/resources, no plugin class yet. Files are copied byte-for-byte from JugglucoNG with only package/import renames.

**Tech Stack:** Kotlin (stdlib + `java.io`), JUnit via repo `kmp-test-defaults`, Gradle KMP.

**Spec:** `docs/superpowers/specs/2026-11-17-sibionics-native-source-design.md` (decisions: pure Kotlin, full algorithm scope, STOCK default, one active sensor; this plan covers P1 only — P2 BLE+plugin, P3 setup UX, P4 polish get their own plans after P1 lands).

## Global Constraints

- Working dir for every task: `/Users/jetcat/Projects/Dia/AndroidAPS-sibionics` (branch `4.0-sibionics-source`). Source repo: `/Users/jetcat/Projects/Dia/JugglucoNG` (read-only reference).
- Pure Kotlin only: no C++/JNI, no Android APIs in `commonMain`. (`java.io` is allowed — JVM-family targets.)
- Port files with `cp`/mechanical `sed`, never rewrite bodies. **Only these textual changes are allowed in P1:**
  1. `package tk.glucodata.drivers.sibionics` → `package app.aaps.plugins.source.sibionics` (and `.adaptive2` / `.v116a` subpackages map identically: `…sibionics.adaptive2` → `…sibionics.adaptive2`, `…sibionics.v116a` → `…sibionics.v116a`)
  2. imports of the same packages renamed identically
  3. `import tk.glucodata.Log` → `import app.aaps.plugins.source.sibionics.SibionicsLog` (new facade, Task 3) and `Log.` call sites → `SibionicsLog.`
  4. `import tk.glucodata.GlucoseUncertainty` → in-package `import app.aaps.plugins.source.sibionics.GlucoseUncertainty` (new local type, Task 5)
  Any other change to a ported file is a bug — verify with `diff` that only import/package/Log lines differ.
- Line endings of copied files are preserved as-is (AGENTS.md: preserve CRLF).
- Test CSV/TSV fixtures must remain byte-identical (`shasum -a 256` before and after copy must match).
- Every task ends green: `./gradlew :plugins:source:sibionics:<testTask> ` from Task 0's discovery step.
- Never open `build/`, `.gradle/`, `bin/` (generated mirrors).
- No test silently excluded: every excluded JugglucoNG test file gets a line in `plugins/source/sibionics/PORT-NOTES.md` with the reason.

## Review Focus

- **Fixture corruption during copy** — a replay CSV with a single mangled row would still "pass" the copy but poison equivalence forever. Expected behavior: checksums match. Test: Task 1 Step 3 (shasum before/after).
- **Package-rename collateral damage** — a `sed` hitting a string literal or comment containing `tk.glucodata.drivers.sibionics` is harmless; a `sed` hitting numeric code is fatal. Expected: `diff` shows changes only on package/import/Log lines. Test: each port task's diff-verification step.
- **Unit conversion drift** — `MGDL_PER_MMOLL` (in `SibionicsConstants.kt`) is the single mmol→mg/dL conversion point. Expected: byte-identical port; replay tests pin it. Test: Exact-core replay tests in Tasks 4/5.
- **Silent test exclusion** — dropped tests of ported subsystems would hide regressions. Expected: every JugglucoNG test file either ported or listed in `PORT-NOTES.md` with reason. Test: Task 7 Step 1 inventory reconciliation.
- **Module accidentally depending on AAPS/Android classes in commonMain** — would break the P2 plan's assumption that the corpus is portable to any JVM-family target. Test: Task 0's build green proves it; any `app.aaps.` or `android.` import in `commonMain` fails the Task 7 inventory check.

---

### Task 0: Module skeleton + test-task discovery

**Files:**
- Modify: `settings.gradle` (add one include line)
- Create: `plugins/source/sibionics/build.gradle.kts`
- Create: `plugins/source/sibionics/.gitignore` (if the repo pattern requires per-module gitignore — copy the shape from `plugins/source/.gitignore` if it exists; otherwise skip)
- Create: `plugins/source/sibionics/PORT-NOTES.md` (exclusion log, starts empty)

**Interfaces:**
- Produces: Gradle project `:plugins:source:sibionics` with a `commonTest` source set, empty `src/commonMain/kotlin/app/aaps/plugins/source/sibionics/` and `src/commonTest/kotlin/`. Later tasks copy files into these trees. The test task name discovered here is used verbatim by all later tasks.

- [ ] **Step 1: Add the include.** In `settings.gradle`, add `include ':plugins:source:sibionics'` directly below the existing `include ':plugins:source'` line (read the file first; keep its ordering style). Note: the `StringOwnerModules.kt` entry from the spec is deferred to P2 — it is only required together with `registerKeyStrings(...)`, which P1 (no `res` strings) does not use.
- [ ] **Step 2: Write the build file.** Model it on `plugins/source/build.gradle.kts` with these deltas: no compose plugin/blocks, no `registerKeyStrings(...)`, no `androidResources`, no androidMain work-runtime deps, no androidHostTest deps; `commonMain` keeps only `implementation(kotlin("test"))`-free stdlib (no project deps at all); keep the `kmp-android-library`, metro, and test-defaults convention plugins exactly as `plugins/source` declares them; add `commonTest { dependencies { implementation(kotlin("test")) } }`. If the convention plugins demand a `kotlin { }` target block shape, copy it verbatim from `plugins/source`.
- [ ] **Step 3: Discover the test task name.**
  Run: `./gradlew --configure-on-demand :plugins:source:sibionics:tasks --all | grep -iE 'test'`
  Note which task compiles/runs `commonTest` for a JVM-family target (candidates: `jvmTest`, `runCommonTests`, or `testDebugUnitTest` under the android target). Record the chosen name in this plan's margin and in `PORT-NOTES.md` header; all later steps call it `<TEST>`.
- [ ] **Step 4: Sanity build.**
  Run: `./gradlew --configure-on-demand :plugins:source:sibionics:<TEST>`
  Expected: BUILD SUCCESSFUL with `failOnNoDiscoveredTests = false` (no test sources yet). If the convention requires at least one source, create a placeholder `plugins/source/sibionics/src/commonTest/kotlin/app/aaps/plugins/source/sibionics/PlaceholderTest.kt` with one trivial `kotlin.test.Test` function (deleted in Task 7).
- [ ] **Step 5: Commit.** `git add settings.gradle plugins/source/sibionics` && `git commit -m "sibionics: add plugins/source/sibionics module skeleton (P1)"`.

### Task 1: Constants, policies, journal, small support files + their tests

**Files:**
- Copy (JugglucoNG `Common/src/main/java/tk/glucodata/drivers/sibionics/` → `plugins/source/sibionics/src/commonMain/kotlin/app/aaps/plugins/source/sibionics/`): `SibionicsConstants.kt`, `SibionicsProtocol.kt`, `SibionicsSampleJournal.kt`, `SibionicsSessionPolicy.kt`, `SibionicsResetPolicy.kt`, `SibionicsVariantLock.kt`, `SibionicsProbeSensitivity.kt`, `SibionicsBattery.kt`, `SibionicsNotificationDispatcher.kt`, `SibionicsStartupRecovery.kt`, `SibionicsSourceJournalBackup.kt`
- Copy tests (JugglucoNG `Common/src/test/java/tk/glucodata/drivers/sibionics/` → `.../src/commonTest/kotlin/app/aaps/plugins/source/sibionics/`, after triage below): `SibionicsProtocolExtraTests.kt`, `SibionicsSampleJournalTest.kt`, `SibionicsSessionPolicyTest.kt`, `SibionicsResetPolicyTest.kt`, `SibionicsVariantLockTest.kt`, `SibionicsProbeSensitivityTest.kt`, `SibionicsBatteryTest.kt`, `SibionicsNotificationDispatcherTest.kt`, `SibionicsStartupRecoveryTest.kt`, `SibionicsSourceJournalBackupTest.kt`, `SibionicsObservationCadenceTest.kt`
- Copy resource: `Common/src/test/resources/sibionics/probe-sensitivity-native.tsv` → `plugins/source/sibionics/src/commonTest/resources/sibionics/probe-sensitivity-native.tsv`

**Interfaces:**
- Consumes: Task 0 module + `<TEST>` task name.
- Produces: package `app.aaps.plugins.source.sibionics` containing `SibionicsConstants` (incl. `MGDL_PER_MMOLL`, variants, UUIDs, `SENSOR_GEN`), `SibionicsProtocol` (`parseChinese`/`parseV120`, `deriveSessionKey(variant)`, `buildAuthPacket`), `SibionicsSampleJournal`, `SibionicsSessionPolicy`, `SibionicsResetPolicy`, `SibionicsVariantLock`, `SibionicsProbeSensitivity.tryDecode`, `SibionicsBattery`, `SibionicsNotificationDispatcher`, `SibionicsStartupRecovery`, `SibionicsSourceJournalBackup` — all with JugglucoNG-public signatures unchanged. Tasks 2–6 import these directly.
- Triage rule for each test file above: `grep -E 'import tk\.(glucodata\.(?!drivers\.sibionics)|.*?)' <file>` — if the file imports any `tk.glucodata.*` class outside `tk.glucodata.drivers.sibionics.*`, do not port it; add a line to `PORT-NOTES.md` instead. (If the grep tool can't do negative lookahead, list imports with `grep '^import'` and eyeball.)

- [ ] **Step 1: Copy the main files with `cp -p`** into the destinations above (subdirectories as needed).
- [ ] **Step 2: Apply the rename rule.** `sed` the package/import renames from Global Constraints items 1–2 on each copied file. Verify per file: `diff <(original) <(copy)` shows changes only on `package`/`import` lines.
- [ ] **Step 3: Copy `probe-sensitivity-native.tsv` and verify checksum:** `shasum -a 256` both copies match.
- [ ] **Step 4: Triage and copy the listed test files** (same rename rule); write `PORT-NOTES.md` lines for any that fail the triage.
- [ ] **Step 5: Run.** `./gradlew --configure-on-demand :plugins:source:sibionics:<TEST>` — Expected: PASS (all ported tests green; if a ported test fails, stop and inspect: it must be a porting artifact, never an algorithm change).
- [ ] **Step 6: Commit.** `git commit -m "sibionics: port constants/protocol/policies/journal corpus + tests (P1)"`.

### Task 2: v115G exact core

**Files:**
- Copy: `SibionicsExactV115GClip.kt` (21,667 lines), `SibionicsExactV115GCore.kt`
- Copy tests: `SibionicsExactV115GCoreTest.kt`
- Copy resources: `sibionics_exact_v115g_replay.csv` → `src/commonTest/resources/`

**Interfaces:**
- Consumes: Task 1 constants/types (`SibionicsSensorObservation`, `SibionicsChemicalSignal` arrive in Task 3 — if the v115G core compiles against them, copy the two small data classes now exactly as written in JugglucoNG `SibionicsAlgorithm.kt:41–91`, marked in `PORT-NOTES.md` as "copied early; not re-touched in Task 5").
- Produces: `app.aaps.plugins.source.sibionics.SibionicsExactV115GCore` with unchanged public surface; replay-verified by `SibionicsExactV115GCoreTest`.

- [ ] **Step 1: Check the core's imports** (`grep '^import' SibionicsExactV115GClip.kt SibionicsExactV115GCore.kt`): expect only intra-package. If it needs `SibionicsSensorObservation`/`SibionicsChemicalSignal`, copy those two data classes verbatim into `SibionicsAlgorithm.kt` skeleton now (rename rule only) and note it in `PORT-NOTES.md`.
- [ ] **Step 2: Copy + rename (rule items 1–2 only); diff-verify.**
- [ ] **Step 3: Copy the replay CSV; checksums must match.**
- [ ] **Step 4: Port `SibionicsExactV115GCoreTest.kt`** (triage + rename as Task 1).
- [ ] **Step 5: Run `<TEST>`** — Expected: PASS, including the full `sibionics_exact_v115g_replay.csv` replay.
- [ ] **Step 6: Commit.** `git commit -m "sibionics: port exact v115G core + replay test (P1)"`.

### Task 3: v116A exact core

**Files:**
- Copy: `v116a/SibionicsExactV116A.kt` (27,481 lines) → `src/commonMain/kotlin/app/aaps/plugins/source/sibionics/v116a/`
- Copy tests: `SibionicsExactV116ACoreTest.kt`, `SibionicsRealTraceEvaluationTest.kt`
- Copy resources: `sibionics_exact_v116a_startup.csv`, `sibionics_v116a_device_trace.csv`, `sibionics_v116a_real_events.csv`

**Interfaces:**
- Consumes: Task 1 + Task 2 types as needed (same triage: intra-package imports only per JugglucoNG survey).
- Produces: `app.aaps.plugins.source.sibionics.v116a.SibionicsExactV116A` / `SibionicsExactV116ACore` (imported by `SibionicsAlgorithm.kt` in JugglucoNG — keep the `v116a` subpackage).

- [ ] **Step 1: Verify imports are intra-package only.**
- [ ] **Step 2: Copy + rename + diff-verify.**
- [ ] **Step 3: Copy 3 CSVs; checksums match.**
- [ ] **Step 4: Port the two test files** (triage; `SibionicsRealTraceEvaluationTest.kt` excluded to `PORT-NOTES.md` if it depends on non-corpus classes).
- [ ] **Step 5: Run `<TEST>`** — Expected: PASS (v116A replay green).
- [ ] **Step 6: Commit.** `git commit -m "sibionics: port exact v116A core + trace tests (P1)"`.

### Task 4: Algorithm layer + Log facade

**Files:**
- Create: `src/commonMain/kotlin/app/aaps/plugins/source/sibionics/SibionicsLog.kt` — minimal facade: `object SibionicsLog { var sink: ((level: Int, tag: String?, message: String) -> Unit)? = null; fun d/w/i/e(tag: String?, message: String) }`. P2 wires `sink` to `AAPSLogger`; P1 leaves it null-safe.
- Create: `src/commonMain/kotlin/app/aaps/plugins/source/sibionics/GlucoseUncertainty.kt` — port the `tk.glucodata.GlucoseUncertainty` data class verbatim (fields: lower/upper mg/dL semantics as used by callers; check JugglucoNG `Common/src/main/java/tk/glucodata/GlucoseUncertainty.kt` and copy its body with rename rule only).
- Copy: `SibionicsAlgorithm.kt`, `SibionicsAdaptiveAlgorithm.kt`, `SibionicsBalancedAlgorithm.kt`, `SibionicsResponsiveAlgorithm.kt`, `SibionicsAlgorithmRebuilder.kt`, `SibionicsReplayHarness.kt`, `SibionicsAdaptiveV2Trace.kt`, `SibionicsLegacyMigration.kt` → **NOT ported** (excluded, add `PORT-NOTES.md` line: legacy migration dropped per spec).
- Copy tests: `SibionicsAlgorithmExtraTests.kt`, `SibionicsAlgorithmRebuilderTest.kt`, `SibionicsAlgorithmRebuilderExtraTests.kt`, `SibionicsSensitivityExtraTests.kt`, `SibionicsSmoothingCharacterisationTest.kt`, `SibionicsAbsoluteScaleRegressionTest.kt`, `SibionicsModelComparisonTest.kt`, `SibionicsAdaptiveAlgorithmTest.kt`, `SibionicsAdaptivePlausibilityTest.kt`, `SibionicsAdaptiveV2SelectionTest.kt`, `SibionicsSessionRestartPersistenceTest.kt`, `SibionicsEmissionPrecisionTest.kt`, `SibionicsDeviceBindingTest.kt` (triage — likely excluded, managed-sensor framework), `SibionicsProbePersistenceTest.kt` (triage — registry-dependent parts likely excluded)

**Interfaces:**
- Consumes: Tasks 1–3 (constants, cores). `tk.glucodata.GlucoseUncertainty` source body for the local copy.
- Produces: `app.aaps.plugins.source.sibionics.SibionicsAlgorithmContext` with JugglucoNG signatures (`configure(shortCode, sensitivity, variant, selection)`, `process(rawMmol, temperatureC, index, mode, impedance, eventTimeMs, calibrationAnchors): Float`, `snapshot(): ByteArray`, `latestEstimate`), `SibionicsAlgorithmSelection` (STOCK…ADAPTIVE_V2_CALIBRATED with storageIds), `SibionicsCalibrationAnchor`, `SibionicsAlgorithmRebuilder.rebuild(...)`. Tasks 5 and P2 depend on these exact names.

- [ ] **Step 1: Port the `GlucoseUncertainty` body** from JugglucoNG core (rename rule; read the original first). Note in `PORT-NOTES.md` that P2 will map it to `GV.noise`.
- [ ] **Step 2: Create `SibionicsLog` facade** (shape above).
- [ ] **Step 3: Copy the six algorithm files + rename;** for `SibionicsAdaptiveV2Trace.kt` and any `Log.` call sites in other copied files, apply rule item 3 (`Log.` → `SibionicsLog.`). Diff-verify: only package/import/Log lines changed.
- [ ] **Step 4: Triage + port the test list;** exclusions logged.
- [ ] **Step 5: Run `<TEST>`** — Expected: PASS.
- [ ] **Step 6: Commit.** `git commit -m "sibionics: port algorithm layer, selections, rebuilder + tests (P1)"`.

### Task 5: adaptive2 package

**Files:**
- Copy: `adaptive2/AdaptiveV2Estimator.kt`, `adaptive2/AdaptiveV2Observation.kt`, `adaptive2/AdaptiveV2State.kt`, `adaptive2/AdaptiveV2Modes.kt`, `adaptive2/AdaptiveV2Estimate.kt`, `adaptive2/AdaptiveV2Context.kt`, plus any remaining `adaptive2/*.kt` (JugglucoNG survey lists ~7 files; inventory with `ls`) → `src/commonMain/kotlin/app/aaps/plugins/source/sibionics/adaptive2/`
- Copy tests: everything under JugglucoNG `Common/src/test/java/tk/glucodata/drivers/sibionics/adaptive2/` (inventory with `ls`), triage per rule.

**Interfaces:**
- Consumes: Task 4 (`SibionicsSensorObservation`, anchors, trace types).
- Produces: `app.aaps.plugins.source.sibionics.adaptive2.SibionicsAdaptiveV2Context.process(observation, temperatureC, impedance, eventTimeMs, references, stockComparisonMmol, adaptiveV1ComparisonV1Mmol): ProbabilisticGlucoseEstimate?` — consumed by Task 4's `SibionicsAlgorithmContext` (already imported there).

- [ ] **Step 1: Inventory both directories** (`ls`); port every file, rename to `…sibionics.adaptive2`, diff-verify.
- [ ] **Step 2: Triage + port adaptive2 tests;** log exclusions.
- [ ] **Step 3: Run `<TEST>`** — Expected: PASS (full module suite green).
- [ ] **Step 4: Commit.** `git commit -m "sibionics: port adaptive2 estimator package + tests (P1)"`.

### Task 6: Replay harness + inventory reconciliation

**Files:**
- Verify/copy: `SibionicsReplayHarness.kt` already ported in Task 4; ensure its test `SibionicsReplayHarnessExtraTests.kt` is ported (triage).
- Create: `plugins/source/sibionics/PORT-NOTES.md` final content (exclusion log complete).

**Interfaces:**
- Consumes: everything ported so far.
- Produces: complete P1 corpus; no remaining untriaged JugglucoNG sibionics test files.

- [ ] **Step 1: Reconcile the inventory.** For every file in JugglucoNG `Common/src/main/java/tk/glucodata/drivers/sibionics/**` and its test tree: either ported (present under `plugins/source/sibionics/src/commonMain|commonTest`) or logged in `PORT-NOTES.md`. Mechanism: `rg --files` both trees, compare lists in a scratch note; fix discrepancies by porting or logging. Files with `tk.glucodata.*` non-sibionics imports that are NOT yet logged: log them (Registry/BleManager/ResetReminder/wizard go to P2/P3 — log with that reason).
- [ ] **Step 2: Grep guard:** `grep -rE 'import (android\.|app\.aaps\.)' plugins/source/sibionics/src/commonMain/` must return nothing. Also `grep -r 'tk\.glucodata' plugins/source/sibionics/src/` must return nothing outside comments.
- [ ] **Step 3: Full run.** `./gradlew :plugins:source:sibionics:<TEST>` (without `--configure-on-demand` this time) — Expected: PASS.
- [ ] **Step 4: Delete the placeholder test** from Task 0 if created.
- [ ] **Step 5: Commit.** `git commit -m "sibionics: P1 inventory reconciliation + replay harness test (P1)"`.
