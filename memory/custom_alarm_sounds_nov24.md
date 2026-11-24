# Custom alarm sounds (Nov 23-24, 2026)

Shipped on production `4.0-apex-integration`: a user audio file per alarm, plus a per-automation
sound for the "Notification" action. Upstream PR #5446 (Libre 3) adds a *fixed* Trio sound library
for CGM alarms; it does not conflict and our file choice wins over its per-alarm key.

## What exists
- **Mapping**: `StringKey.AlarmCustomSounds` (`alarm_custom_sounds`, JSON `{"PUMP_ERROR":"<uuid>.m4a"}`),
  `CustomAlarmSounds` interface + `CustomAlarmSoundsImpl` (`implementation/.../alerts`).
- **Files**: `filesDir/alarm_sounds/<uuid>.<ext>`, `AndroidUserAlarmSoundFiles` (SAF import, 8 MB and
  60 s limits, extension allow-list, path-traversal guard, `exportFiles`/`restoreFromBackup`);
  iOS/jvm stubs return `NotSupported`.
- **Resolve point**: `CommonNotificationManager.postInternal` attaches `customSound` only when
  `sound != null`; explicit choice goes through `NotificationManager.postWithCustomSound`
  (default body ignores it, so old implementations are untouched).
- **Player**: `AlarmSoundPlaybackSource` chooses file vs `R.raw`; missing file, bad file and async
  MediaPlayer error all fall back to the built-in sound. `AlarmSoundPlayerImpl.isSounding()` lets a
  preview refuse to preempt a live alarm.
- **UI**: Settings → Alerts → Alarm sounds (`ui/.../compose/alerts`), rows = URGENT
  `NotificationId`s grouped by category, Choose/Reset/Test. Picker lives in
  `core/ui/.../compose/alerts/AlarmSoundFilePicker.kt` (expect/actual, Android only).
- **Backup**: `Prefs.files` (name → base64) written by `PrefsFormatCodec` as top-level
  `alarmSounds`; HMAC-authenticated, not encrypted; skipped when integrity status is ERROR.
  8 MB per file / 8 MB total, same as import.
- **Automation**: `ActionNotification.sound` = `""` | `"alarm"` | file name, `soundLabel` = original
  name, JSON fields `sound`/`soundLabel` (old rules load as `""`). Editor has explicit chips,
  Play/Stop preview, missing-file indicator, import error text. A chosen sound posts
  `AUTOMATION_MESSAGE` as URGENT with `AlarmSound.ALARM` + `customSound`.

## Builds / commits
- Feature branch `feature/alerts/custom-alarm-sounds` (worktree `../AndroidAPS-alarm-sounds`).
- Merges into prod: `580b62cc63` (sounds), `dc1361b402` (automation), `21e4788d3a` (preview+diagnostics).
- APK: `~/Downloads/AndroidAPS-custom-alarm-sounds-21e4788d-full-release.apk` (148 MB, built via
  `./build-release.sh`; `:app` refuses builds with uncommitted changes, so commit first).

## Diagnostics added (look for these in logs)
- `Notification posted: [AUTOMATION_MESSAGE] ... customSound=<file>` — what the action passed.
- `AlarmSoundPlayer: source=custom:<file>` / `source=builtin:<res>` — what actually played.
- `AlarmSoundPlayer: custom alarm sound <file> is missing, using the built-in sound`.
- `Alarm sound <name> was rejected: <REASON>` / `has no supported audio extension`.

## Known gaps / follow-ups
- Apex posts several URGENT alarms **without** `sound` (`ApexService.kt`: PUMP_UNREACHABLE ~:189,
  PUMP_ERROR ~:1244/1619/1994) — silent on purpose? Custom sounds cannot apply until a `sound` is
  passed there. Same class of issue for permission posts.
- Full-screen `UiInteraction.runAlarm` path (bolus error, automation "Alarm" action) still uses a
  fixed `AlarmSound`; phase 2.
- iOS/desktop: picker hidden, built-in sound used; `isSounding()` implemented on both players.
- Backup audio is HMAC-checked but not encrypted (documented trade-off in the design doc).
- Flaky UI tests under full suite: `OverviewSizeSweepTest`, `OverviewScreenVariantsTest` (timeouts);
  pass in isolation. Pre-existing `ContributedPluginsTest` order-key 560 failure seen on 2026-11-23.

## Docs
- `docs/superpowers/specs/2026-11-23-custom-alarm-sounds-design.md`
- `docs/superpowers/plans/2026-11-23-custom-alarm-sounds.md`
