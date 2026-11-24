# AndroidAPS Project Memory

## Workflow Preferences
- [Analyze logs with haiku](log_analysis_use_haiku.md) — always dispatch a haiku subagent to analyze AndroidAPS log files (standing preference, June 8 2026)
- [Copy APK to Downloads](feedback_copy_apk_downloads.md) — after every release build, copy APK to ~/Downloads/ (overrides old "do not copy" rule, June 8 2026)

## Custom Alarm Sounds (Nov 23-24, 2026)
- [**✅ Custom user alarm sounds shipped**](custom_alarm_sounds_nov24.md) — per-alarm user audio file (Settings → Alerts → Alarm sounds), files in `filesDir/alarm_sounds`, resolved in `CommonNotificationManager`, included in the settings backup (`alarmSounds`, base64, HMAC); automation "Notification" action has its own sound with chips + Play/Stop and `postWithCustomSound`. Merged `580b62cc63`/`dc1361b402`/`21e4788d3a`; APK `~/Downloads/AndroidAPS-custom-alarm-sounds-21e4788d-full-release.apk`. Known: Apex posts some URGENT alarms with `sound = null`, so a custom sound cannot apply there yet; full-screen `runAlarm` path is phase 2.

## Bolus Bugs (June 8, 2026)
- [**🐞 Apex inProgressBolus stuck**](bug_apex_inprogressbolus_stuck.md) — Wizard bolus refused forever ("Bolus already in progress"), orphan carb entry, hung progress dialog; `inProgressBolus` flag leaks and has no watchdog; clears only via pump-history match or zero-delivery; found via log 1780697392067

## Flax → AutoISF Integration (June 9, 2026)
- [**Flax/AutoISF plan (not yet implemented)**](flax_autoisf_plan.md) — PID concepts from Blueberry app RE → AutoISF 3.2; 4 tasks: deadband, post-hypo limit, forecast blending, persistent I-term; ⚠️ DoubleKey/BooleanKey now require titleResId; plan at `docs/superpowers/plans/2026-06-09-flax-autoisf-integration.md`

## Apex Bolus Speed + BLE Connection Fixes (May 22-23, 2026)
- [**✅ BLE Status 147 Auto-Recovery (May 23)**](apex_bt_status147_fix_may23.md) — Pump fails with endless "Disconnected (status=147)" loop when BT address stale/wrong. Fix: auto-clear stored BT address on status 147, forces rediscovery. Applied: beta-3.4.2.2-apex (dca050f1c6), 4.0-apex-integration (bf65aefc54). APK installed on device.
- [**Apex Bolus Speed Fix (May 22)**](apex_bolus_speed_fix_may22.md) — ✅ Root cause of false "special mode" alarms found (Low speed timeout too short); BolusSpeed setting added to both branches; timeout formula fixed; inProgressBolus guard added; production APK 3.4.2.2 installed
- [**⚠️ 4.0 DB Migration Crash**](bug_4_0_db_migration_autoisf.md) — 4.0-apex-integration crashes on launch: `autoIsfValues` table not created by migration; DATABASE_VERSION=34 but entity exists; fix: bump to 35 + write migration
- [**Period-Calendar Compose Fix (May 22)**](period_calendar_compose_fix.md) — Module needs `alias(libs.plugins.compose.compiler)` + `buildFeatures { compose=true }` + BOM/ui/foundation/material3 deps; removed `@Preview` functions and `LocalHapticFeedback` (inline issue)

## AutoISF Graphs (May 22, 2026)
- [AutoISF Graphs Infrastructure (May 22)](autoisf_graphs_infrastructure_may22.md) — Database + persistence layer complete; migration31to32 creates autoIsfValues table; ⚠️ migration SQL validation issue found on device; next: OverviewDataCache flows + Compose UI

## Localization & UI (May 21, 2026)
- [Russian Translations & Apex Settings (May 21)](translation_and_settings_may21.md) — ✅ Complete Russian i18n (AutomationState, Period-Calendar, Apex-CN, DynamicCR, Wizard); Added settings button to Apex pump overview UI

