# Custom alarm sounds — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (or
> superpowers:subagent-driven-development) and tick the boxes. Steps use `- [ ]`.

**Goal:** let a user attach their own audio file to any AAPS alarm, resolved in one place
(`CommonNotificationManager`), without touching `AlarmSound` or anything upstream PR #5446 rewrites.

**Spec:** `docs/superpowers/specs/2026-11-23-custom-alarm-sounds-design.md` (read it first; every
decision below refers to its `D1`–`D8`).

**Branch:** `feature/alerts/custom-alarm-sounds` in worktree `/Users/jetcat/Projects/Dia/AndroidAPS-merge8`,
cut from `4.0-apex-integration`.

**Build:** signed release APK is `./build-release.sh`; module tasks are the unqualified
multiplatform ones (`:implementation:testAndroidHostTest`, `:implementation:jvmTest`,
`:ui:testAndroidHostTest`, `:app:testFullDebugUnitTest ... --configure-on-demand`).

---

## Task 1 — Settings store: `CustomAlarmSounds`

**Files**
- create `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/alerts/CustomAlarmSounds.kt`
- create `implementation/src/commonMain/kotlin/app/aaps/implementation/alerts/CustomAlarmSoundsImpl.kt`
- modify `core/keys/src/commonMain/kotlin/app/aaps/core/keys/StringKey.kt` (+ one string in
  `core/keys/src/androidMain/res/values/strings.xml`)
- test `implementation/src/commonTest/kotlin/app/aaps/implementation/alerts/CustomAlarmSoundsImplTest.kt`

**Interface** (spec §7) — `fileNameFor`, `set`, `referenceCount`, `referencedFiles`, plus
`companion object { const val DIR = "alarm_sounds"; const val MAX_SECONDS = 60 }`.

**Key**
```kotlin
AlarmCustomSounds(
    key = "alarm_custom_sounds",
    defaultValue = "",
    title = KeysStrings.pref_title_alarm_custom_sounds,
    summary = KeysStrings.pref_summary_alarm_custom_sounds,
    visibility = ElementVisibility.NEVER,   // edited only from our screen
)
```
Title: `Alarm sounds`; summary: `Your own audio file for an alarm.`

**Implementation** — `@ContributesBinding(AppScope::class) @SingleIn(AppScope::class) @Inject
class CustomAlarmSoundsImpl(private val aapsLogger: AAPSLogger, private val preferences: Preferences)`.
Value is a JSON object `{"PUMP_ERROR":"a1b2c3.m4a"}` parsed with `kotlinx.serialization.json`
(already a dependency of `:implementation`). Rules:
- unknown keys / unknown enum names are dropped, logged at `warning` once per read;
- unparsable body → treated as empty, `error` logged, never thrown;
- `set(id, null)` removes the entry; an entry whose value is blank is also removed;
- serialization writes only non-null, non-blank entries, sorted by id name (stable diffs).

- [ ] **Step 1: failing test.** Cover: round trip through `set`/`fileNameFor`; `null` and `""`
      remove; unparsable JSON yields `null` and does not throw; an unknown id in the stored JSON is
      ignored; `referencedFiles()` returns exactly the set of stored names; `referenceCount` counts
      two ids sharing one file. Build the fake `Preferences` by hand (same approach as
      `CommonNotificationManagerTest`; no Mockito in `commonTest`).
- [ ] **Step 2: run it and see it fail.**
      `./gradlew :implementation:testAndroidHostTest --tests "app.aaps.implementation.alerts.CustomAlarmSoundsImplTest" --configure-on-demand`
- [ ] **Step 3: implement** interface, key, strings, impl, `@ContributesBinding`.
- [ ] **Step 4: run** the same task plus `:implementation:jvmTest` (commonTest runs on both).
- [ ] **Step 5: refresh the key golden.**
      `./gradlew :app:testFullDebugUnitTest --tests "app.aaps.keys.PreferenceKeySnapshotTest" --configure-on-demand`
      fails once and rewrites `app/src/testFull/resources/prefs-schema.txt`; read the one-line diff.
- [ ] **Step 6: commit** `feat(alerts): store a user alarm sound per notification`.

---

## Task 2 — Carry the choice: `AapsNotification.customSound` and the resolve point

**Files**
- modify `core/interfaces/.../notifications/AapsNotification.kt` (+ `val customSound: String? = null`)
- modify `implementation/.../notifications/CommonNotificationManager.kt`
  (constructor `+ customAlarmSounds: CustomAlarmSounds`; `postInternal` sets
  `customSound = customAlarmSounds.fileNameFor(id)`)
