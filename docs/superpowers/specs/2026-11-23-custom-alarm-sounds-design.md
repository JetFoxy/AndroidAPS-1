# Custom alarm sounds — design

**Date:** 2026-11-23
**Status:** implemented on `feature/alerts/custom-alarm-sounds` (off `4.0-apex-integration`)
**Branch:** `feature/alerts/custom-alarm-sounds` off `4.0-apex-integration`
**Upstream context:** PR #5446 and #5397 (CGM alarms + the Trio sound library), #5086;
issues #275, #1540, #2487 are the long-open "let me pick my own sound" requests.

## 1. Problem

A user can not choose an audio file for an AAPS alarm. Upstream answers the *adjacent* question:
#5446 gives every CGM alarm a choice from a fixed, shipped library (Trio sounds), picked through a
per-alarm `StringKey` (`default` / `none` / `trio_*`). Arbitrary files, and sound choice for
anything that is not a CGM alarm (pump, bolus, Nightscout, automation), are not covered there and
have no upstream implementation.

We want the uncovered half — a user file per alarm — without moving away from the shape upstream
is building.

## How to use it

Settings → Alerts → **Alarm sounds** lists every alarm that carries sound, grouped by category.
*Choose file* opens the system file picker; the picked file is copied into AAPS private storage and
immediately used for that alarm. *Stop* ends the preview; while a real alarm is sounding, *Test* is refused with a note instead of
preempting it. *Reset* goes back to the built-in sound. A file with no audio track, longer than
60 s, larger than 8 MB or unreadable is rejected with a short message that clears itself after a few
seconds, and the previous choice stays. Exported settings carry the chosen files (`alarmSounds` in
the backup JSON), so a backup/restore brings them back; on a different device a missing file simply
falls back to the built-in sound.

## 2. How sound flows today

1. Call site: `notificationManager.post(id, text, sound = AlarmSound.X)`.
2. `CommonNotificationManager` keeps `AapsNotification(sound)` and decides which alarm owns the
   audio (`refreshAlarmSound`).
3. `SystemNotificationPlatform.setAudibleAlarm(key, sound)` → `AlarmSoundPlayer.play(sound, owner)`.
4. Android: `AlarmSoundPlayerImpl` loops `R.raw.*` with a volume ramp; the tray notification is
   posted on a silent channel (`postSilentAlarmNotification`).
5. A separate full-screen path (`UiInteraction.runAlarm` → `AlarmNotificationManager`) uses an
   Android channel one-shot plus the same player.

Consequence: **the notification alarm path is already app-side**. Channels are not involved, so a
user file only has to reach the player. Channels, `AlarmSound`, and `AlarmSoundResources` stay
untouched.

## 3. Goals

- A user file for any alarm posted through `NotificationManager`, with no edits at the ~40 call
  sites.
- Also covers the CGM alarms #5446 will add: they post through the same manager.
- `AlarmSound`, `AlarmSoundResources`, `AlarmNotificationManager` and #5446's keys are not modified.
- A missing or broken file never silences a medical alarm.
- The choice survives a restart and is exported with the settings as a file name.

## 4. Non-goals for v1

- iOS (file from Files + `AVAudioPlayer`).
- The full-screen `runAlarm` path (bolus error, automation, some pump drivers): it has no
  `NotificationId` and needs its own mapping.
- A "no sound" choice for non-CGM alarms (upstream has that only for CGM).

The user-selected audio files **are** included in the settings backup (see D9); the built-in sounds
already need no backup — they ship in the APK. `cgm-remote-monitor` has only two sounds,
`alarm.mp3` and `alarm2.mp3`, and both are already in AAPS byte-for-byte (`alarm.mp3` and
`urgentalarm.mp3`, AGPL-3.0 on both sides), so no upstream sound set is copied.
- Wear, and any rule engine ("my alarm when condition X").

## 5. Decisions

**D1. One resolve point: `CommonNotificationManager.postInternal`.**
It already builds the `AapsNotification`. Reading the override there covers every alarm, including
future ones, and survives #5446 being merged with zero changes on our side.

**D2. `AlarmSound` is not touched.**
It stays the closed enum of built-in sounds. #5446 extends it; our code neither reads nor writes
the new values.

**D3. New field `customSound: String?` next to `sound`, not instead of it.**
`sound` remains the fallback *and* the thing that marks the alarm tier (`URGENT` + sound). The new
field is a platform-neutral file name — not a `Uri`, not a `File`.

**D4. The file is copied into private storage when chosen.**
`filesDir/alarm_sounds/<uuid>.<ext>`. A persisted SAF URI does not survive reinstall/restore and
breaks with cloud providers; a copy fixes both and lets the original file move or be deleted.

