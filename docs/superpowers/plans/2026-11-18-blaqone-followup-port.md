# blaqone follow-up port (Nov 17 batch) Implementation Plan

> **For agentic workers:** follow this plan task-by-task, in order. Steps use checkbox (`- [ ]`)
> syntax for tracking. Every commit uses an explicit pathspec. Do not skip verifications.

**Goal:** port the blaqone/AAPS-autoISF commits that landed after the phase-2 port (Nov 15-17)
onto prod `4.0-apex-integration`, plus German and Russian translations for all fork-only strings.

**Architecture:** 4 small UI features ported commit-by-commit from blaqone (duraIsf graph color,
AutoISF chip restyle, SMB-state triangle in the loop chip, running basal rate in the TBR chip),
then two strings-only commits (DE, RU). All UI/data plumbing follows the fork's existing
phase-1/phase-2 patterns (AutoIsfFactors → RT → MainViewModel → chips).

**Tech Stack:** Kotlin, Kotlin Multiplatform modules (:ui, :core:ui, :core:interfaces,
:plugins:aps), JetPack Compose, Gradle (JDK 17 for the 4.0 line).

Reference repo: `/Users/jetcat/Projects/Dia/AAPS-autoISF`, branch `origin/aaps4-autoisf`,
tip `592410f984`. Our port baseline: blaqone `570c2cc1a9` (fetched 2026-11-13). Fork base:
`4.0-apex-integration` tip `37eccee226`.

---

## Ground rules (READ FIRST)

- **Worktree:** work in `/Users/jetcat/Projects/Dia/AndroidAPS-merge8` (already checked out on
  `4.0-apex-integration`). The working tree is DIRTY with the user's unrelated WIP.
  **Never** `git add -A`, never `git commit -a`, never `git stash` — stage only the files a step
  names, with an explicit pathspec.