## Apex-CN Driver Integration (May 17, 2026)
- [Real BLE UUIDs](apex_cn_uuid_extraction.md) — extracted from xindanna APK decompilation: Service 0000ffe0, RX 0000ffe4, TX 0000ffe9; implemented in ApexCnBluetooth.kt
- [Compilation Status](apex_cn_compilation_status.md) — ✅ apex-cn module successfully compiles on 4.0-apex-integration; all Pump interface methods implemented; ready for device testing

## Branch Context
- [**4.0-apex-integration: AutoISF 3.2 COMPLETE (May 21)**](autoisf32_4point0_complete.md) — ✅ **FULL BUILD SUCCESS**: AutoISF 3.2 fully ported (DynamicCR + GlucoseStatus + DetermineBasal); Period-Calendar working; Hilt DI complete; 186 MB debug APK; pump:apex (1140) + apex-cn (1150) both integrated; 54+ modules
- [**Branch Strategy (May 17)**](branch_strategy_may17.md) — beta-3.4.2.2-apex is PRODUCTION (complete, stable); 4.0-apex-integration is DEV (now with pump:apex working); NEVER add apex-cn to production branch
- **Production branch**: `beta-3.4.2.2-apex` (версия `3.4.2.2`, содержит AutoISF 3.2, complete plugin ecosystem)
- **Dev branch**: `4.0-apex-integration` (версия 4.0, ✅ pump:apex fully working, 54 modules; apex-cn commented for future)
- `beta-3.4.0.0-with-apex` — предыдущая ветка (версия `3.4.0.0`), больше не активна
- `beta-apex-with-fixes` — отдельная ветка на базе `beta-apex` с backport-фиксами (версия `3.3.2.0`)
- `beta-apex` worktree: `/tmp/beta-apex-build` (версия `3.3.2.0`, содержит DynamicISF)
- **`beta-apex-dev`** (version 4.0) — nightscout/dev branch with Apex + AutoISF 3.2; worktree at `/tmp/beta-apex-dev-build`

## Build & Signing
- [**⚠️ ALWAYS Use build-release.sh (May 20)**](build_signing_always_use_script.md) — NEVER use `./gradlew :app:assembleFullRelease` directly — gradle doesn't apply `-Pandroid.injected.signing.*` params correctly → unsigned APK → `INSTALL_PARSE_FAILED_NO_CERTIFICATES`. ALWAYS use `bash build-release.sh` for proper signing
- [**APK Build Command with Signing (May 19)**](build_command_with_signing.md) — ⚠️ CRITICAL: Always use correct keystore signing (`./build-release.sh` or explicit `-Pandroid.injected.signing.*` params), otherwise "invalid package signature" error; keystore: 123.jks, alias: key0, both passwords: 123456
- [**BLE Notification Timeout Analysis (May 19)**](ble_timeout_analysis.md) — 2000ms delay in ApexBluetooth.kt:onDescriptorWrite() is NECESSARY for FW 4.11 compatibility; evolved from 10ms → 1000ms → 2000ms; reducing below 1000ms causes Version command timeout; cannot reduce further without protocol-level changes

## Coordination & Multi-Agent Rules
- [AGENTS.md](../../../AGENTS.md) — Hot zones, safe zones, branch protocol, PR workflow, conflict resolution для Claude Code + opencode параллельной работы

## Key API Differences (beta-3.4.0.0 vs beta-apex)
- `Preferences` is at `app.aaps.core.keys.interfaces.Preferences` (beta-3.4.0.0) vs `app.aaps.core.keys.Preferences` (beta-apex)
- `BooleanPreferenceKey`, `DoublePreferenceKey`, `StringPreferenceKey` are in `app.aaps.core.keys.interfaces.*` (beta-3.4.0.0)
- `Pump` interface: uses `val lastDataTime: Long`, `val lastBolusTime: Long?`, `val lastBolusAmount: Double?`, `val batteryLevel: Int?`, `fun pumpSpecificShortStatus()`, `fun updateExtendedJsonStatus()`
- `pump:common` module (beta-3.4.0.0) was renamed to `pump:pump-common` in beta-apex

