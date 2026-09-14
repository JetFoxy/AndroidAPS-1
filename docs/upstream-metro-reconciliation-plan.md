# Plan: reconciling our fork with upstream's KMP/Metro migration

## Context

`original/dev` (upstream nightscout/AndroidAPS) migrated its whole codebase to Kotlin
Multiplatform (KMP) and replaced Dagger/Hilt with **Metro** (`dev.zacsweers.metro`) as the DI
framework. Our fork (`4.0-apex-integration`) had years of custom work built on the old
Android-only, Dagger/Hilt + RxJava foundation. That fork was merged onto upstream's KMP/Metro
`dev` in one big merge (171 conflicting files), landing on branch `4.1-kmp-integration`, already
committed.

**The merge being conflict-free does not mean the tree compiles.** Two failure modes slipped
past git's conflict markers entirely, because they involve files that never conflicted (either
one side added a file the other didn't touch, or the two sides' matching files diverged too much
for git to treat them as "the same file", so both landed side by side):

1. **Dead duplicates.** Upstream relocated a class to a new package as part of the Metro
   migration (e.g. `app.aaps.receivers.BTReceiver` → `app.aaps.implementation.receivers.BTReceiver`).
   Our fork's old copy, still in the old package on Dagger, was never touched by the merge and
   sat there unreferenced — until something tries to compile it and hits `Unresolved reference
   'dagger'`.
2. **Half-converted call sites.** Our fork added new code (new preference keys, new Automation
   triggers/actions, new UI rows) against the *old* API (`titleResId: Int`, raw `R.string.x`,
   `Provider<T>`, `javax.inject`, `Class<T>` where `KClass<T>` is now required, `RxBus.toObservable`).
   That code auto-merged cleanly right next to upstream's already-Metro/TextRef-converted
   surrounding code. No conflict marker ever flagged it, because nothing upstream touched those
   exact lines.

Neither failure mode is an upstream bug — verified repeatedly this session by checking
`git show original/dev:<path>`: the files either don't exist upstream at all, or exist there
in a clean, fully-converted form. This is 100% a consequence of merging old fork code onto a
codebase that moved on. **The only reliable way to find these is compiling and reading real
Kotlin compiler errors — not diffing, not grepping for `TODO`, not trusting that "no conflict
markers" means "done".**

This session got a release build of `:app` (flavor `full`, and separately flavor `aapsclient`)
and `:wear` (flavor `aapsclient`) fully green, fixing every module that blocked those two build
graphs. That is **not the same as the whole tree being clean** — see "Known gaps" at the end.

## Methodology