- test `implementation/src/commonTest/kotlin/app/aaps/implementation/notifications/CommonNotificationManagerTest.kt`

Resolution rule (`D1`, `D3`): the field is only filled when the notification actually carries a
sound — `sound == null` stays silent, custom or not.

- [ ] **Step 1: failing test.** In `CommonNotificationManagerTest`, extend the fake platform to
      record `customSound` and add: (a) a stored file for an id is attached to the posted
      notification; (b) no stored file → `null`; (c) `sound = null` with a stored file → both
      `sound` and `customSound` stay `null`; (d) `setAudibleAlarm` receives the custom name of the
      alarm that owns the audio, and `null` on dismiss. Update the constructor calls in the file.
- [ ] **Step 2: run** `./gradlew :implementation:testAndroidHostTest --tests "app.aaps.implementation.notifications.CommonNotificationManagerTest" --configure-on-demand` — red.
- [ ] **Step 3: implement** the field, the constructor dependency and the one-line resolve in
      `postInternal`; pass the value on in `refreshAlarmSound`.
- [ ] **Step 4: run** the test again, then `:implementation:jvmTest`.
- [ ] **Step 5: commit** `feat(alerts): resolve a custom alarm sound when a notification is posted`.

---

## Task 3 — Plumb it to the player (Android and iOS)

**Files**
- modify `core/interfaces/.../notifications/SystemNotificationPlatform.kt`
  (`setAudibleAlarm(instanceKey, sound, customSound)`)
- modify `core/interfaces/.../notifications/AlarmSoundPlayer.kt`
  (`play(..., customSound: String? = null)` + `const val OWNER_PREVIEW = "preview"`)
- modify `implementation/.../notifications/AndroidSystemNotificationPlatform.kt` (forwards it)
- modify `implementation/.../notifications/IosSystemNotificationPlatform.kt` (forwards it)
- modify `implementation/.../androidNotification/AlarmSoundPlayerImpl.kt` (stores it in
  `currentCustomSound`, main-looper confined like the rest)
- modify `implementation/.../notifications/IosAlarmSoundPlayer.kt` (ignores it, one `debug` line)
- tests: `implementation/src/androidHostTest/.../AndroidSystemNotificationPlatformTest.kt`,
  `implementation/src/iosTest/.../IosSystemNotificationPlatformTest.kt`

- [ ] **Step 1: failing tests.** Android: `setAudibleAlarm(key, ALARM, "x.m4a")` reaches
      `alarmSoundPlayer.play` with the same name; a repeat call with the same key does not replay;
      dismissing passes no custom name. iOS: the recording player asserts the parameter is ignored
      but accepted (compile-level, plus that `stop` still happens on dismiss).
- [ ] **Step 2: run** `./gradlew :implementation:testAndroidHostTest --tests "app.aaps.implementation.notifications.AndroidSystemNotificationPlatformTest" --configure-on-demand` — red.
- [ ] **Step 3: implement** the two interface changes and the three implementations. Give the new
      parameter a default value so unrelated callers (`ErrorActivity`, full-screen path) compile
      untouched.
- [ ] **Step 4: run** Android and, separately, `:implementation:jvmTest`; then
      `./gradlew :implementation:compileKotlinIosArm64 --configure-on-demand` if the iOS toolchain
      is available (otherwise record that iOS was only compiled in CI).
- [ ] **Step 5: commit** `feat(alerts): pass a custom alarm sound through to the player`.

---

## Task 4 — Android files: import, validate, play, clean up

**Files**
- create `core/interfaces/.../alerts/UserAlarmSoundFiles.kt` (spec §7)
- create `implementation/src/androidMain/.../alerts/AndroidUserAlarmSoundFiles.kt`
- create `implementation/src/iosMain/.../alerts/IosUserAlarmSoundFiles.kt` and
  `implementation/src/jvmMain/.../alerts/JvmUserAlarmSoundFiles.kt` (both return
  `ImportResult.NotSupported`, `exists` → `false`)
- modify `implementation/.../androidNotification/AlarmSoundPlayerImpl.kt` — `startMediaPlayer`
  prefers `File(context.filesDir, "${CustomAlarmSounds.DIR}/$currentCustomSound")`, falls back to
  `sound.rawRes`