## Apex Pump Integration Points
- Module: `pump/apex/` (all new files)
- `settings.gradle`: `include ':pump:apex'`
- `app/build.gradle.kts`: `implementation(project(":pump:apex"))`
- `AppComponent.kt`: `ApexModule::class`
- `PluginsListModule.kt`: `bindApexPumpPlugin` at `@IntKey(171)`
- Core data: `PumpType.APEX_TRUCARE_III`, `ManufacturerType.Apex`, `DoseStepSize.Apex`, `PumpCapability.ApexCapabilities`
- Notifications: `PUMP_IS_LOCKED = 95`, `APEX_SERVICE_MSG = 96`
- `Pump.kt` interface: added `fun isConnectionPersistent(): Boolean = false`
- `QueueWorker.kt`: wrapped timeout/disconnect logic with `if (!pump.isConnectionPersistent())`

## Recent Sessions & Features
- [Version Command Timeout Debugging (May 15, 2026)](session_version_timeout_debugging.md) — Enhanced logging to debug FW 4.11 timeout on Version command, APK built and installed
- [Connection Logging & Pump Switching (May 15, 2026)](session_connection_logging.md) — Added serial-number logging, built APK, app launch issue encountered
- [Protocol Verification Complete (May 14-15, 2026)](session_proto_verification_complete.md) — **VERIFIED:** SyncDateTime, RequestHeartbeat, AudioBolus fields, BLE Services/Characteristics. **BLOCKER:** Connection hang with FW 1.1 needs investigation.
- [SyncDateTime & RequestHeartbeat testing (May 14-15, 2026)](session_sync_heartbeat_testing.md) — removed FW 1.1 skip-logic, verified payloads, audio bolus positions
- [DynamicCR merge + automation fixes (May 8-9, 2026)](session_dynamiccr_merge.md) — merged feature/full-dynamic-cr, fixed 3.4.2.2 profile update bugs, added Russian translations, fixed ActionSetAutomationState crash

## GI (Glycemic Index) Feature - Complete! (May 19-20, 2026)
- [**Phase 3 GI UI Complete (May 20)**](phase3_gi_ui_complete.md) — ✅ WizardDialog UI with Fast/Normal/Slow buttons; GI encodes to notes `[gi:XX]`; full flow from FoodFragment selection to absorption time calculation works end-to-end
- [**Phase 2 GI Complete ✅ (May 19)**](phase2_gi_complete.md) — GlycemicIndexCalculator + MealData enrichment verified on real device; AIMI runs without GI-related errors

## Documentation & Guides
- [Dynamic Carb Ratio (DynamicCR) User Guide](dynamiccr_guide.md) — полная инструкция по использованию, настройке и оптимизации DynamicCR
- [**AutoISF + FCL Understanding (May 21)**](autoisf_fcl_understanding.md) — Comprehensive Russian guide: AutoISF algorithm (ISF adaptation every 5min), meal detection from glucose curve, FCL synergy (no-input methodology), 18 parameters, Emulator workflow

## Active Testing (May 15, 2026)
- **Pump Switching Test:** Two pumps - 32310158 (proto 4.11) and 31310010 (proto 4.12)
- **Connection Hang Issue:** Previous session had hang on reconnect - debugging with enhanced logging
- [Testing Guide](testing_pump_switching.md) — Enhanced logging by serial number to trace connection hangs

## Pending Investigation
- ~~**Отправка логов на email не работает**~~ — исправлено: мёрж 3.4.2.2 потерял `val recipient = preferences.get(StringKey.MaintenanceEmail)` в `MaintenancePlugin.sendLogs()` → добавлено обратно
- ~~**[Connection hang on pump switching](testing_pump_switching.md)**~~ — **RESOLVED:** Увеличение BLE задержки 1000ms → 2000ms в onDescriptorWrite() полностью решило проблему. FW 4.11 помпы теперь подключаются за 125ms. [Technical details](apex_ble_delay_fix.md)
- [**Serial number change requires AAPS restart**](bug_serial_number_cache.md) — когда пользователь меняет SerialNumber в UI, AAPS не применяет изменение пока не перезагрузится