1. **Compile, don't guess.** Pick a module (or `:app`/`:wear` directly) and run its Gradle
   compile task. For a single KMP module use `--configure-on-demand` to avoid configuring `:app`
   (which has a "clean tree" guard, see below):
   ```
   ./gradlew --configure-on-demand :pump:apex:compileDebugKotlin
   ./gradlew --configure-on-demand :plugins:aps:compileAndroidMain   # KMP modules use compileAndroidMain, not compileDebugKotlin
   ```
   For `:app` or `:wear` (which pull in the whole dependency graph and therefore surface
   cross-module issues single-module compiles can't see), commit first — `app/build.gradle.kts`
   has a guard (`isMaster() && !allCommitted()`) that refuses to configure with uncommitted
   changes when `Versions.appVersion` has no `-` in it (it doesn't, on this branch). Commit each
   logical fix before the next full-graph build attempt.

2. **Read every `error:` line, not just the first one.** One module can surface a dozen
   unrelated errors in the same pass; fix them all before recompiling, or you'll iterate one
   error at a time for no reason.

3. **Classify each error against the catalog below**, fix accordingly, recompile the *specific
   module* (fast) before trying a full `:app`/`:wear` build again (slow — 20s-2min once caches
   are warm, much longer cold).

4. **Before deleting anything as a "dead duplicate"**: grep the *whole* repo (main, test,
   androidHostTest, iosTest, AndroidManifest.xml) for every reference to the old class's
   fully-qualified name. Only delete once that comes back empty. Then confirm the *replacement*
   is actually wired into the live DI graph (has `@ContributesBinding`/`@ContributesIntoMap`, is
   referenced from a `*Bindings.kt`/`*MemberInjectors.kt` file, etc.) — don't assume a
   same-named class in a different package is automatically "the real one".

5. **When something looks wrong in a way the compiler doesn't explain** (e.g. a field's type
   seems to silently be the wrong one), check `git show original/dev:<path>` for that file or a
   working sibling. This caught, for example, `rh: ResourceHelper` constructor params that were
   plain (non-`override`) params instead of `override val rh: ResourceHelper` — which meant `rh`
   inside the class body resolved to the *base class's* `rh: TextResolver` property instead of
   the narrower one, so `rh.gs(R.string.x)` (which needs `ResourceHelper.gs(Int)`) silently
   picked the wrong overload and failed to compile only once something actually called it with an
   `Int`.

## Error catalog (what each shape of error means and how to fix it)

| Compiler error shape | Root cause | Fix |
|---|---|---|
| `Unresolved reference 'dagger'` / `'javax'` / `'inject'` | Fork file still imports `javax.inject.*` / `dagger.*`, never converted | See "Dagger → Metro conversion" below |
| `Unresolved reference` cascade on inherited members (`onCreate`, `intent`, ...) | Class extends a Dagger base (`DaggerAppCompatActivity`, `DaggerFragment`, `DaggerService`, `DaggerBroadcastReceiver`) that doesn't exist under Metro | Same — see below |
| A whole class/file's symbols unresolved from a *different* file that imports it | Likely a dead duplicate: check if an equivalent class exists in `implementation.*` or another already-migrated package | Grep for real usages; if none, delete old file (+ its test); if used, convert in place |
| `No parameter with name 'labelResId'/'titleResId'/'unitLabelResId'` / `Unresolved reference 'KeysR'/'CoreR'` | Fork added a UI row or preference key using the pre-TextRef API against a function/interface that's since gone TextRef-only | Wrap in `TextRef.AndroidRes(R.string.x)`, or better, find the module's generated `XxxStrings.x` constant (see below) and use that directly |
| `Argument type mismatch: actual type is 'Int', but 'TextRef' was expected` on `rh.gs(...)` | Either a bare `R.string.x` passed to `rh.gs()`, or `rh`'s declared type in this class is `TextResolver` (only has `gs(TextRef)`) not `ResourceHelper` (`gs(Int)` too) | Wrap the resource id in `TextRef.AndroidRes(...)`, **and** check whether the class's own `rh` constructor param should be `override val rh: ResourceHelper` instead of a plain `rh: ResourceHelper` (see "rh shadowing bug" below) |
| `No parameter with name 'labelResId'` etc. on `PluginDescription().pluginName(...)/.shortName(...)/.description(...)` | Same TextRef gap, on plugin registration | `.pluginName(TextRef.AndroidRes(R.string.x))` etc. — no Int overload exists any more |
| `None of the following candidates is applicable` + list of two overloads, one taking `String`/`TextRef`, one taking `Int` | Same species — read the *real* signature the error prints, don't guess | Match args to the correct overload |
| `Cannot infer type for type parameter 'T'` right after an `Unresolved reference` on the previous line | Cascading failure from the real bug on the line before — fix that one first, ignore this one | — |
| `Unresolved reference 'toObservable'` | `RxBus.toObservable(X::class.java)...subscribe(...)` — upstream's `RxBus` interface dropped RxJava entirely, only has `fun <T: Event> toFlow(eventType: KClass<T>): Flow<T>` | `rxBus.toFlow(X::class).collectResilient(scope, aapsLogger, LTag.X, start = CoroutineStart.UNDISPATCHED) { event -> ... }` — see `app.aaps.core.interfaces.rx.collectResilient`'s kdoc for why `UNDISPATCHED` matters (RxBus has no replay) |
| `Argument type mismatch: actual type is 'Class<X>', but 'KClass<uninferred T>' was expected` | `X::class.java` passed where `X::class` (a `KClass`) is now wanted — usually `activePlugin.getSpecificPluginsListByInterface(X::class.java)` or a second `rxBus.toFlow(X::class.java)` in the same file | Drop `.java` |
| `An abstract DAO function must be annotated with one and only one of ...` (KSP/Room error, not a Kotlin compiler error) | A Room DAO subinterface overrides a base `TraceableDao<T>` method but dropped `suspend`, so Kotlin doesn't treat it as overriding the (suspend) base method — Room then sees the base's abstract method as still unimplemented | Add `suspend` to match every sibling DAO's `override suspend fun findById/deleteAllEntries/deleteOlderThan/deleteTrackedChanges` |
| `Unresolved reference 'xxxDao'` inside `DelegatedAppDatabase`/a `Transaction` | A DAO was added to `AppDatabase` as a **non-override** abstract val (because `AppDatabaseDaos` didn't have a slot for it yet) instead of `override val` | Add the DAO to the `AppDatabaseDaos` interface, then mark `AppDatabase`'s declaration `abstract override val` |
| `Non-suspend function 'insertNewEntry' cannot override suspend function ...` in a `Delegated<X>Dao` | The delegate wrapper's override didn't get `suspend` either, once the base DAO was fixed | Add `suspend` there too |
| `Unresolved reference` on a `Map<TimeUnit, Long>`-style index (`diff[TimeUnit.HOURS]`) | `DateUtil.computeDiff()` used to return `Map<TimeUnit, Long>`; it now returns a `TimeDiff` data class (`.days`, `.hours`, `.minutes`, ...) | Replace `diff[TimeUnit.X]` with `diff.x` (lowercase field name); this also means the value is a non-null `Long` now, not `Long?` — drop any `?:` fallback that's no longer reachable |
| `Non-final class 'X' has declared member injections and must be annotated with @HasMemberInjections` | An `open class` with an `@Inject lateinit var` field, under Metro's field-injection rules | Add `@HasMemberInjections` (`dev.zacsweers.metro.HasMemberInjections`) next to the class's other Metro annotations |
| Script compilation error: `Unresolved reference 'hilt'` in a `build.gradle.kts` | The module's Gradle plugin block still has `alias(libs.plugins.hilt)`, which no longer exists in the version catalog | See "Dagger → Metro conversion", step 0 |

## Dagger → Metro conversion (the recurring, mechanical part)

This exact sequence was applied to `pump/apex`, `pump/apex-cn`, `pump/lumipod`, `pump/medlink`,
`plugins/automation-state`, `plugins/period-calendar`, one leftover file in `plugins/automation`,
one leftover file in `plugins/aps`/`database/impl`, four files in `app/`, and one file in `wear/`.
Expect more modules to need it.

**0. `build.gradle.kts`:** replace `alias(libs.plugins.hilt)` with `alias(libs.plugins.metro)`
(add it if missing — order in the `plugins {}` block generally doesn't matter but match
sibling modules). Remove `ksp(libs.com.google.dagger.*)` and
`implementation(libs.com.google.dagger.hilt.android)` /
`implementation(libs.androidx.hilt.navigation.compose)` lines — Metro's compiler plugin doesn't
need KSP for the core annotation processing the way Hilt did.

**1. Constructor-injected classes** (`@Inject constructor(...)`, no Android framework base):
```kotlin
// before
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class Foo @Inject constructor(...)

// after
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
@SingleIn(AppScope::class)
class Foo @Inject constructor(...)
```
If the class implements an interface that other code injects *by interface type* (not by the
concrete class), add `@ContributesBinding(AppScope::class)` (or, if it implements more than one
interface that needs binding, stack `@ContributesBinding(AppScope::class, binding = binding<Interface>())`
once per interface).

**2. Pump/plugin registration** (`@Binds @IntoMap @IntKey(N) abstract fun bindX(): PluginBase` in
an old Dagger module):
```kotlin
// Pump plugin registration — @IntKey range 1000-1200 (check the old Dagger module for the
// exact N already assigned to this plugin — reuse it, don't renumber)
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver                        // pump drivers only; omit for non-pump plugins
@MetroIntKey(N)                    // import dev.zacsweers.metro.IntKey as MetroIntKey
@SingleIn(AppScope::class)
class FooPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    override val rh: ResourceHelper,   // NOT a plain `rh: ResourceHelper` — see the rh-shadowing bug below
    ...
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .pluginName(TextRef.AndroidRes(R.string.foo_name))
        .shortName(TextRef.AndroidRes(R.string.foo_name_short))
        .description(TextRef.AndroidRes(R.string.foo_description)),
    ownPreferences = FooBooleanKey.entries + FooDoubleKey.entries + FooStringKey.entries,
    aapsLogger, rh, preferences, commandQueue
), Pump { ... }
```
Delete the old `@Module`/`@InstallIn`/`@Binds` file entirely once nothing references it.

**3. `Provider<T>` → `() -> T`:**
```kotlin
// before
private val pumpEnactResultProvider: Provider<PumpEnactResult>
...
pumpEnactResultProvider.get().success(false)

// after
private val pumpEnactResultProvider: () -> PumpEnactResult
...
pumpEnactResultProvider().success(false)
```
`sed -i '' 's/pumpEnactResultProvider\.get()/pumpEnactResultProvider()/g' <file>` handles the
call sites fast once the signature is fixed; always grep afterward for any remaining
`.get()` that the sed missed (different provider variable names).

**4. `@HiltViewModel` → Metro:**
```kotlin
// before
@HiltViewModel
class FooViewModel @Inject constructor(...) : ViewModel()

// after
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
class FooViewModel @Inject constructor(...) : ViewModel()
```
And at the call site: `hiltViewModel()` → `metroViewModel()`
(`import app.aaps.core.ui.compose.metroViewModel`).

**5. Android-framework-constructed classes** (Activity/Fragment/Service/BroadcastReceiver/Worker
— anything Android itself instantiates, so it can't take constructor params and needs field
injection): pick the right base class for the module:

| Old Dagger base | New Metro base | Where it lives |
|---|---|---|
| `DaggerAppCompatActivity` | `MetroAppCompatActivity` | `app.aaps.core.ui.compose` (`:core:ui`) |
| `DaggerService` | `MetroService` | `app.aaps.core.objects.workflow` (`:core:objects`) |
| `DaggerBroadcastReceiver` | `MetroBroadcastReceiver` | `app.aaps.core.objects.workflow` (`:core:objects`) |
| `DaggerFragment` | *(no shared base — no Fragment/DaggerFragment remained anywhere in the tree after this session; if you hit one, call `context.injectMetroMembers(this)` in `onAttach(context)` yourself)* | — |

A module without a `:core:objects`/`:core:ui` dependency (e.g. `pump/apex`, `wear`) defines its
own one-line equivalents instead — check for an existing `di/XxxMetroEntryPoints.kt` or similar
in that module first (e.g. `wear`'s `WearMetroActivity`/`WearMetroService` in
`wear/src/main/kotlin/app/aaps/wear/di/WearMetroEntryPoints.kt`) before assuming you need to add
one.

For a plain `@Inject constructor` service that Android itself constructs via `Intent`/`bindService`
(not Metro), keep the class body's field-injection pattern, just switch the base and the
`@Inject` import:
```kotlin
class FooService : MetroService(), SomeCallback {
    @Inject lateinit var aapsLogger: AAPSLogger
    ...
}
```

Then **register it** in the module's `di/XxxMemberInjectors.kt` (create one if it doesn't exist —
copy an already-converted sibling module's, e.g. `pump/danars/di/DanaRSMemberInjectors.kt`):
```kotlin
@ContributesTo(AppScope::class)
@BindingContainer
object FooMemberInjectors {
    @Provides
    @FeatureMemberInjectors
    @IntoMap
    @ClassKey(FooService::class)
    fun bindFooService(injector: MembersInjector<FooService>): MembersInjector<*> = injector
}
```
One `@Provides` block per Android-constructed class in the module. Classes that are
constructor-injected (section 1) do **not** need an entry here — Metro fills their fields itself
at construction time; this map is only for classes Metro doesn't construct.

**6. `Fragment`/`Activity` with no shared Metro base in this module**: extend the plain
Android class (`androidx.fragment.app.Fragment`, not `DaggerFragment`) and inject manually:
```kotlin
class FooFragment : Fragment() {
    @Inject lateinit var rh: ResourceHelper

    override fun onAttach(context: Context) {
        context.injectMetroMembers(this)   // import app.aaps.core.interfaces.di.injectMetroMembers
        super.onAttach(context)             // inject BEFORE super, matching MetroAppCompatActivity/MetroService's own ordering
    }
    ...
}
```
Still needs a `@ClassKey(FooFragment::class)` entry in the module's `MemberInjectors.kt`.

## The `rh` shadowing bug (worth its own note — it's subtle and recurring)

`PumpPluginBase`/`PluginBaseWithPreferences` declare `open val rh: TextResolver` (KMP-portable —
`TextResolver` only has `gs(TextRef)`, not `gs(Int)`). A subclass constructor parameter named
`rh: ResourceHelper` (Android-only, has both `gs(TextRef)` **and** `gs(Int)`) that is **not**
marked `override val` does not override that property — it only shadows it inside the primary
constructor / property initializers. Everywhere else in the class body (every regular method),
`rh` resolves to the *base class's* `TextResolver`-typed property, so `rh.gs(R.string.x)` (an
`Int`) fails to compile with "actual type is 'Int', but 'TextRef' was expected" — but only at
whichever call site happens to pass a raw `Int`, which is why this can sit undetected for a
while. Fix: `override val rh: ResourceHelper` in the constructor. Check every plugin that fell
out of this merge for this — it was found and fixed in `LumipodPumpPlugin`, `MedLinkPumpPlugin`,
and `ApexCnPumpPlugin`; `ApexPumpPlugin` already had it right.

## String constants — where to find the right one

Fork code from before the TextRef migration used `titleResId = R.string.x` / `rh.gs(R.string.x)`.
Post-migration, every module with string resources has a Gradle-generated `XxxStrings` object
(e.g. `CoreUiStrings`, `InterfacesStrings`, `ApsStrings`, `AutomationStrings`, `UiStrings`,
`SyncStrings`, `KeysStrings`) with one `val` per string resource, typed `TextRef`. Generated
files live under `<module>/build/generated/<name>Strings/common/.../XxxStrings.kt` — read that
file (or `grep -n "val your_string_key" <that path>`) to find the exact constant name and which
module's `Strings` object owns it; import and use `XxxStrings.your_string_key` directly rather
than wrapping the resource id, when the string lives in a module that has this generation set up.
If the module has no `Strings` generation at all (older Android-only driver modules — check for
a `generateXxxStrings` task in its `build.gradle.kts`), use the escape hatch instead:
`TextRef.AndroidRes(R.string.x)` (and `TextRef.AndroidRes(R.string.x, args)` for a formatted
string) — this is what all four pump drivers use, since none of them have string-generation
infrastructure.

## Known gaps — start here

This session verified, by actually compiling:
- `:app:assembleFullRelease` (flavor `full`) — green
- `:app:assembleAapsclientRelease` — green
- `:wear:assembleAapsclientRelease` — green
- Every module transitively required by those three: `pump/apex`, `pump/apex-cn`,
  `pump/lumipod`, `pump/medlink`, `plugins/aps`, `plugins/automation`,
  `plugins/automation-state`, `plugins/period-calendar`, `implementation`, `ui`, `database/impl`,
  `plugins/sync`, `core/interfaces` (`PeriodCalendar` relocation), `wear`.
- Unit test *compilation* (not execution) for the four pump driver modules
  (`compileDebugUnitTestKotlin`) — green.

**Not yet done — the next agent should treat these as the actual task list, roughly in order of
likely payoff:**

1. **Run the test suites**, not just compile them. `./gradlew :pump:apex:testDebugUnitTest` etc.
   — and the `androidHostTest`/`commonTest`/`iosTest` suites for every module touched this
   session. Compiling proves the shapes line up; it says nothing about behavior.
2. **Build the other flavors**: `pumpcontrol`, `aapsclient2`, `aapsclient3` for `:app`, and the
   matching ones for `:wear`. Only `full` and `aapsclient` were exercised. Flavor-specific source
   sets (if any) are completely unverified.
3. **iOS target**: `plugins/aps`'s `iosMain`/`iosTest` source sets were given real actuals
   (`StepService`, `PhoneMovementDetector`) but were **never compiled** — this session only ran
   Android-side (`compileAndroidMain`) tasks. Run `./gradlew :plugins:aps:compileIosArm64MainKotlinMetadata`
   (or the equivalent for whatever iOS compile task applies) and the `ios/` Xcode project itself
   (`ios/app/AAPSClient.xcodeproj`, via `xcodebuild`) to see whether the KMP framework build
   (`:ios:shell:linkDebugFrameworkIosArm64` / `IosSimulatorArm64`) still succeeds after this
   session's Android-focused fixes. Given how many "silent until you actually build for that
   target" bugs turned up on the Android side, assume iOS has more.
4. **Desktop/JVM target**: several modules (`plugins/aps`, `core/data`, etc.) declare a `jvm()`
   target too (desktop AAPS?). Never compiled this session either.
5. **A repo-wide sweep for the error patterns in the catalog above**, independent of what
   currently blocks a build — i.e. don't just wait for the next `./gradlew :app:assemble...` to
   surface the next bug one at a time. Useful greps to run across `src/main`, `src/commonMain`,
   `src/androidMain` in every module:
   - `grep -rln "javax\.inject\|dagger\." --include="*.kt" .` — any remaining Dagger import at all
   - `grep -rln "titleResId\|summaryResId" --include="*.kt" .` then manually check each hit isn't
     the legitimate `PreferenceSubScreenDef`/similar secondary-constructor overload (several
     classes genuinely still support an `Int`-based constructor alongside the `TextRef` one — not
     every hit is a bug)
   - `grep -rn "::class\.java" --include="*.kt" .` then check whether each is a real Java-interop
     need (`Intent(context, Foo::class.java)`, `Class<T>`-typed Android API) vs a
     `KClass<T>`-typed AAPS API that got the wrong one
   - `grep -rln "\.toObservable(" --include="*.kt" .`
   - `grep -rln "Provider<" --include="*.kt" .`
6. **Confirm nothing else is a dead duplicate** the way `SceneExecutor`/`BTReceiver`/etc. were.
   The pattern to look for: a class with a short, generic name (`Xxx`) that exists in *two*
   different packages, one of which is `app.aaps.<oldpackage>` and the other
   `app.aaps.implementation.<newpackage>` or a `commonMain`/`androidMain` KMP split — and where
   grepping for the old package's fully-qualified name turns up zero real references (only the
   file's own declaration and maybe a stray KDoc `[Link]`). A generic sweep:
   ```
   comm -12 \
     <(find . -name "*.kt" -not -path "*/build/*" | xargs -I{} basename {} | sort -u) \
     ...
   ```
   is fiddly to get right in one shot — simplest is to eyeball `find . -name "*.kt" -not -path
   "*/build/*" | xargs -n1 basename | sort | uniq -d` for same-named files in different
   directories, then check each pair by hand (most will be legitimate `expect`/`actual` pairs or
   per-platform variants — only investigate ones that aren't).
7. **Re-run `./build-release.sh` end to end** (the `full` flavor) one final time after all of the
   above, since new fixes elsewhere can reveal issues in modules that were previously masked by
   an earlier failure stopping the build before Gradle reached them.

## Guardrails

- Commit in small, logically-scoped commits as you go (one per module or one per closely-related
  group of fixes) — this makes `git bisect`/review tractable, and each release-build retry needs
  a clean tree anyway (see the `isMaster()` guard above).
- Never delete a file without first grepping the *whole* repo for references to it.
- Don't refactor or "improve" anything beyond what's needed to compile — this is a reconciliation
  pass, not a redesign. If a fix reveals a real behavioral bug (not just a compile error — e.g.
  this session found `ActionProfileSwitch.toJSON` silently dropping a field, and
  `ui/widget/glance/WidgetStateLoader.kt`'s age calculation going through a changed
  `computeDiff()` shape), fix the minimum needed for correctness, note it in the commit message,
  and move on — don't use it as a jumping-off point for a broader cleanup.
- Attribution: end commits with `Co-Authored-By: Claude Sonnet 5 <noreply@anthropic.com>`.