- also add to `UserAlarmSoundFiles` (needed by Task 6):
  `fun exportFiles(names: Set<String>): Map<String, String>` (name → base64, 2 MB / 8 MB caps)
  and `fun restoreFromBackup(files: Map<String, String>)`
- test `implementation/src/androidHostTest/.../alerts/AndroidUserAlarmSoundFilesTest.kt`
  (Robolectric) and a pure unit test for the name/extension logic

**Import steps** (`D4`): read the SAF stream into a temp file while counting bytes, require a known
extension, then `MediaMetadataRetriever` for `has-audio` + `duration ≤ MAX_SECONDS`; on success move
the temp file to `alarm_sounds/<uuid>.<ext>`; on failure delete the temp file and return the reason.
A cached copy of the picked name is not needed: the UI keeps querying `exists`.

**Player change:** the branch is a `setDataSource(File)` next to today's `openRawResourceFd`. Any
failure (missing file, `IOException`, `onError`) logs at `error` and retries once with
`sound.rawRes`, so a bad file can never make an alarm silent. The deferred-start duration probe
(`probeSoundDurationMs`) must use the same source it will play.

- [ ] **Step 1: failing tests.** Name/extension accept-list; rejection reasons for a missing
      document, a non-audio document and a 90-second file (feed the retriever through a small
      abstraction so the test does not need real media); `cleanup` keeps referenced names and
      deletes the rest; `exists` is false after `delete`.
- [ ] **Step 2: run** `./gradlew :implementation:testAndroidHostTest --tests "app.aaps.implementation.alerts.AndroidUserAlarmSoundFilesTest" --configure-on-demand` — red.
- [ ] **Step 3: implement** the interface, the three bindings and the player branch.
- [ ] **Step 4: run** the tests, `:implementation:jvmTest`, and `:app:compileFullDebugKotlin --configure-on-demand`.
- [ ] **Step 5: physical check (user, not the agent):** pick a file, trigger a real alarm, confirm
      the file plays and that renaming the stored file falls back to the built-in sound.
- [ ] **Step 6: commit** `feat(alerts): import and play a user alarm sound on Android`.

---

## Task 5 — The screen

**Files**
- create `ui/src/commonMain/kotlin/app/aaps/ui/compose/alerts/AlarmSoundsScreen.kt`
- create `ui/src/commonMain/kotlin/app/aaps/ui/compose/alerts/AlarmSoundsViewModel.kt`
- create `ui/src/commonMain/kotlin/app/aaps/ui/compose/alerts/AlarmSoundFilePicker.kt` (expect)
  + `ui/src/androidMain/.../AlarmSoundFilePicker.android.kt`,
  `ui/src/iosMain/.../AlarmSoundFilePicker.ios.kt`, `ui/src/jvmMain/.../AlarmSoundFilePicker.jvm.kt`
- create `ui/src/commonMain/kotlin/app/aaps/ui/keys/UiIntentKey.kt` (`AlarmSounds` enum value) and
  register it with `withCompose(ComposeScreenContent { onBack -> AlarmSoundsScreen(onBack) })` in
  `BuiltInSearchables.alerts`
- modify `ui/src/androidMain/res/values/strings.xml` (English only)

**Screen** (`D5`, `D6`): a column of `NotificationCategory` headers; under each, the ids from
`NotificationId.entries.filter { it.defaultLevel == URGENT && it.category == header }`. Row:
prettified enum name, current state (`Default` / file name / `file missing`), buttons *Choose*,
*Reset*, *Test*. Test plays through `AlarmSoundPlayer` with `OWNER_PREVIEW` and toggles to *Stop*.
Leaving the screen stops the preview. Import failures surface as a snackbar-free inline note
(`NOT_AUDIO` / `TOO_LONG` / `UNREADABLE` → one string each).

**ViewModel:** `metroViewModel<AlarmSoundsViewModel>()`, exposes an immutable `StateFlow<UiState>`
(rows + picker target + note), and `onOpen` triggers `userAlarmSoundFiles.cleanup(customSounds.referencedFiles())`
(`D7`).

- [ ] **Step 1: failing test.** `ui/src/commonTest/.../alerts/AlarmSoundsViewModelTest.kt`: rows are
      grouped and ordered by category then id; a stored name shows `file missing` when
      `exists` is false; `reset` calls `set(id, null)`; `import` stores the returned name under the
      row being edited; a rejected import leaves the previous choice untouched and sets the note.