**D5. Entry point: one "Alarm sounds" screen.**
Rows come from `NotificationId.entries.filter { it.defaultLevel == URGENT }` grouped by
`NotificationCategory`, so a new alarm appears without a code change. A row shows the alarm name,
its current choice (`Default` / file name / `file missing`) and three buttons: choose file, reset,
test. Row labels are the enum names prettified (`PUMP_ERROR` → `Pump error`): upstream has no
per-notification display name, and 28 new localized strings would be worse than an honest English
label.

**D5b. The automation "Notification" action can carry its own sound.**
Automation messages are posted by `ActionNotification` as `AUTOMATION_MESSAGE` (IMPORTANT, silent),
and one id is shared by every automation, so the per-id screen cannot express "this automation has
this sound". The action therefore stores its own choice in its JSON (`sound`: empty, `alarm`, or a
stored file name) and posts through `NotificationManager.postWithCustomSound`, raising the level to
URGENT only when a sound was chosen. The file picker is shared with the alarm-sounds screen. The editor shows the choice explicitly
(No sound / Alarm sound chips, plus the picked file's original name) and has a Play/Stop button that
previews through the same player, refusing to preempt a sounding alarm. Import failures and a
missing file at alarm time are logged, because a silent fallback to the built-in sound is otherwise
invisible in a log.

**D6. Preview goes through the same player.**
`AlarmSoundPlayer.play(AlarmSound.ALARM, OWNER_PREVIEW, customSound = name)`, stopped by the button
or on leaving the screen. No notification is posted and no alarm state is touched.

**D7. Cleanup runs when the sounds screen opens, not on every start.**
That is where orphaned files become visible anyway, it needs no startup hook, and deleting a file
that is still playing is harmless on Android (the player holds an open fd).

**D8. iOS and desktop fall back.**
`customSound` reaches the player; iOS ignores it and plays `sound`, with one log line. No
`expect/actual` in the player until phase 2.

**D9. User files travel in the settings backup.**
`Prefs` gains an optional `files: Map<String, String>` (name → base64) section, written into the
same backup JSON by `PrefsFormatCodec` as a top-level `alarmSounds` object. The whole file is
HMAC-authenticated, so the bytes cannot be edited; they are not encrypted with the password (only
the settings blob is), which is an accepted trade-off — alarm audio is not secret. A backup whose
integrity status is ERROR restores no files. Export collects exactly the files referenced by
`CustomAlarmSounds.referencedFiles()`; import restores them to `filesDir/alarm_sounds/`. Caps:
8 MB per file and 8 MB total per backup, the same ceiling as import, so anything importable is
backup-able; files that do not fit are skipped with a warning log. The field is optional and
additive: old backups still load and older readers ignore it.

## 6. Flow

```
post(id, sound)                      [call sites, unchanged]
      |
      v
CommonNotificationManager.postInternal
      |  customAlarmSounds.fileNameFor(id)  -> customSound
      v
AapsNotification(sound, customSound)
      |
      +--> platform.show(...)            (silent channel, as today)
      |
      +--> refreshAlarmSound -> setAudibleAlarm(key, sound, customSound)
                                     |
                                     v
                        AlarmSoundPlayer.play(sound, owner, postedAt, customSound)
                                     |
                                     v
                  AlarmSoundPlayerImpl: filesDir/alarm_sounds/<name> ?: R.raw.<sound>
```

## 7. Types and signatures

```kotlin
// core/interfaces/.../notifications/AapsNotification.kt
data class AapsNotification(
    // ...
    val sound: AlarmSound? = null,
    val customSound: String? = null,   // file name inside alarm_sounds/, null = built-in
    // ...
)

// core/interfaces/.../notifications/AlarmSoundPlayer.kt
fun play(
    sound: AlarmSound,
    ownerTag: String,
    postedAtElapsedRealtime: Long = 0L,
    customSound: String? = null,
)

// core/interfaces/.../notifications/SystemNotificationPlatform.kt
fun setAudibleAlarm(instanceKey: Int?, sound: AlarmSound?, customSound: String? = null)

// core/interfaces/.../alerts/CustomAlarmSounds.kt
interface CustomAlarmSounds {
    fun fileNameFor(id: NotificationId): String?
    fun set(id: NotificationId, fileName: String?)
    fun referenceCount(fileName: String): Int
    fun referencedFiles(): Set<String>
}

// core/interfaces/.../alerts/UserAlarmSoundFiles.kt
interface UserAlarmSoundFiles {
    suspend fun import(uri: String): ImportResult
    fun exists(fileName: String): Boolean
    fun delete(fileName: String)
    fun cleanup(keep: Set<String>)

    sealed interface ImportResult {
        data class Stored(val fileName: String) : ImportResult
        data class Rejected(val reason: Reason) : ImportResult
        data object NotSupported : ImportResult          // iOS / desktop
    }
    enum class Reason { NOT_AUDIO, TOO_LONG, UNREADABLE }
}
```

Shared constants (`CustomAlarmSounds` companion): `DIR = "alarm_sounds"`, `MAX_SECONDS = 60`.
`AlarmSoundPlayer.OWNER_PREVIEW = "preview"`.

## 8. Storage, import, validation

- One `StringKey.AlarmCustomSounds("alarm_custom_sounds", "")`. The value is JSON
  `{"PUMP_ERROR":"a1b2c3.m4a"}`. Exported as an ordinary string; on another device the names are
  simply absent — a normal state (fallback + "file missing" in the UI), never an error.
- Import: SAF `OpenDocument` (`audio/*`) → copy to `filesDir/alarm_sounds/<uuid>.<ext>` → validate
  with `MediaMetadataRetriever`: an audio track exists and the duration is 0 < d ≤ 60 s.
- Backup: `PrefsFormatCodec` writes the referenced files as base64 under the top-level
  `alarmSounds` JSON key; `PreferenceImportApplier.apply` restores them. The HMAC already covers
  the whole JSON body, so file bytes are authenticated.
- Accepted extensions: `mp3`, `m4a`, `aac`, `ogg`, `wav`. Anything else is `NOT_AUDIO`.
- The stored name is generated (`UUID`); the user's original file name and path are not kept.
- Reading is best effort: a malformed JSON body is treated as "no overrides" and logged, never
  thrown.

## 9. UI

- Screen: `ui/src/commonMain/kotlin/app/aaps/ui/compose/alerts/AlarmSoundsScreen.kt` plus
  `AlarmSoundsViewModel` (`metroViewModel`, injects `Preferences`, `CustomAlarmSounds`,
  `UserAlarmSoundFiles`, `AlarmSoundPlayer`).
- Picker: `@Composable expect fun AlarmSoundFilePickerHost(onPicked: (String?) -> Unit, content: ...)`
  in the `ui` module; the Android actual uses
  `rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument())` (the same pattern as
  `BluetoothPermissionsHost`); the iOS and jvm actuals are no-ops that render a note.
- Entry: `UiIntentKey.AlarmSounds` with `composeScreen` (the `IntentPreferenceKey.withCompose`
  pattern) and one item in `BuiltInSearchables.alerts`.
- Strings: English only, in `ui/src/androidMain/res/values/strings.xml` (`UiStrings`); theme values,
  `stringResource()`, no Android attrs.

## 10. Upstream compatibility

| File | Ours | #5446 | Conflict |
|---|---|---|---|
| `core/interfaces/.../AlarmSound.kt` | untouched | extends enum | none |
| `core/ui/.../AlarmSoundResources.kt` | untouched | extends `when` | none |
| `AlarmNotificationManager.kt` | untouched | channels, display names | none |
| `AlarmSoundPlayerImpl.kt` | file data source | untouched | none |
| `AapsNotification.kt` | +1 field | untouched | none |
| `SystemNotificationPlatform.kt` | +1 parameter | untouched | none |
| `AlarmSoundPlayer.kt` | +1 parameter | untouched | none |
| `CommonNotificationManager.kt` | resolve + 1 ctor dep | untouched | none |
| `AndroidSystemNotificationPlatform.kt` | forwards parameter | channels, `alarmAction` | small, different hunks |
| `BuiltInSearchables.kt` | +1 item | CGM sub-screen | small, adjacent |
| `LocalAlertUtilsImpl.kt` | untouched | adds CGM alarms | none |
| `Prefs.kt`, `PrefsFormatCodec.kt`, `ImportExportPrefsImpl.kt`, `PreferenceImportApplier.kt` | optional `files` field | not in #5446 | none |
| new files (`CustomAlarmSounds*`, store, screen, key) | all | — | none |

After #5446 lands, a CGM alarm has two places to choose a sound. Rule: **our file wins over their
key**, and our row says so. If the double UI becomes confusing, add `"custom"` to their
`cgmAlarmSoundEntries` (in `core/keys/.../StringKey.kt`) and drop the CGM rows from our screen's list
(the `NotificationCategory.CGM` filter) — one edit in one file. Our stored mapping is keyed by
`NotificationId`, so it needs no CGM-specific change for that merge.

## 11. Failure behaviour

| Situation | Behaviour |
|---|---|
| File deleted / missing at alarm time | play `sound`, log at error |
| File corrupt / codec unsupported | `MediaPlayer` onError → fall back to `sound`, log |
| Settings imported with foreign names | built-in sound plays, UI shows "file missing" |
| Alarm posted with `sound = null` | no override is applied, it stays silent |
| Two alarms at once | sound ownership unchanged; each carries its own `customSound` |
| iOS / desktop | play `sound`, custom ignored |
| `alarm_custom_sounds` unparsable | treated as empty, logged once |

## 12. Open questions

1. iOS in v1, or phase 2? (draft: phase 2)
2. "No sound" for non-CGM alarms — ours to add, or leave to #5446?
3. ~~Export the audio files in the settings archive?~~ **Decided: yes, in v1 (D9).**
4. Full-screen alarms (bolus error, automation) — v1 or phase 2?