## Bug Fixes Applied
1. **BLE reconnect on system disconnect** (`ApexService.kt`): Added `EventBTChange.DISCONNECT` subscription in `onCreate()`. When Android kills BLE at system level without GATT callback, forces `apexBluetooth.disconnect()` + `onDisconnect()` to start reconnect loop. Pattern from DanaR driver.
2. **BolusEntry invalid datetime** (`BolusEntry.kt`, `ApexService.kt`): Empty ring buffer slots (all dose fields = 0) have zero datetime (year 2000 < threshold 2010). Fixed: `validate()` returns `"empty_slot"` for zero-dose entries; `onPumpCommand()` silently skips `"empty_slot"` without error log or notification.
3. **WizardActivity wear build** (`WizardActivity.kt`): `ActionWizardPreCheck` gained `delay` param; added `delay=0`.
4. **Basal profile switching infinite loop** (`ApexService.kt`, `ApexPump.kt`, `ApexPumpPlugin.kt`): `onSettingsChanged()` sent `UpdateUsedBasalProfile` every heartbeat; `isThisProfileSet()` returned false after write due to stale pump data → infinite loop. Fixed: `pendingBasalPatternIndex` debounce (don't re-send while pump confirms); `lastWrittenProfile` cache in `ApexPump` (trust successful write, skip BLE re-read).
5. **Temp ProfileSwitch expiry not writing back to pump** (`ApexPumpPlugin.kt`): When timed ProfileSwitch expires, AAPS doesn't fire `EventProfileSwitchChanged`. Apex pump keeps delivering at modified rate (e.g. 110%). Fixed: subscribe to `EventApexPumpDataChanged` (every heartbeat); compare `profileFunction.getProfile()` rates vs `pump.lastWrittenProfile`; if differ → fire `EventProfileSwitchChanged()`. Requires `ProfileFunction` injection in constructor.
6. **onConnect() hang after fast reconnect** (`ApexService.kt`): `requestHeartbeat()` timeout in `onConnect()` → calls `disconnect(isReconnect=true)` → blocked by 15s guard "Last disconnect was not long ago" (was 11s ago) → system stuck: `connectionStatus=CONNECTED`, `pump.isInitialized=false`, `connectionFinished=false`, `ensureConnected()` loops forever. Fixed: `disconnect(isReconnect, force=false)` parameter; all `disconnect(true)` in `onConnect()` → `disconnect(isReconnect=true, force=true)`.
8. **DynamicISF "Недостаточно данных TDD" при наличии TDD** (`DynamicISF.kt`): `isUsable()` содержала инвертированную логику — возвращала `false` когда TDD-данные ЕСТЬ. Исправлено: `!nonTdd && !tddPartsCalculated() && !tddQuickCalculated()` (было без отрицаний у методов).
7. **Duplicate bolus in therapy history** (`ApexService.kt`): Concurrent getBoluses+getStatus calls caused "incorrect object type" BolusEntry to still be processed by `processObject`. The pump returns the same bolus with ±1s timestamp variation across reads, causing `syncBolusWithPumpId` to get different pumpIds (e.g. 1772612999000 vs 1772612998000) and not find the existing DB record → creates duplicate. **Fix**: normalize pumpId to 2-second resolution: `pumpId = (entry.dateTime.millis / 2000) * 2000` in both `syncBolusWithTempId` and `syncBolusWithPumpId` calls in `onBolusEntry()`.
9. [**Basal profile update returns "Invalid"**](bug_profile_update_invalid.md) (`ApexPumpPlugin.kt`): UpdateUsedBasalProfile(7) was rejected by pump due to (1) rapid successive profile sync attempts on every heartbeat without debouncing, and (2) trying to activate profile before uploading its data. Fixed: added 5-second debounce to `checkProfileAfterHeartbeat()`, and reversed operation order to upload data first, then activate.
10. **ActionSetAutomationState DI binding missing** (`AutomationModule.kt`): App crashed when clicking "+" to add new automation action. Root cause: `ActionSetAutomationState` lacked `@ContributesAndroidInjector` binding → Dagger could not inject dependencies during instantiation in `ChooseActionDialog.onViewCreated()`. Fixed: added import + binding method `actionSetAutomationStateInjector()`. Commit d684571d77.

## GI (Glycemic Index) Support - Phase 2 (May 19, 2026)
- [**Phase 2 GI Complete ✅**](phase2_gi_complete.md) — GlycemicIndexCalculator + MealData enrichment verified on real device; AIMI runs without GI-related errors; commits `8f1bd6f1bb` + `d7506559e0`

## AIMI Algorithm Issues (May 19, 2026)
- [**Session Summary (May 19)**](session_may19_aimi2_deltas_complete.md) — ✅ **COMPLETE**: Full AIMI2 deltas fix verified on device; circular dependency resolved; GlucoseStatusCalculatorAimi integrated; debug APK working; release APK built (device adb restriction prevents install)
- [**✅ FIXED: Glucose Deltas (May 19)**](aimi2_deltas_fix.md) — Circular dependency from getGlucoseStatusData() calling glucoseStatusProvider. Fix: use GlucoseStatusCalculatorAimi directly with autosens BG readings. Deltas display correctly: Δ: -0.2, Δ15: -0.0, Δ40: -0.0. Commit ec7ea83f99.
- [**✅ FIXED: Circular Dependency Crash (May 19)**](aimi_circular_dependency_fix.md) — specialEnableCondition() called profileFunction.getProfile() which threw "No APS selected" during plugin init. Fix: removed profile check from specialEnableCondition(). Commit 5587cc41ac.

## AIMI2 Advanced Insulin Algorithm (May 18, 2026)
- [**WCycle Hybrid Learning (May 18)**](wcycle_implementation_may18.md) — ✅ **COMPLETE BACKEND**: Preference gates (Learn ON/OFF, Apply ON/OFF, proposal dismissal); critical bug fix (was learning zero error); ISF multiplier application (phase × factor); proposal detection when all phases confident; UI deferred to Qwen
- [**Activity Settings Toggle (May 18)**](activity_settings_toggle.md) — ✅ **COMPLETE**: Activity as preferences toggle (enable/disable + ISF multiplier slider); no Google Fit needed; users control ISF adjustment manually; future-proof for when real activity provider added; 2 preference keys + ActivityManager update
- [**Activity Generic Provider (May 18)**](activity_generic_provider.md) — ✅ **COMPLETE**: ActivityContextProvider interface allows any APS algorithm (DynamicISF, AutoISF, Oref1) to inject activity context; non-invasive pattern; full integration guides with 3 examples; module compiles
- [**Phase 2-6: Qwen + Claude implementations (May 18)**](aimi2_phase2_6_status.md) — ✅ **IN PROGRESS**: 5 components implemented by Qwen (PkPdCore, KalmanFilter, GlucoseStatusCalculator, MpcController, ControlBarrier); DetermineBasalAIMI2 skeleton by Claude; parallel work model active; 4 remaining components pending

## Apex-CN Driver (Chinese Apex pump support)
- [**4.0-apex-integration: Ready for Testing (May 18)**](apex_4_0_integration_status.md) — ✅ **COMPLETE**: AutomationState plugin integrated; apex-cn driver compiled; v4.0.0.0 APK built (aaps-4.0.0.0-custom-260518-0948.apk); clean build successful
- [**🚨 CRITICAL: AutomationState Missing from AutoISF 3.2 (May 17)**](autoisf32_missing_automation_state.md) — **BLOCKER FOUND**: AutomationStateInterface completely absent in 4.0; Sleep mode detection + activity-based wake logic won't work; feature/apex-cn-with-autoisf3.2 is INCOMPLETE; requires porting plugins/automation-state from beta-3.4.2.2-apex
- [**AutoISF 3.2 + Apex-CN Merge (May 17)**](autoisf32_apexcn_merge.md) — ✅ COMPLETE (but incomplete without AutomationState): Both apex-cn and AutoISF 3.2 successfully merged in `feature/apex-cn-with-autoisf3.2`; 29 Kotlin files in apex-cn module; DynamicCR calculator ported with 18 tests; plugins:aps compiles without errors
- [**Plugin Migration Gap Analysis (May 17)**](plugin_migration_gap_analysis.md) — Critical findings: plugins/insulin and plugins/automation-state NOT ported to 4.0 (architectural refactor); insulin bindings commented out; automation-state is CRITICAL for AutoISF 3.2 Sleep mode
- **[Apex-CN Build Status (May 17, 2026)](apex_cn_build_status.md)** — ✅ Module compiles successfully on 4.0-apex-integration; all code implemented; never tested on real device
- **[Apex-CN Implementation Status (May 17, 2026)](apex_cn_implementation_status.md)** — **COMPLETE на 4.0-apex-integration**: Protocol, BLE, DI, Compose UI all implemented
- [**Insulin Architecture Refactor (4.0)**](insulin_architecture_refactor.md) — Why old insulin plugins don't exist on 4.0: commit 5960e064b3 replaced plugins/insulin with core/implementation/InsulinImpl.kt

## Dev Branch Migration (4.0)
- **[Path A Status (May 15)](dev40_path_a_status.md)** — **IN PROGRESS**: Clean 4.0 integration; Apex code requires API adaptation (57 compilation errors); DynamicCR added; Period Calendar added; estimated 8-12 hours to working version
- **[Comprehensive Strategy (May 15)](dev40_strategy_comprehensive.md)** — Architecture analysis, Path A vs Path B comparison, why aggressive migration hits cascading issues
- [Migration Report (May 15, 2026)](dev40_migration_report_may15.md) — what was attempted, architectural mismatches discovered, build blocker analysis
- [Migration Progress (Archive - May 6)](project_dev_migration.md) — initial status before aggressive fixes

## Protocol Reverse Engineering
- [**⚠️ Apex vs Apex-CN Comparison (May 18)**](apex_protocols_comparison.md) — 🎯 **КРИТИЧЕСКИ ВАЖНО**: Два НЕСОВМЕСТИМЫХ протокола! Estructura разница (Type/Length vs SOP/Opcode), CommandId vs Opcode, AuthBlock vs Seq, Request-Response моделі
- [Apex-CN Protocol Complete](apex_cn_protocol_complete.md) — Полное описание на основе реализации: packet format (CnPacket), команды (0x06, 0x35, 0x4F, 0x54) и ответы (0x86, 0x8F, 0x94, 0xB5), примеры hex, seq matching
- [Apex Protocol RE Status](project_proto_reverse.md) — US Apex (оригинальный): Type/Length header, CommandId 0xA1/0xA3/0xA5, ValueId для команд, AuthBlock

## Keystore
- `123.jks` at `/Users/jetcat/Downloads/123.jks` (alias: `key0`, password: `123456`) — used for release builds for testers

## Build & Deploy
- [Release build command](build_command.md) — `./gradlew :app:assembleFullRelease` with signing parameters
- **AAPSClient / Wear** — только по явной просьбе пользователя
- Build all 3: `./gradlew :app:assembleFullRelease :wear:assembleFullRelease :app:assembleAapsclientRelease ...`
- Output: `app/build/outputs/apk/full/release/`, `wear/build/outputs/apk/full/release/`, `app/build/outputs/apk/aapsclient/release/`
- Install (update, same key): `adb push <apk> /data/local/tmp/aaps.apk` → `settings put global package_verifier_enable 0` → `pm install -r -i com.android.vending /data/local/tmp/aaps.apk` — **NO uninstall**, data preserved
- Install (key change / fresh): uninstall first → then same steps above — wipes all user data incl. profiles
- **KSP error** (e.g. `ActivitiesModule_ContributesHistoryBrowseActivity could not be resolved`): ALWAYS run `./gradlew clean` first, then do a full clean build
- APK filename format: `aaps-<version>-custom-<yyMMdd-HHmm>.apk` (includes date + time HH-mm)
- Copy APK to ~/Downloads/ after every release build