- **Off-limits dirty files** (user's uncommitted work — do not modify, do not stage):
  `database/impl/.../TableNames.kt`, `plugins/aps/.../OpenAPSSMBPlugin.kt`,
  `plugins/aps/.../OpenAPSAutoISFPluginTest.kt`, `plugins/aps/.../OpenAPSSMBPluginTest.kt`,
  `plugins/smoothing/.../NoiseAdaptiveKalmanSmoothing*.kt`, `pump/equil/...`,
  `pump/lumipod/...`. None of the tasks below touch them. If an edit seems to require one, STOP
  and report.
- **No attribution lines** in commit messages (user's global setting).
- **Verify the base before starting:** `git log -1 --format='%h %s' 4.0-apex-integration`
  must show `37eccee226` (or the user's newer tip — if moved, confirm with the user).
- **Gradle:** run from the repo root. JDK 17 (`export JAVA_HOME=$(/usr/libexec/java_home -v 17)`).
  Single-module builds: add `--configure-on-demand`. If a KSP task fails with a flaky-worker
  error, retry once with `--max-workers=1`.
- **Reference diffs:** read each blaqone commit with
  `git -C /Users/jetcat/Projects/Dia/AAPS-autoISF show <sha>` if a step's context is unclear.
- **Out of scope (do NOT port):** BG-age display base feature (blaqone `a4160cf4be` +
  `9561b4c7d0` — we lack the base), side branch `fix/autoisf-autosens-cleanup`, pushing to
  origin, release APK build. The user requests those separately.
- Line numbers below are valid at base `37eccee226`; after each commit they shift — locate edits
  by the quoted anchor text, not by stale numbers.

---

### Task 1: duraIsf graph line blue

blaqone `b0605570e9` (mint→cyan) + `6fdb9413d0` (cyan→blue) — squashed into one commit, final
state blue. One file, one line.

- [ ] **Step 1: Edit the color**

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/graphs/SecondaryGraphCompose.kt`,
in `rememberSeriesColors()`, AutoISF fork colors block (at base line ~961):

```kotlin
// BEFORE:
            duraIsf = Color(0xFF00FA9A),
// AFTER:
            // AutoISF fork (issue #4): blue. The mint green it had looked the same as the acISF green, and cyan
            // was pale on the light theme. No other line of this graph is blue (the blue IOB is in another graph).
            duraIsf = Color(0xFF448AFF),
```

- [ ] **Step 2: Verify**

```bash
./gradlew :ui:testAndroidHostTest --configure-on-demand
```
Expected: BUILD SUCCESSFUL (whole battery — this module's tests run fast enough).

- [ ] **Step 3: Commit**

```bash
git add ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/graphs/SecondaryGraphCompose.kt
git commit -m 'feat(graphs): duraIsf line blue - mint green matched acISF green (blaqone b0605570e9+6fdb9413d0)'
```

---

### Task 2: AutoISF chip restyle (blaqone 6982bd9ce1 + 4def14aa75)

Restyles the AutoISF overview chip (no title, version line under the values), hides the COB chip
at 0 g, names AutoISF in the sensitivity row, makes settings bottom sheets scroll themselves.

- [ ] **Step 1: PreferenceSheetContent becomes scrollable**

File: `core/ui/src/commonMain/kotlin/app/aaps/core/ui/compose/preference/PreferenceSheetContent.kt`

Add imports (alphabetical position):
```kotlin
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.aaps.core.ui.compose.consumeOverscroll
```

Change the signature and the root Column (anchor: `fun PreferenceSheetContent(` at ~:25,
`Column(modifier) {` at ~:33):
```kotlin
fun PreferenceSheetContent(
    settingsDef: PreferenceSubScreenDef,
    modifier: Modifier = Modifier,
    /**
     * True: the sheet scrolls itself, so its last rows stay reachable in a short window (large font, landscape,
     * keyboard). False only where the caller already puts it in a scrolling column - a scroll inside a scroll
     * gets an endless height and Compose throws.
     */
    scrollable: Boolean = true
) {
```
```kotlin
        Column(if (scrollable) modifier.consumeOverscroll().verticalScroll(rememberScrollState()) else modifier) {
```
(`consumeOverscroll` already exists: `core/ui/src/commonMain/kotlin/app/aaps/core/ui/compose/Modifiers.kt:58`.)

- [ ] **Step 2: The two callers inside scrolling columns pass scrollable = false**

- `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewStatusSection.kt` (~:220):
```kotlin
        // This column scrolls already
        PreferenceSheetContent(settingsDef = settingsDef, scrollable = false)
```
- `ui/src/commonMain/kotlin/app/aaps/ui/compose/treatmentsSheet/TreatmentBottomSheet.kt` (~:314): same two lines.

- [ ] **Step 3: EN strings — footer with version**

File: `ui/src/androidMain/res/values/strings.xml`, in the `overview_autoisf_*` block (after
`overview_autoisf_pinned`, ~:393) insert:
```xml
    <string name="overview_autoisf_footer" comment="Under the open AutoISF chip. %1$s = AutoISF version, %2$d = how many values are pinned, %3$d = how many can be pinned. Example: AutoISF v3.2.1 · Pinned 3 of 4">AutoISF v%1$s · Pinned %2$d of %3$d</string>
```

- [ ] **Step 4: AutoIsfChip — drop the title, add the version footer**

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/AutoIsfChip.kt`

1. `AutoIsfFactorsUiState`: add a field after `apsPluginClassName`:
```kotlin
    /** AutoISF fork: the AutoISF version of the last loop run, for the line under the values. Empty when not known. */
    val version: String = ""
```
2. In the closed-chip header row: delete the whole `Text(text = stringResource(UiStrings.overview_autoisf_title), ...)` block (anchor ~:154) and replace the comment the row had — the name and version now live under the open values. Change the values row arrangement:
```kotlin
// BEFORE:
                Row(
                    horizontalArrangement = Arrangement.spacedBy(AapsSpacing.large, Alignment.End),
// AFTER:
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
```
3. On the pinned-value Text add `softWrap = false` (keeps a value from being cut):
```kotlin
                            maxLines = 1,
                            softWrap = false
```
4. The footer Text under the open chip (anchor: `text = stringResource(UiStrings.overview_autoisf_pinned, state.pinned.size, AUTOISF_MAX_PINNED)`, ~:203) becomes:
```kotlin
                    Text(
                        text = if (state.version.isNotEmpty())
                            stringResource(UiStrings.overview_autoisf_footer, state.version, state.pinned.size, AUTOISF_MAX_PINNED)
                        else stringResource(UiStrings.overview_autoisf_pinned, state.pinned.size, AUTOISF_MAX_PINNED),
```
(surrounding style/color/alignment parameters unchanged).

- [ ] **Step 5: ChipsUiState + ChipsViewModel — sensitivity row names AutoISF, chip learns the version**

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/ChipsUiState.kt` — `SensitivityUiState`, after `hasData` (~:34):
```kotlin
    /** AutoISF fork: AutoISF is the active APS, the row names it on the right. */
    val autoIsf: Boolean = false
```

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/ChipsViewModel.kt`:
1. Sensitivity mapping (~:146, after `hasData = data.hasData`):
```kotlin
            autoIsf = isAutoIsfActive()
```
(`isAutoIsfActive()` exists at ~:158.)
2. AutoISF chip state block (~:200-201, after `apsPluginClassName = ...`):
```kotlin
            version = loop.lastRun?.request?.oapsProfileAutoIsf?.autoISF_version.orEmpty()
```
(`loop` is injected at ~:45; `APSResult.oapsProfileAutoIsf` exists: `core/interfaces/.../aps/APSResult.kt:60`.)

- [ ] **Step 6: IobCobChips — no COB chip when there is nothing to show**

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/IobCobChips.kt`, first thing inside `IobCobChipsRow` (anchor `fun IobCobChipsRow(` ~:14, before the `SubcomposeLayout(`):
```kotlin
    // AutoISF fork: no carbs on board and none required - the COB chip would only say "0 g", so it is left out
    if (cobUiState.cobValue <= 0.0 && cobUiState.carbsReq <= 0) {
        IobChip(state = iobUiState, onClick = onIobChipClick, showIcon = true, modifier = modifier)
        return
    }
```
(check the IobChip call signature against the file's existing usage; keep parameter names consistent).

- [ ] **Step 7: SensitivityChip — AutoISF label on the right**

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/SensitivityChip.kt`
1. Row modifier (~:72):
```kotlin
// BEFORE:
            modifier = Modifier.padding(horizontal = AapsSpacing.medium, vertical = AapsSpacing.small)
// AFTER:
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AapsSpacing.medium, vertical = AapsSpacing.small)
```
2. Imports: add `androidx.compose.foundation.layout.fillMaxWidth` and `app.aaps.ui.UiStrings` (if not already imported).
3. At the end of that Row, after the last value Text:
```kotlin
            // AutoISF fork: the free room on the right names the algorithm that made this ISF
            if (state.autoIsf) {
                Text(
                    text = stringResource(UiStrings.overview_autoisf_title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ElementType.SENSITIVITY.color()
                )
            }
```

- [ ] **Step 8: Verify**

```bash
./gradlew :ui:testAndroidHostTest :core:ui:testAndroidHostTest --configure-on-demand
```
Expected: BUILD SUCCESSFUL. If `:core:ui:testAndroidHostTest` does not exist, compile instead:
`./gradlew :core:ui:compileFullDebugKotlin --configure-on-demand`.

- [ ] **Step 9: Commit**

```bash
git add core/ui/src/commonMain/kotlin/app/aaps/core/ui/compose/preference/PreferenceSheetContent.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewStatusSection.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/treatmentsSheet/TreatmentBottomSheet.kt \
  ui/src/androidMain/res/values/strings.xml \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/AutoIsfChip.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/ChipsUiState.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/ChipsViewModel.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/IobCobChips.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/SensitivityChip.kt
git commit -m 'feat(overview): AutoISF chip restyle, footer with version, no COB chip at 0 g (blaqone 6982bd9ce1+4def14aa75)'
```

---

### Task 3: SMB triangle in the loop chip (blaqone d3d717fade + 0e29c35125)

The running-mode chip's SMB triangle turns yellow while the last AutoISF loop run did not allow
SMBs (odd target, max IOB 0, IOB above iobTH, big delta). Final visual = yellow fill
(0e29c35125), not the intermediate hollow border.

- [ ] **Step 1: AutoIsfFactors carries the SMB decision**

File: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/AutoIsfFactors.kt`
```kotlin
// BEFORE:
    var finalIsf: Double? = null,
    var iobThEffective: Double? = null
) {
// AFTER:
    var finalIsf: Double? = null,
    var iobThEffective: Double? = null,
    /** AutoISF fork: whether this run allowed SMBs (null: not known), and if not, why - for the triangle in the loop chip. */
    var smbOn: Boolean? = null,
    var smbOffReason: String? = null
) {
```
and in `finiteOnly()`:
```kotlin
        iobThEffective = iobThEffective.finiteOrNull(),
        smbOn = smbOn,
        smbOffReason = smbOffReason
    )
```

- [ ] **Step 2: DetermineBasalAutoISF records the decision**

File: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt`

1. Class properties — insert before `fun enable_smb(...)` (anchor: the comment block ending
   `//else Math.round(value);`, ~:88):
```kotlin
    /** AutoISF fork: whether the last run allowed SMBs, and the reason when it did not. */
    var lastSmbOn: Boolean? = null
        private set
    var lastSmbOffReason: String? = null
        private set

```
2. In `determine_basal`, after the maxDelta guard that sets `enableSMB = false` (anchor:
   `consoleError.add("maxDelta ${convert_bg(maxDelta)} > ${100 * maxDeltaPercentage}% of BG ${convert_bg(bg)} - disabling SMB")` … its closing `}`, ~:944), insert before the
   `consoleError.add("BG projected to remain above ...")` line:
```kotlin
        // AutoISF fork: the SMB decision of this run, for the triangle in the loop chip of the overview
        lastSmbOn = enableSMB
        lastSmbOffReason = if (enableSMB) null else when (loop_wanted_smb) {
            "blocked" -> "SMB disabled: odd target or max IOB 0"
            "iobTH"   -> "SMB disabled: IOB above iobTH"
            else      -> consoleError.lastOrNull { it.contains("SMB", ignoreCase = true) && it.contains("disabl", ignoreCase = true) }
        }
```
(`loop_wanted_smb` values from our `loop_smb()`: "AAPS", "blocked", "iobTH", "fullLoop", "enforced" — matches.)

- [ ] **Step 3: Plugin copies it into the factors**

File: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt`,
in the `.also {` block (~:517), BEFORE `it.autoIsf = autoIsfFactors.finiteOnly()`:
```kotlin
        ).also {
            autoIsfFactors.smbOn = determineBasalAutoISF.lastSmbOn
            autoIsfFactors.smbOffReason = determineBasalAutoISF.lastSmbOffReason
            it.autoIsf = autoIsfFactors.finiteOnly()
```
(the injected APS plugin instance is `determineBasalAutoISF`, constructor param ~:112.)

- [ ] **Step 4: UI plumbing — smbBlocked through MainViewModel → chips**

1. `ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainUiState.kt`, after `smbEnabled` (~:51):
```kotlin
    /** AutoISF fork: SMB is on, but the last loop run did not allow it - the triangle is drawn hollow. */
    val smbBlocked: Boolean = false,
```
2. `ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainViewModel.kt`:
   - imports: add `app.aaps.core.interfaces.aps.RT` and `app.aaps.core.interfaces.utils.T` (fork does not import either yet; `Loop` and `DateUtil` are already there).
   - uiState mapping (~:273, after `smbEnabled = ev.smbEnabled,`):
     ```kotlin
            smbBlocked = ev.smbEnabled && smbBlockedNow(),
     ```
   - new private function right after that flow's block (before `init {`):
     ```kotlin
    /**
     * AutoISF fork: SMB is set on, but the last loop run did not allow it (odd target, max IOB 0, IOB above iobTH,
     * a low projected, a big delta). Only from a run of the last 15 minutes; other APS do not say it, then false.
     */
    private fun smbBlockedNow(): Boolean {
        val run = loop.lastRun ?: return false
        if (run.lastAPSRun < dateUtil.now() - T.mins(15).msecs()) return false
        return (run.request?.rawData() as? RT)?.autoIsf?.smbOn == false
    }
     ```
   - (`LastRun`: `request: APSResult?`, `lastAPSRun: Long` — `core/interfaces/.../aps/Loop.kt:23`.)
3. Forward the parameter (default `false`, so previews/other callers keep compiling), in order:
   - `ui/.../main/MainScreen.kt` (~:278): `smbBlocked = uiState.smbBlocked,` after `smbEnabled = uiState.smbEnabled,`
   - `ui/.../overview/OverviewScreen.kt`: signature `smbBlocked: Boolean = false,` after `smbEnabled: Boolean,`; forward `smbBlocked = smbBlocked,` at all three inner screen calls (Split/Stacked/Tablet)
   - `ui/.../overview/OverviewScreenSplit.kt`, `OverviewScreenStacked.kt`, `OverviewScreenTablet.kt`: signature after `smbEnabled: Boolean,`; forward to `OverviewChipsColumn(...)`
   - `ui/.../overview/OverviewChipsColumn.kt`: signature of both `OverviewChipsColumn` (~:38) and `NarrowChips` (~:105): `smbBlocked: Boolean = false,` after `smbEnabled`; forward into the `RunningModeChip(...)` call (~:130)

- [ ] **Step 5: RunningModeChip — yellow triangle (final state)**

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/RunningModeChip.kt`
1. Parameter after `smbEnabled: Boolean = false,` (~:74):
```kotlin
    /** AutoISF fork: SMB is on but the last loop run did not allow it - the triangle is drawn hollow. */
    smbBlocked: Boolean = false,
```
2. The triangle block (`if (smbEnabled) { ... }`, ~:112) — final yellow state:
```kotlin
                        if (smbEnabled) {
                            // Only a small drawn triangle; named so the chip reads "Closed Loop, SMB".
                            // AutoISF fork: yellow while the last loop run did not allow SMBs (odd target, iobTH ...). A hollow
                            // triangle was too hard to see.
                            val smbLabel = stringResource(if (smbBlocked) CoreUiStrings.smb_blocked_shortname else CoreUiStrings.smb_shortname)
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .offset(x = 4.dp, y = 4.dp)
                                    .size(13.dp)
                                    .background(
                                        if (smbBlocked) AapsTheme.generalColors.statusWarning else AapsTheme.elementColors.insulin,
                                        TriangleShape
                                    )
                                    .semantics { contentDescription = smbLabel }
                            )
                        }
```
(The base state has `.background(AapsTheme.elementColors.insulin, TriangleShape)` and
`val smbLabel = stringResource(CoreUiStrings.smb_shortname)` — replace accordingly. Do NOT add
the `border` import.)

- [ ] **Step 6: EN string**

File: `core/ui/src/androidMain/res/values/strings.xml`, after `smb_shortname` (~:614):
```xml
    <string name="smb_blocked_shortname">SMB paused</string>
```

- [ ] **Step 7: Verify**

```bash
./gradlew :ui:testAndroidHostTest :plugins:aps:testAndroidHostTest :core:interfaces:compileFullDebugKotlin --configure-on-demand
```
Expected: BUILD SUCCESSFUL (DetermineBasalAutoISFTest and friends stay green — the change only
adds fields/properties).

- [ ] **Step 8: Commit**

```bash
git add core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/AutoIsfFactors.kt \
  plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/DetermineBasalAutoISF.kt \
  plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainScreen.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainUiState.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainViewModel.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewChipsColumn.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewScreen.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewScreenSplit.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewScreenStacked.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewScreenTablet.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/RunningModeChip.kt \
  core/ui/src/androidMain/res/values/strings.xml
git commit -m 'feat(overview): loop chip SMB triangle shows when the last AutoISF run blocked SMBs (blaqone d3d717fade+0e29c35125)'
```

---

### Task 4: Running basal rate in the TBR chip (blaqone 8e4514e570)

The temp-basal chip shows the basal rate number running now (profile rate grey when no temp, temp
rate + percent when a temp runs), and refreshes when a new half-hour basal block starts.

- [ ] **Step 1: TbrDisplayData gains the rates**

File: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/overview/graph/CalculationResults.kt`,
`data class TbrDisplayData` (~:469):
```kotlin
data class TbrDisplayData(
    val state: TbrState,
    val timestamp: Long,                 // When TBR started (0 if none)
    val duration: Long,                  // TBR duration in ms (0 if none)
    /** AutoISF fork: the basal rate running now in U/h - the temp basal if one runs, else the profile basal. */
    val rate: Double = 0.0,
    /** AutoISF fork: the profile basal rate now in U/h, to show a running temp basal in percent. */
    val profileRate: Double = 0.0,
    /** AutoISF fork: when this was calculated, so the chip can follow the hourly steps of the basal profile. */
    val calculatedAt: Long = 0L
)
```

- [ ] **Step 2: OverviewDataCacheImpl fills them**

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewDataCacheImpl.kt`, end of
`updateTbrFromDatabase()` (~:812):
```kotlin
// BEFORE:
        _tbrFlow.value = TbrDisplayData(
            state = state,
            timestamp = activeTb?.timestamp ?: 0L,
            duration = activeTb?.duration ?: 0L
        )
// AFTER:
        _tbrFlow.value = TbrDisplayData(
            state = state,
            timestamp = activeTb?.timestamp ?: 0L,
            duration = activeTb?.duration ?: 0L,
            rate = if (basalData.isTempBasalRunning) basalData.tempBasalAbsolute else basalData.basal,
            profileRate = basalData.basal,
            calculatedAt = now
        )
```
Note the early-return at ~:797 (`TbrDisplayData(TbrState.NONE, 0L, 0L)`) keeps its positional
call — defaults cover it.

- [ ] **Step 3: MainUiState + MainViewModel**

1. `ui/.../main/MainUiState.kt`, after `tbrState` (~:50):
```kotlin
    /** AutoISF fork: the basal rate running now in U/h, shown in the temp basal chip. */
    val tbrRate: Double = 0.0,
    /** AutoISF fork: a running temp basal in percent of the profile basal; null when none runs. */
    val tbrPercent: Int? = null,
```
2. `ui/.../main/MainViewModel.kt`:
   - import: add `import kotlin.math.roundToInt` (fork lacks it).
   - public uiState mapping (~:271, after `tbrState = chip.tbrState,`):
     ```kotlin
            tbrRate = chip.tbrRate,
            tbrPercent = chip.tbrPercent,
     ```
   - in `buildChipState(...)` after the expiry refresh (anchor `if (tbrExpired) overviewDataCache.refreshTbr()` ~:318):
     ```kotlin
        // AutoISF fork: the profile basal changes on the hour (half hour in some time zones) without
        // any database event. Read it again when a new half hour has started since the last read.
        val basalBlockChanged = tbrData != null && tbrData.calculatedAt > 0
            && now / T.mins(30).msecs() != tbrData.calculatedAt / T.mins(30).msecs()
        if (!tbrExpired && basalBlockChanged) overviewDataCache.refreshTbr()
        val tbrRunning = !tbrExpired && tbrData != null && tbrData.state != TbrState.NONE
     ```
     (`T` was imported in Task 3.)
   - in the `return ChipState(...)` (~:370), after `tbrState = ...` (~:387):
     ```kotlin
            tbrRate = (if (tbrExpired) tbrData?.profileRate else tbrData?.rate) ?: 0.0,
            tbrPercent = tbrData?.takeIf { tbrRunning && it.profileRate > 0 }?.let { (it.rate / it.profileRate * 100).roundToInt() },
     ```
   - private `data class ChipState` (~:1078), after `tbrState`:
     ```kotlin
    val tbrRate: Double = 0.0,
    val tbrPercent: Int? = null,
     ```

- [ ] **Step 4: Plumb to the chip**

1. `ui/.../main/MainScreen.kt` (~:277): after `tbrState = uiState.tbrState,` add
   `tbrRate = uiState.tbrRate,` and `tbrPercent = uiState.tbrPercent,`
2. `ui/.../overview/OverviewScreen.kt`: signature `tbrRate: Double = 0.0,` + `tbrPercent: Int? = null,` after `tbrState: TbrState,`; forward both at the three inner screen calls.
3. `OverviewScreenSplit/Stacked/Tablet.kt`: signature after `tbrState: TbrState,`; forward into `OverviewChipsColumn(...)`.
4. `ui/.../overview/OverviewChipsColumn.kt`: both `OverviewChipsColumn` (~:48) and `NarrowChips` (~:116) signatures: `tbrRate: Double = 0.0,` + `tbrPercent: Int? = null,` after `tbrState: TbrState,`; forward into the `TbrChip(...)` call (~:165):
```kotlin
        TbrChip(
            state = tbrState,
            rate = tbrRate,
            percent = tbrPercent,
            onClick = onTbrChipClick
        )
```

- [ ] **Step 5: TbrChip shows the number**

File: `ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/TbrChip.kt`

1. Imports: add `androidx.compose.foundation.layout.Arrangement`, `androidx.compose.foundation.layout.Row`,
   `androidx.compose.material3.MaterialTheme`, `androidx.compose.material3.Text`
   (drop `androidx.compose.foundation.layout.Box` and `androidx.compose.ui.Alignment` if now unused — check).
2. Signature (~:41):
```kotlin
fun TbrChip(
    state: TbrState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** AutoISF fork: the basal rate running now in U/h. 0 shows the icon alone (no profile yet). */
    rate: Double = 0.0,
    /** AutoISF fork: a running temp basal in percent of the profile basal; null when none runs. */
    percent: Int? = null
) {
```
3. The content Box becomes a Row (anchor `contentAlignment = Alignment.Center,` ~:67):
```kotlin
            // AutoISF fork: the running basal rate as a number beside the icon, as in AAPS 3.
            // The profile rate is grey, a temp basal is in the basal colour with its percent.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                modifier = Modifier.padding(horizontal = AapsSpacing.medium)
            ) {
                Icon(
                    painter = /* unchanged existing icon arguments */,
                    tint = iconColor,
                    modifier = Modifier.size(AapsSpacing.chipIconSize)
                )
                if (rate > 0.0) {
                    Text(
                        text = stringResource(CoreUiStrings.pump_base_basal_rate, rate),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state == TbrState.NONE) MaterialTheme.colorScheme.onSurfaceVariant else iconColor,
                        maxLines = 1
                    )
                }
                if (percent != null && state != TbrState.NONE) {
                    Text(
                        text = stringResource(CoreUiStrings.units_format_percent, percent),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
```
Keep the existing Icon call exactly as it is (painter/imageVector + contentDescription).
Strings already exist: `pump_base_basal_rate` = `%1$.2f U/h` (core/ui values :32),
`units_format_percent` = `%1$d%%` (:1294). Keep the surrounding Surface/semantics code unchanged.

- [ ] **Step 6: Verify**

```bash
./gradlew :ui:testAndroidHostTest :core:interfaces:compileFullDebugKotlin --configure-on-demand
```
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/overview/graph/CalculationResults.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewDataCacheImpl.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainScreen.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainUiState.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainViewModel.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewChipsColumn.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewScreen.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewScreenSplit.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewScreenStacked.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/OverviewScreenTablet.kt \
  ui/src/commonMain/kotlin/app/aaps/ui/compose/overview/chips/TbrChip.kt
git commit -m 'feat(overview): running basal rate in the temp basal chip (blaqone 8e4514e570)'
```

---

### Task 5: German translations for all fork-only strings (blaqone 18e7713add, adapted)

blaqone translated their fork-only strings to German. Their automation module uses renamed keys
(`autoisf_enable`, `autoisf_set_iobth_to`, ...); our fork kept the older keys — the block below
is already remapped to OUR key names. All blocks go at the end of the file, right before
`</resources>`. Every module has an existing `values-de-rDE/strings.xml`.

- [ ] **Step 1: core/keys** — append to `core/keys/src/androidMain/res/values-de-rDE/strings.xml`:

```xml
    <!-- AutoISF fork: own German translations (Crowdin does not have these strings) -->
    <string name="pref_title_loop_interval">Loop-Intervall</string>
    <string name="pref_summary_loop_interval">Wie oft der Loop höchstens laufen darf. 5 min ist das normale Verhalten. Weniger als 5 min hilft nur mit einem CGM, das jede Minute einen Wert schickt. Mehr als 5 min lässt den Loop später reagieren, auch auf Unterzucker.</string>
    <string name="pref_title_bg_correction">CGM-Korrektur (Steigung und Offset)</string>
    <string name="pref_title_bg_correction_slope">CGM-Korrektur: Steigung</string>
    <string name="pref_summary_bg_correction_slope">Nur eine feste Korrektur, keine Kalibrierung und keine Glättung: Jeder Wert, der über xDrip (auch Juggluco) kommt, wird als Wert × Steigung + Offset gespeichert. 1,00 = keine Änderung. Die Glättung bleibt beim Glättungs-Plugin (UKF). Gilt immer, egal welcher APS-Algorithmus aktiv ist, und zeigt sich auch in Nightscout. Ändert den BZ, mit dem der Loop dosiert.</string>
    <string name="pref_title_bg_correction_offset">CGM-Korrektur: Offset (mg/dL)</string>
    <string name="pref_summary_bg_correction_offset">Nur eine feste Korrektur, keine Kalibrierung und keine Glättung: wird nach der Steigung zu jedem Wert addiert, der über xDrip (auch Juggluco) kommt, in mg/dL (−50 bis +50). 0 = keine Änderung. Beispiel: Der Sensor misst 30 mg/dL zu niedrig, Offset +30. Gilt immer, egal welcher APS-Algorithmus aktiv ist. Ändert den BZ, mit dem der Loop dosiert.</string>
    <string name="pref_title_autoisf_parabola_smoothed">Parabel auf geglätteten Werten</string>
    <string name="pref_summary_autoisf_parabola_smoothed">Aus (Standard, Original AutoISF): Die Parabel für acce_ISF und dura_ISF nutzt die rohen 1-Minuten-Werte. Sie sieht einen Anstieg früher, ist aber nervöser. An: Sie nutzt die vom UKF geglätteten Werte. Ruhiger, aber später. Braucht die UKF-Glättung und ein 1-Minuten-CGM, sonst werden die rohen Werte genutzt. Kann die Insulinmenge ändern.</string>
    <string name="pref_title_autoisf_parabola_min_minutes">Kürzeste Parabel (1-Minuten-CGM)</string>
    <string name="pref_summary_autoisf_parabola_min_minutes">Wie viele Minuten die Parabel mindestens abdecken muss, bevor AutoISF sie nutzt (1-Minuten-CGM). 10 min ist das Original. Kürzer reagiert schneller, aber nervöser, länger ist ruhiger, aber später. Kann die Insulinmenge ändern.</string>
    <string name="pref_title_aps_activity_detection">Activity Monitor (Schritte)</string>
    <string name="steps_activity_detected_title">Aktivität durch Schritte erkannt</string>
    <string name="steps_inactivity_detected_title">Inaktivität durch Schritte erkannt</string>
    <string name="steps_graph_from_smartphone_title">Schritte-Graph vom Handy-Sensor</string>
    <string name="steps_graph_from_smartphone_summary">Standard: an\nsonst vom Sensor der Uhr</string>
    <string name="activity_ratio_title">Empfindlichkeitsfaktor Aktivität</string>
    <string name="activity_scale_factor_title">Skalierung Aktivität</string>
    <string name="activity_scale_factor_summary">Standard: 1.0\nWird Aktivität erkannt, wird ihr Standardanteil von 15 % oder 30 % mit diesem Faktor vergrößert oder verkleinert\n0.0 schaltet den Einfluss der Aktivität auf die Empfindlichkeit ab</string>
    <string name="inactivity_scale_factor_title">Skalierung Inaktivität</string>
    <string name="inactivity_scale_factor_summary">Standard: 1.0\nWird Inaktivität erkannt, wird ihr Standardanteil von 10 % oder 20 % mit diesem Faktor vergrößert oder verkleinert\n0.0 schaltet den Einfluss der Inaktivität auf die Empfindlichkeit ab</string>
    <string name="activity_monitor_step_source_title">Schritte von</string>
    <string name="activity_monitor_step_source_summary">Woher der Activity Monitor die Schritte nimmt. Automatisch nimmt die Uhr, wenn sie in den letzten 10 Minuten Schritte geschickt hat, sonst das Handy. Nur Uhr und keine frischen Schritte: Der Monitor ändert nichts.</string>
    <string name="activity_monitor_step_source_phone">Handy</string>
    <string name="activity_monitor_step_source_watch">Uhr (Garmin, Wear OS)</string>
    <string name="activity_monitor_step_source_automatic">Automatisch</string>
    <string name="ignore_inactivity_overnight_title">Inaktivität im Schlaf nicht erkennen</string>
    <string name="ignore_inactivity_overnight_summary">Keine Anpassung bei Inaktivität während der Schlafzeit\nStandard ist an, d. h. die Anpassung ist aus\n\nIst es aus, das Handy bei kurzen Pausen neben das Bett legen, damit der Monitor aus bleibt</string>
    <string name="inactivity_idle_start_title">Beginn der Schlafzeit (Stunde)</string>
    <string name="inactivity_idle_start_summary">Stunde am Abend, ab der Inaktivität für den Schlaf nicht mehr erkannt wird\nStandard im 24-h-Format: 22</string>
    <string name="inactivity_idle_end_title">Ende der Schlafzeit (Stunde)</string>
    <string name="inactivity_idle_end_summary">Stunde am Morgen, ab der Inaktivität wieder erkannt wird\nStandard im 24-h-Format: 6</string>
```

- [ ] **Step 2: core/ui** — append to `core/ui/src/androidMain/res/values-de-rDE/strings.xml` (includes the DE for `smb_blocked_shortname` from Task 3):

```xml
    <string name="smb_blocked_shortname">SMB pausiert</string>
    <!-- AutoISF fork: own German translations (Crowdin does not have these strings) -->
    <string name="bgParabola_shortname">PARAB</string>
    <string name="acceIsf_shortname">acISF</string>
    <string name="bgIsf_shortname">bgISF</string>
    <string name="ppIsf_shortname">ppISF</string>
    <string name="duraIsf_shortname">duISF</string>
    <string name="finalIsf_shortname">fISF</string>
    <string name="iobThEffective_shortname">IOBth</string>
    <string name="graph_series_bg_parabola">BZ-Parabel (AutoISF)</string>
    <string name="scene_wizard_autoisf_info">AutoISF-Einstellungen ändern, solange die Szene läuft. Am Ende gehen sie auf die Werte vor der Szene zurück. Wirkt nur mit OpenAPS AutoISF.</string>
    <string name="scene_editor_change_autoisf">AutoISF ein- oder ausschalten</string>
    <string name="scene_editor_change_acce_weight">acce weight ändern</string>
    <string name="scene_editor_change_iobth">iobTH ändern</string>
    <string name="scene_editor_acce_weight">acce weight</string>
    <string name="scene_editor_iobth">iobTH</string>
    <string name="scene_action_autoisf_on">AutoISF an</string>
    <string name="scene_action_autoisf_off">AutoISF aus</string>
    <string name="scene_action_acce_weight">acce weight %1$.2f</string>
    <string name="scene_action_iobth">iobTH %1$d %%</string>
    <string name="scene_revert_autoisf">AutoISF-Einstellungen gehen auf die Werte vor der Szene zurück</string>
```

- [ ] **Step 3: implementation** — append to `implementation/src/androidMain/res/values-de-rDE/strings.xml`:

```xml
    <!-- AutoISF fork: own German translations (Crowdin does not have these strings) -->
    <string name="permission_activity_recognition_title">Körperliche Aktivität</string>
    <string name="permission_activity_recognition_description">Nötig, um Schritte zu zählen, damit AutoISF die Empfindlichkeit bei Bewegung anpassen kann</string>
```

- [ ] **Step 4: automation** — append to `plugins/automation/src/androidMain/res/values-de-rDE/strings.xml`
  (remapped to our key names; do NOT invent blaqone-only keys):

```xml
    <!-- AutoISF fork: own German translations (Crowdin does not have these strings; keys remapped to this fork) -->
    <string name="set_state">Automation-State setzen</string>
    <string name="set_state_description">Automation-State setzen %1$s=%2$s</string>
    <string name="check_state_name">Automation-State prüfen</string>
    <string name="check_state_description">Automation-State prüfen %1$s=%2$s</string>
    <string name="state_name_label">Name des States</string>
    <string name="state_value_label">Wert des States</string>
    <string name="enableautoisf">AutoISF einschalten</string>
    <string name="disableautoisf">AutoISF ausschalten</string>
    <string name="autoisf_enabled">AutoISF an</string>
    <string name="autoisf_alreadyenabled">AutoISF war schon an</string>
    <string name="autoisf_disabled">AutoISF aus</string>
    <string name="autoisf_alreadydisabled">AutoISF war schon aus</string>
    <string name="autoisf_acce_weight">acce weight</string>
    <string name="automate_set_acce_weight">acce weight auf %1$.2f setzen</string>
    <string name="acceweightcompared">acce weight %1$s %2$s</string>
    <string name="autoisf_iobTH_percent">iobTH</string>
    <string name="automate_set_iobTH_percent">iobTH auf %1$d %% setzen</string>
    <string name="iobTHpercentcompared">iobTH %1$s %2$s</string>
    <string name="weight_new">neuer Wert</string>
    <string name="weight_old">wie bisher</string>
```

- [ ] **Step 5: ui** — append to `ui/src/androidMain/res/values-de-rDE/strings.xml` (footer has the
  `v` like the EN string from Task 2 — blaqone's own DE missed that):

```xml
    <!-- AutoISF fork: own German translations (Crowdin does not have these strings) -->
    <string name="overview_autoisf_open">AutoISF-Berechnung öffnen</string>
    <string name="overview_autoisf_title">AutoISF</string>
    <string name="overview_autoisf_value">%1$s %2$s</string>
    <string name="overview_autoisf_pinned">%1$d von %2$d angeheftet</string>
    <string name="overview_autoisf_footer">AutoISF v%1$s · %2$d von %3$d angeheftet</string>
    <string name="overview_autoisf_expand">Alle AutoISF-Werte zeigen</string>
    <string name="overview_autoisf_collapse">AutoISF-Werte ausblenden</string>
    <string name="overview_autoisf_pin">Diesen Wert im geschlossenen Chip zeigen</string>
    <string name="overview_autoisf_unpin">Diesen Wert im geschlossenen Chip nicht zeigen</string>
    <string name="graph_inspect_raw_value">(roh %1$s)</string>
```

- [ ] **Step 6: Sanity check** — every DE name must exist in the module's EN `values/strings.xml`:
```bash
for f in core/keys core/ui implementation plugins/automation ui; do
  git show $f/src/androidMain/res/values-de-rDE/strings.xml | grep -o 'name="[a-zA-Z0-9_]*"' | sort -u > /tmp/de_names.txt
  git show $f/src/androidMain/res/values/strings.xml | grep -o 'name="[a-zA-Z0-9_]*"' | sort -u > /tmp/en_names.txt
  echo "$f: $(comm -23 /tmp/de_names.txt /tmp/en_names.txt | wc -l | tr -d ' ') missing"
done
```
Expected: `0 missing` five times (that check compares whole files; a non-zero count means the
file had pre-existing gaps — then check only the newly added names with grep).

- [ ] **Step 7: Verify + commit**

```bash
./gradlew :core:keys:compileFullDebugKotlin :core:ui:compileFullDebugKotlin :implementation:compileFullDebugKotlin :plugins:automation:compileFullDebugKotlin :ui:compileFullDebugKotlin --configure-on-demand
git add core/keys/src/androidMain/res/values-de-rDE/strings.xml \
  core/ui/src/androidMain/res/values-de-rDE/strings.xml \
  implementation/src/androidMain/res/values-de-rDE/strings.xml \
  plugins/automation/src/androidMain/res/values-de-rDE/strings.xml \
  ui/src/androidMain/res/values-de-rDE/strings.xml
git commit -m 'feat(strings): German translations for AutoISF fork strings (blaqone 18e7713add, adapted to fork keys)'
```

---

### Task 6: Russian translations for the same fork-only strings

New work (blaqone has none). Same five modules, `values-ru-rRU/strings.xml`, appended right
before `</resources>`. The automation module ALREADY has RU for four keys
(`enableautoisf`, `disableautoisf`, `autoisf_enabled`, `autoisf_disabled` at ~:150-153) —
do not duplicate those there; the automation RU block below deliberately omits them.

- [ ] **Step 1: core/keys** — append to `core/keys/src/androidMain/res/values-ru-rRU/strings.xml`:

```xml
    <!-- AutoISF fork: own Russian translations (Crowdin does not have these strings) -->
    <string name="pref_title_loop_interval">Интервал цикла</string>
    <string name="pref_summary_loop_interval">Как часто циклу разрешено запускаться. 5 мин — обычное поведение. Меньше 5 мин помогает только с ГК, который присылает значение каждую минуту. Больше 5 мин — цикл реагирует позже, в том числе на гипогликемию.</string>
    <string name="pref_title_bg_correction">Коррекция ГК (наклон и смещение)</string>
    <string name="pref_title_bg_correction_slope">Коррекция ГК: наклон</string>
    <string name="pref_summary_bg_correction_slope">Только фиксированная коррекция, не калибровка и не сглаживание: каждое значение, приходящее через xDrip (в том числе из Juggluco), сохраняется как значение × наклон + смещение. 1,00 = без изменений. Сглаживание остаётся за плагином сглаживания (UKF). Действует всегда, независимо от активного алгоритма APS, и видно в Nightscout. Меняет ГК, по которому цикл дозирует инсулин.</string>
    <string name="pref_title_bg_correction_offset">Коррекция ГК: смещение (мг/дЛ)</string>
    <string name="pref_summary_bg_correction_offset">Только фиксированная коррекция, не калибровка и не сглаживание: прибавляется после наклона к каждому значению, пришедшему через xDrip (в том числе из Juggluco), в мг/дЛ (от −50 до +50). 0 = без изменений. Пример: сенсор занижает на 30 мг/дЛ — смещение +30. Действует всегда, независимо от активного алгоритма APS. Меняет ГК, по которому цикл дозирует инсулин.</string>
    <string name="pref_title_autoisf_parabola_smoothed">Парабола по сглаженным значениям</string>
    <string name="pref_summary_autoisf_parabola_smoothed">Выкл (стандарт, оригинальный AutoISF): парабола для acce_ISF и dura_ISF строится по сырым 1-минутным значениям. Замечает рост раньше, но нервознее. Вкл: по значениям, сглаженным UKF. Спокойнее, но позже. Требует сглаживание UKF и 1-минутный ГК, иначе используются сырые значения. Может менять количество инсулина.</string>
    <string name="pref_title_autoisf_parabola_min_minutes">Кратчайшая парабола (1-минутный ГК)</string>
    <string name="pref_summary_autoisf_parabola_min_minutes">Сколько минут парабола должна покрывать минимум, чтобы AutoISF её использовал (1-минутный ГК). 10 мин — оригинал. Короче — быстрее, но нервознее; длиннее — спокойнее, но позже. Может менять количество инсулина.</string>
    <string name="pref_title_aps_activity_detection">Монитор активности (шаги)</string>
    <string name="steps_activity_detected_title">Активность определена по шагам</string>
    <string name="steps_inactivity_detected_title">Неактивность определена по шагам</string>
    <string name="steps_graph_from_smartphone_title">График шагов с датчика телефона</string>
    <string name="steps_graph_from_smartphone_summary">Стандарт: вкл\nиначе с датчика часов</string>
    <string name="activity_ratio_title">Коэффициент чувствительности при активности</string>
    <string name="activity_scale_factor_title">Масштабирование активности</string>
    <string name="activity_scale_factor_summary">Стандарт: 1.0\nПри обнаружении активности её стандартная доля 15 % или 30 % умножается на этот коэффициент\n0.0 отключает влияние активности на чувствительность</string>
    <string name="inactivity_scale_factor_title">Масштабирование неактивности</string>
    <string name="inactivity_scale_factor_summary">Стандарт: 1.0\nПри обнаружении неактивности её стандартная доля 10 % или 20 % умножается на этот коэффициент\n0.0 отключает влияние неактивности на чувствительность</string>
    <string name="activity_monitor_step_source_title">Шаги из</string>
    <string name="activity_monitor_step_source_summary">Откуда монитор активности берёт шаги. «Автоматически» берёт часы, если они прислали шаги за последние 10 минут, иначе телефон. Только часы и нет свежих шагов: монитор ничего не меняет.</string>
    <string name="activity_monitor_step_source_phone">Телефон</string>
    <string name="activity_monitor_step_source_watch">Часы (Garmin, Wear OS)</string>
    <string name="activity_monitor_step_source_automatic">Автоматически</string>
    <string name="ignore_inactivity_overnight_title">Не определять неактивность во сне</string>
    <string name="ignore_inactivity_overnight_summary">Во время сна неактивность не корректируется\nСтандарт: вкл, то есть коррекция выключена\n\nЕсли выключено — на время коротких вставаний кладите телефон у кровати, чтобы монитор не переключался</string>
    <string name="inactivity_idle_start_title">Начало сна (час)</string>
    <string name="inactivity_idle_start_summary">Час вечера, с которого неактивность во сне не определяется\nСтандарт в 24-часовом формате: 22</string>
    <string name="inactivity_idle_end_title">Конец сна (час)</string>
    <string name="inactivity_idle_end_summary">Час утра, с которого неактивность снова определяется\nСтандарт в 24-часовом формате: 6</string>
```

- [ ] **Step 2: core/ui** — append to `core/ui/src/androidMain/res/values-ru-rRU/strings.xml`:

```xml
    <string name="smb_blocked_shortname">SMB приостановлен</string>
    <!-- AutoISF fork: own Russian translations (Crowdin does not have these strings) -->
    <string name="bgParabola_shortname">PARAB</string>
    <string name="acceIsf_shortname">acISF</string>
    <string name="bgIsf_shortname">bgISF</string>
    <string name="ppIsf_shortname">ppISF</string>
    <string name="duraIsf_shortname">duISF</string>
    <string name="finalIsf_shortname">fISF</string>
    <string name="iobThEffective_shortname">IOBth</string>
    <string name="graph_series_bg_parabola">Парабола ГК (AutoISF)</string>
    <string name="scene_wizard_autoisf_info">Изменять настройки AutoISF, пока идёт сцена; по окончании они вернутся к значениям до сцены. Действует только с OpenAPS AutoISF.</string>
    <string name="scene_editor_change_autoisf">Включить или выключить AutoISF</string>
    <string name="scene_editor_change_acce_weight">Изменить acce weight</string>
    <string name="scene_editor_change_iobth">Изменить iobTH</string>
    <string name="scene_editor_acce_weight">acce weight</string>
    <string name="scene_editor_iobth">iobTH</string>
    <string name="scene_action_autoisf_on">AutoISF вкл</string>
    <string name="scene_action_autoisf_off">AutoISF выкл</string>
    <string name="scene_action_acce_weight">acce weight %1$.2f</string>
    <string name="scene_action_iobth">iobTH %1$d %%</string>
    <string name="scene_revert_autoisf">Настройки AutoISF вернутся к значениям до сцены</string>
```

- [ ] **Step 3: implementation** — append to `implementation/src/androidMain/res/values-ru-rRU/strings.xml`:

```xml
    <!-- AutoISF fork: own Russian translations (Crowdin does not have these strings) -->
    <string name="permission_activity_recognition_title">Физическая активность</string>
    <string name="permission_activity_recognition_description">Нужна для подсчёта шагов и распознавания ходьбы, бега и езды на велосипеде, чтобы AutoISF/SMB могли подстраивать чувствительность при нагрузке</string>
```

- [ ] **Step 4: automation** — append to `plugins/automation/src/androidMain/res/values-ru-rRU/strings.xml`
  (`enableautoisf`/`disableautoisf`/`autoisf_enabled`/`autoisf_disabled` уже переведены в этом
  файле — не дублировать):

```xml
    <!-- AutoISF fork: own Russian translations (Crowdin does not have these strings; existing translations kept) -->
    <string name="set_state">Задать automation-state</string>
    <string name="set_state_description">Задать automation-state %1$s=%2$s</string>
    <string name="check_state_name">Проверить automation-state</string>
    <string name="check_state_description">Проверить automation-state %1$s=%2$s</string>
    <string name="state_name_label">Имя state</string>
    <string name="state_value_label">Значение state</string>
    <string name="autoisf_alreadyenabled">AutoISF уже был включен</string>
    <string name="autoisf_alreadydisabled">AutoISF уже был отключен</string>
    <string name="autoisf_acce_weight">acce weight</string>
    <string name="automate_set_acce_weight">Установить bgAccel_ISF_weight в %1$.2f</string>
    <string name="acceweightcompared">acce weight %1$s %2$s</string>
    <string name="autoisf_iobTH_percent">iobTH</string>
    <string name="automate_set_iobTH_percent">Установить iobTH в %1$d%%</string>
    <string name="iobTHpercentcompared">iobTH percent %1$s %2$s</string>
    <string name="weight_new">новое значение</string>
    <string name="weight_old">без изменений</string>
```

- [ ] **Step 5: ui** — append to `ui/src/androidMain/res/values-ru-rRU/strings.xml`:

```xml
    <!-- AutoISF fork: own Russian translations (Crowdin does not have these strings) -->
    <string name="overview_autoisf_open">Открыть расчёт AutoISF</string>
    <string name="overview_autoisf_title">AutoISF</string>
    <string name="overview_autoisf_value">%1$s %2$s</string>
    <string name="overview_autoisf_pinned">Закреплено %1$d из %2$d</string>
    <string name="overview_autoisf_footer">AutoISF v%1$s · Закреплено %2$d из %3$d</string>
    <string name="overview_autoisf_expand">Показать все значения AutoISF</string>
    <string name="overview_autoisf_collapse">Скрыть значения AutoISF</string>
    <string name="overview_autoisf_pin">Показывать это значение, когда чип закрыт</string>
    <string name="overview_autoisf_unpin">Не показывать это значение, когда чип закрыт</string>
    <string name="graph_inspect_raw_value">(сырое %1$s)</string>
```

- [ ] **Step 6: Verify + commit**

```bash
./gradlew :core:keys:compileFullDebugKotlin :core:ui:compileFullDebugKotlin :implementation:compileFullDebugKotlin :plugins:automation:compileFullDebugKotlin :ui:compileFullDebugKotlin --configure-on-demand
git add core/keys/src/androidMain/res/values-ru-rRU/strings.xml \
  core/ui/src/androidMain/res/values-ru-rRU/strings.xml \
  implementation/src/androidMain/res/values-ru-rRU/strings.xml \
  plugins/automation/src/androidMain/res/values-ru-rRU/strings.xml \
  ui/src/androidMain/res/values-ru-rRU/strings.xml
git commit -m 'feat(strings): Russian translations for AutoISF fork strings'
```

---

### Task 7: Full verification and report

- [ ] **Step 1: Whole-module test sweep in the main checkout**

```bash
./gradlew :ui:testAndroidHostTest :plugins:aps:testAndroidHostTest :core:ui:testAndroidHostTest :plugins:automation:testAndroidHostTest --configure-on-demand
```
Expected: BUILD SUCCESSFUL. (`:core:ui` / `:plugins:automation`: if the task name does not exist,
run `:ui` + `:plugins:aps` batteries and the compile check from Task 5/6 covers the rest.)

- [ ] **Step 2: Full :app battery in the verify worktree**

The disposable worktree `/tmp/aaps_t9_verify` is already set up (local.properties inside, JDK 17).
```bash
git -C /tmp/aaps_t9_verify fetch /Users/jetcat/Projects/Dia/AndroidAPS refs/heads/4.0-apex-integration:refs/remotes/verify/prod
git -C /tmp/aaps_t9_verify checkout --detach refs/remotes/verify/prod
cd /tmp/aaps_t9_verify && ./gradlew :app:compileFullDebugKotlin :app:testFullDebugUnitTest
```
Expected: BUILD SUCCESSFUL (last full run: ~5-6 min). On a KSP flaky-worker failure retry once
with `--max-workers=1`.

- [ ] **Step 3: Report**

Report to the user: the six commits (hashes + subjects), the test results, and reminders that
push / release APK / the side branch `fix/autoisf-autosens-cleanup` are separate decisions.
**Do not push, do not build an APK** unless the user asks.