- [ ] **Step 2: run** `./gradlew :ui:testAndroidHostTest --tests "app.aaps.ui.compose.alerts.AlarmSoundsViewModelTest" --configure-on-demand` — red.
- [ ] **Step 3: implement** the ViewModel, then the screen, then the pickers (Android actual uses
      `ActivityResultContracts.OpenDocument()`; iOS/jvm render a note).
- [ ] **Step 4: run** the test and `./gradlew :ui:compileKotlinJvm --configure-on-demand`.
- [ ] **Step 5: graph golden.** `./gradlew :app:testFullDebugUnitTest --tests "app.aaps.di.metro.GraphScopeStabilityTest" --configure-on-demand`; if the new binding is listed, add it to the matching pinned list in the same commit.
- [ ] **Step 6: commit** `feat(alerts): screen to give an alarm its own sound file`.

---

## Task 6 — User sounds in the settings backup (spec D9)

**Files**
- modify `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/maintenance/Prefs.kt`
  (`val files: Map<String, String> = emptyMap()` — name → base64, additive)
- modify `implementation/src/commonMain/kotlin/app/aaps/implementation/maintenance/formats/PrefsFormatCodec.kt`
  (encode/decode optional top-level `alarmSounds` object; `kotlin.io.encoding.Base64` is already used
  there)
- modify `implementation/src/androidMain/kotlin/app/aaps/implementation/maintenance/ImportExportPrefsImpl.kt`
  (`Prefs(entries, metadata, userAlarmSoundFiles.exportFiles(customSounds.referencedFiles()))`;
  two new constructor dependencies)
- modify `implementation/src/commonMain/kotlin/app/aaps/implementation/maintenance/PreferenceImportApplier.kt`
  (in `apply`, after values are written, `userAlarmSoundFiles.restoreFromBackup(prefs.files)`)
- tests: `implementation/src/commonTest/.../formats/PrefsFormatCodecTest.kt`,
  `implementation/src/androidHostTest/.../maintenance/PreferenceImportApplierTest.kt`

`PrefsFormatCodec` already HMACs the whole JSON body, so the embedded files are authenticated.
The field is optional: a backup without it still loads; a reader that does not know it ignores it.
Base64 is decoded only on restore (never on the alarm path).

- [ ] **Step 1: failing tests.** Codec: a `Prefs` with one file round-trips through encode/decode;
      a file-less `Prefs` produces the exact same JSON bytes as today (frozen-format guarantee);
      a malformed `alarmSounds` entry is skipped without failing the import. Applier: after `apply`,
      `restoreFromBackup` was called with the file map; `preview` does not restore anything.
- [ ] **Step 2: run**
      `./gradlew :implementation:testAndroidHostTest --tests "app.aaps.implementation.maintenance.PreferenceImportApplierTest" --configure-on-demand`
      and `:implementation:jvmTest` — red.
- [ ] **Step 3: implement** the field, codec, export and restore. Keep the caps in
      `AndroidUserAlarmSoundFiles` so a 60 s mp3 cannot turn a backup into a 100 MB file.
- [ ] **Step 4: run** both tasks and `:implementation:testAndroidHostTest --tests "app.aaps.implementation.maintenance.formats.EncryptedPrefsFormatTest"`.
- [ ] **Step 5: physical check (user):** export settings, clear the sound file, import the backup,
      confirm the sound plays.
- [ ] **Step 6: commit** `feat(alerts): include user alarm sounds in the settings backup`.

---

## Task 7 — Docs and the full gate

- [ ] Document the feature for users in `docs/superpowers/specs/2026-11-23-custom-alarm-sounds-design.md`
      (status → implemented, plus a "how to use" paragraph) and note the #5446 interaction rule
      where the CGM sound keys live once that PR lands.
- [ ] Run the unit suite for the touched modules:
      `./gradlew :implementation:testAndroidHostTest :implementation:jvmTest :ui:testAndroidHostTest :app:testFullDebugUnitTest --configure-on-demand`
      (KSP flake: retry once without cleaning, then `--max-workers=1`).
- [ ] `./gradlew :app:assembleFullDebug --configure-on-demand` compiles the real app graph.
- [ ] `./build-release.sh` only when the user asks for a release build, then copy the APK to
      `~/Downloads`.
- [ ] Report which branches the work landed on. Production
      `4.0-apex-integration` only: this is a new feature, so oldstable
      `beta-3.4.2.6-apex` does not take it.
