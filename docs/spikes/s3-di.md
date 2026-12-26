# Spike S3: Metro, Room KSP and Hilt in one app build

**Question.** Can common (KMP) code use [Metro](https://github.com/ZacSweers/metro)
for dependency injection while the Android app keeps Hilt, Room KSP and
`@HiltWorker` as they are? And does every scoped instance keep exactly one owner?

**Decision: Metro, with Hilt at the boundary.** Koin is not needed. The slice
compiled on Kotlin 2.4.21 with no Metro warnings, first try. A test against the
app's real Hilt component shows a single owner for every scoped instance. The
incremental build cost was too small to see through the noise. One rule
matters: don't turn on Metro's `includeHilt()` in a module that still runs Hilt's
processor. The [wiring pattern](#wiring-pattern-for-the-m8-pilot) below is what
the first pilot feature should copy.

The spike code is on the `spike/m0-4-metro` branch of the haithamassoli/pennywiseai-tracker fork. It is evidence, not for merge.

## Versions

| Piece | Version | Note |
|---|---|---|
| Metro (Gradle plugin, compiler, `runtime`) | 1.6.1 (released 2026-12-02) | latest release at the time |
| `dev.zacsweers.metro:metrox-viewmodel` | 1.6.1 | `MetroViewModelFactory`, `ViewModelGraph` |
| Kotlin | 2.4.21 | |
| KSP | 2.3.13 | Hilt and Room processors |
| AGP | 9.5.0 | built-in Kotlin in `:app`, `com.android.kotlin.multiplatform.library` in the KMP module |
| Gradle | 9.8.2 | |
| Hilt / `androidx.hilt` | 2.60.1 / 1.4.0 | `hilt-work`, `hilt-lifecycle-viewmodel-compose` |
| Room | 3.0.3 (`androidx.room3`) | |
| Lifecycle | 2.11.0 | `lifecycle-viewmodel-savedstate` in commonMain |

### Kotlin 2.4.21 compatibility

Metro is a compiler plugin, so each release supports a fixed range of Kotlin
compilers. Metro's
[compatibility table](https://github.com/ZacSweers/metro/blob/1.6.1/docs/compatibility.md)
lists Kotlin **2.4.20 as supported from Metro 1.2.0 onwards**, and 2.4.20 is in
1.6.1's CI matrix. The table has no 2.4.21 row. For patch releases, Metro
picks the nearest compat implementation *below* the running compiler. So 2.4.21
runs on the `k2420` implementation, which the 1.6.1 compiler jar ships (it
also ships `k230` … `k250`, `k2520_dev_6103`).

What the spike saw on 2.4.21:

- `:app`, `:spikes:di-common` (Android, `iosArm64`, `iosSimulatorArm64`) and both
  test compilations compiled with **no Metro warnings or errors**.
- The commonMain graph test passed on the Android host and on an iOS 27.2
  simulator (`iosSimulatorArm64Test`).

The coupling is real, though. A Kotlin bump can need a Metro bump, much like
KSP. Put Kotlin, KSP and Metro in the same approval-required Renovate group, and
read Metro's compatibility table before each Kotlin upgrade.

## What was built

```
spikes/di-common (KMP: android, iosArm64, iosSimulatorArm64; Metro plugin)
  commonMain
    CategoryCountRepository          interface (the common port)
    CategorySummaryViewModel         @AssistedInject(SavedStateHandle, repository)
      .Factory                       @AssistedFactory + ViewModelAssistedFactory, @ContributesIntoMap(AppScope)
    SpikeViewModelFactory            MetroViewModelFactory, @SingleIn(AppScope), @ContributesBinding
  commonTest
    CommonGraphTest                  a Metro graph built in common code; Android host + iOS simulator

app (Hilt + Room KSP + Metro plugin)
  spike/di/SpikeAppGraph             @DependencyGraph(AppScope) : ViewModelGraph
                                     Factory.create(@Includes hilt: HiltOwnedBindings)
  spike/di/RoomCategoryCountRepository  Metro @Inject @SingleIn(AppScope) @ContributesBinding, takes the real CategoryDao
  spike/di/MetroBridgeModule         Hilt @Module: owns the graph, re-exposes Metro-owned bindings unscoped
  spike/di/CategoryCountSpikeWorker  @HiltWorker that injects the Metro-owned repository
  spike/di/CategorySummarySpike      composable: viewModel(factory = LocalMetroViewModelFactory.current)
  MainActivity                       @Inject MetroViewModelFactory, provides it as a CompositionLocal
  test: MetroHiltSingleOwnerTest     builds the real Hilt SingletonComponent and checks identities
```

All three things the plan asked for compiled together in `:app`'s `standardDebug`
variant: Hilt's KSP processor, Room's KSP processor and Metro's FIR/IR plugin.

- **Common ViewModel with `SavedStateHandle`.** It lives in commonMain. Metro
  builds it through an assisted factory. The `SavedStateHandle` comes from
  `CreationExtras.createSavedStateHandle()`, the same call Hilt makes.
- **Repository chain.** The chain is Hilt's `PennyWiseDatabase` →
  `CategoryDao` (Room caches it inside the database) →
  `RoomCategoryCountRepository`, which Metro owns → the common ViewModel, built
  by Metro.
- **`@HiltWorker`.** `CategoryCountSpikeWorker` gets the repository Metro owns
  through Hilt's `HiltWorkerFactory`.

Neither framework sees the other's annotations. Metro is applied **without**
interop, so it ignores `javax.inject.Inject` and Dagger annotations. KSP never
sees Metro's generated code, because Metro generates it inside the compiler
after KSP has run. The only crossing points are plain Kotlin calls:
`createGraphFactory<…>()`, graph accessors, and the `@Includes` interface.

## Single ownership

Each scoped instance has exactly one owner. The other side only reads it,
through an unscoped accessor.

| Instance | Owner | How the other side gets it |
|---|---|---|
| `PennyWiseDatabase` | Hilt, `@Singleton` in `DatabaseModule` | Metro reads it from `@Includes HiltOwnedBindings`. Metro has no provider that builds a database |
| `CategoryDao` | Room (cached inside the database) | both sides keep an unscoped `database.categoryDao()` |
| `SpikeAppGraph` (the Metro graph) | Hilt, `@Singleton` in `MetroBridgeModule` | none |
| `CategoryCountRepository` | Metro, `@SingleIn(AppScope)` | Hilt has an unscoped `@Provides` that returns `graph.categoryCountRepository` |
| `MetroViewModelFactory` | Metro, `@SingleIn(AppScope)` | Hilt has an unscoped `@Provides`, which `MainActivity` injects |
| `CategorySummaryViewModel` | the `ViewModelStore` (Activity or nav entry) | built by `MetroViewModelFactory` |
| `CategoryCountSpikeWorker` | WorkManager, through `HiltWorkerFactory` | none |

**Proof.** `MetroHiltSingleOwnerTest` (JVM unit test) builds the app's real
generated component, `DaggerPennyWiseApplication_HiltComponents_SingletonC`, and
reads it through a Hilt `@EntryPoint`. It asserts identity (`assertSame`) for
the following:

- Hilt's database and the database inside the Metro graph, including `categoryDao()`.
- The graph across two Hilt requests.
- The repository from Hilt, from the graph, from two separate common ViewModels,
  and from a worker that `HiltWorkerFactory.createWorker(...)` creates.
- The `MetroViewModelFactory` from Hilt and from the graph.

It also asserts that two ViewModels are different instances. All 4 tests pass.

**Negative control.** The Hilt bridge was changed for one run to build its own
`RoomCategoryCountRepository`, which gives a second owner. 3 of the 4 tests then
failed, as expected, and the change was reverted. So the test does catch double
ownership.

## Build time

The command was `./gradlew :app:compileStandardDebugKotlin --max-workers=2`,
run on a warm daemon after a full build. Each scenario had one untimed warm-up
edit, then 3 timed edits, and the table gives the median. The shell's wall
clock was used, including Gradle configuration (no configuration cache).
"main" is `e676ea77b` without Metro. "spike" is that commit plus this spike. The
machine (8 cores, 24 GB) was shared with other agents running Gradle and Xcode
builds, so treat differences under about 5 s as noise. One spike rerun of the
same scenario gave runs of 32.0, 11.7 and 21.5 s.

Two kinds of one-line edit were timed:

- **private**: append `private const val SPIKE_EDIT_MARKER = "<unique>"`. This
  changes the file's bytecode but not its ABI.
- **ABI**: append a new public top-level `fun spikeEditMarker<n>(): Int`.
  Downstream modules see this as an ABI change.

| Edit | File | main (s) | spike (s) | Tasks that ran (spike) |
|---|---|---|---|---|
| (a) private | common VM, `spikes/di-common/…/CategorySummaryViewModel.kt` | n/a | **1.2** (1.3, 1.2, 1.2) | `di-common` compile only. `:app` was up to date because the compile jar didn't change |
| (a) ABI | common VM | n/a | **6.5** (9.2, 6.5, 5.3) | `di-common` compile, `:app` KSP, `:app` compile (Metro graph regenerated) |
| (a′) private | `:shared` commonMain `Tags.kt`, the nearest equivalent on main | 27.5 (31.4, 27.5, 20.9) | 24.1 (24.1, 20.7, 34.0) | `:shared` KSP and compile, `:app` KSP and compile |
| (a′) ABI | `:shared` `Tags.kt` | 20.4 (18.9, 20.4, 21.5) | 21.4 (20.9, 21.4, 24.6) | same |
| (b) private | unrelated app file, `utils/ShakeDetector.kt` | 6.9 (10.5, 6.9, 6.1); rerun 7.0 (7.0, 7.0, 7.1) | 5.9 (5.2, 6.0, 5.9); rerun 21.5 (32.0, 11.7, 21.5) | `:app` KSP and compile |
| (b) ABI | `utils/ShakeDetector.kt` | 10.9 (22.6, 10.9, 8.6) | 9.4 (6.2, 9.4, 10.2) | `:app` KSP and compile |

What the numbers show:

- **No Metro cost is visible at this size.** Edits to unrelated app files and to
  `:shared` cost the same with and without the Metro plugin on `:app`.
- **An ABI change in a Metro-wired common module stays cheap.** The 6.5 s figure
  covers `di-common` plus `:app` KSP and compile, including graph regeneration.
  A body-only change doesn't recompile `:app` at all.
- **Hilt's KSP pass on `:app` costs the same as before.** It reruns on every
  `:app` edit, as it does on main.
- **Caveat:** the spike graph is tiny, about 10 bindings. Re-measure in M8 as the
  graph grows. Metro 1.6.1's release notes report graph-extension compile time
  dropping from 43.5 s to 3.2 s on a 58-class test graph, so large graphs are an
  area the project is still actively speeding up.

## Friction found

1. **`includeHilt()` doesn't work in a module that also runs Hilt's processor.**
   Turning it on in `:app` failed with 14 errors: `@Binds declarations may not
   have scopes`. They come from `LlmModule`, `PreferencesModule` (9),
   `RuleModule` and `BillingModule` (3). Dagger accepts `@Singleton @Binds`;
   Metro rejects it. `includeHilt()` also makes Metro treat every
   `javax.inject.Inject` class as its own. The fix is to use Metro's own
   annotations and connect the graphs with `@Includes`. That is Metro's documented
   "interop at the component/graph level" route. Keep `includeHilt()` for the
   end state, once the Hilt compiler is gone. Moving those 14 scopes from
   `@Binds` onto the implementation classes is then part of that migration.
2. **Risk of a second database (from Metro's docs, not tested).** A Metro
   `@DependencyGraph(Singleton::class)` with `includeHilt()` merges every
   `@InstallIn(SingletonComponent::class)` module, including `DatabaseModule`. The
   graph would then build a second `PennyWiseDatabase` on the same file. Rule:
   while Hilt owns the Android graph, Metro graphs use `AppScope` and **never**
   merge Hilt modules. Hilt-owned instances reach Metro only through the
   `HiltOwnedBindings` interface.
3. **Same simple names in two frameworks.** `Inject`, `AssistedInject`, `Assisted`
   and `AssistedFactory` exist in both `dev.zacsweers.metro` and
   `javax.inject`/`dagger.assisted`. The import decides which framework owns a
   class. Picking the wrong one should fail at compile time as a missing
   binding; the spike didn't try this. Keep Metro code in KMP modules and in
   one bridge package in `:app`.
4. **The plugin applies to a whole module.** `:app` can't apply Metro to
   `standard` alone, so `fdroid` gets it too. That's harmless, because Metro
   only touches code that uses its annotations.
5. **Dependencies.** Metro publishes `-jvm` artifacts, which Android consumes.
   `metrox-viewmodel` adds `org.jetbrains.androidx.lifecycle:lifecycle-viewmodel:2.11.0`,
   which resolves to the androidx artifacts on Android. Diffing `:app`'s
   `standardReleaseRuntimeClasspath` against main shows only additions: Metro
   `runtime`, `metrox-viewmodel` and that lifecycle redirect. No androidx or
   Kotlin version changed.
6. **No `hiltViewModel()` for Metro ViewModels.** A screen calls
   `viewModel(factory = LocalMetroViewModelFactory.current)`. The
   `ViewModelStoreOwner` (Activity or Navigation 3 entry) still scopes the
   ViewModel. Metro's `metrox-viewmodel-compose` has a ready-made
   `metroViewModel()`, which the spike skipped to keep dependencies small.
7. **Not yet run on a device.** The composable is compiled but not placed in
   the UI. The unit test calls the assisted factory's manual
   `create(SavedStateHandle)`. The Android `create(CreationExtras)` →
   `createSavedStateHandle()` path is the standard lifecycle API, but the spike
   didn't exercise it end to end. The M8 pilot should cover it with an
   on-device check, including process death.
8. **Pre-existing problem, not Metro.** In a fresh worktree, the very first
   `:app` compile failed in `:shared:compileAndroidMain` with
   `NO_ACTUAL_FOR_EXPECT` for `SharedDatabaseConstructor`.
   `:shared:kspAndroidMain` had finished but generated nothing. Running
   `./gradlew :shared:kspAndroidMain --rerun` fixed it. This happens on main
   too.
9. **The package-edge guard needs Metro code in `di/`.** On the spike branch,
   `./init.sh app` passed formatting, the compile (with configuration cache) and
   3,530 of 3,531 `:app` unit tests. The one failure was `PackageEdgeRatchetTest`,
   which flagged two new edges: `(root) -> spike` and `spike -> data`.
   `:core:designsystem`, `:feature:*` and `:shared` tests passed when run
   separately. Nothing else regressed. In the pilot, put the graph, the bridge
   module and `HiltOwnedBindings` in `di/` (`di -> data` and `di -> (root)` are
   already allowed). Put the `CompositionLocal` where `(root)` may depend on it,
   such as `ui/` or `navigation/`.

## Why not Koin

Koin was the fallback in case Metro couldn't coexist with Hilt and Room KSP on
Kotlin 2.4.21. Metro coexisted, so Koin wasn't tried. Metro also keeps what Hilt
gives today:

- Missing or duplicate bindings fail the build. With Koin they fail at runtime,
  unless you add its separate compiler plugin or `verify()` tests.
- The assisted-factory and `@Inject` style matches the ~56 `@HiltViewModel`
  classes, so porting them is mostly a mechanical rewrite.

## Wiring pattern for the M8 pilot

1. **Common code (KMP feature module, Metro plugin, no interop).** Repositories
   are common interfaces or `@Inject` classes. ViewModels use assisted
   injection for `SavedStateHandle`:

   ```kotlin
   @AssistedInject
   class FooViewModel(
       @Assisted private val savedStateHandle: SavedStateHandle,
       private val repository: FooRepository,
   ) : ViewModel() {
       @AssistedFactory
       @ViewModelAssistedFactoryKey(FooViewModel::class)
       @ContributesIntoMap(AppScope::class)
       fun interface Factory : ViewModelAssistedFactory {
           override fun create(extras: CreationExtras): FooViewModel = create(extras.createSavedStateHandle())
           fun create(@Assisted savedStateHandle: SavedStateHandle): FooViewModel
       }
   }
   ```

   ViewModels without saved state use `@Inject @ViewModelKey @ContributesIntoMap(AppScope::class)`.
   Add one `MetroViewModelFactory` subclass (`@SingleIn(AppScope)
   @ContributesBinding`) per app, in common code.

2. **The Android graph (`:app`, Metro plugin, no interop).** It receives
   Hilt-owned instances through one interface, so every crossing is listed in
   one place:

   ```kotlin
   @DependencyGraph(AppScope::class)
   interface AppMetroGraph : ViewModelGraph {
       val fooRepository: FooRepository // only what Hilt needs back

       @DependencyGraph.Factory
       fun interface Factory {
           fun create(@Includes hilt: HiltOwnedBindings): AppMetroGraph
       }
   }

   interface HiltOwnedBindings { // Hilt owns these; Metro never builds them
       val database: PennyWiseDatabase
   }
   ```

   Android implementations of common ports (DAO-backed repositories) are Metro
   `@Inject @SingleIn(AppScope) @ContributesBinding` classes in `:app` until
   the DAOs move to commonMain (S4).

3. **The Hilt bridge (`:app`).** Hilt owns the graph. Anything read back from the
   graph stays **unscoped** on the Hilt side:

   ```kotlin
   @Module @InstallIn(SingletonComponent::class)
   object MetroBridgeModule {
       @Provides @Singleton
       fun graph(hilt: HiltOwnedBindingsImpl): AppMetroGraph =
           createGraphFactory<AppMetroGraph.Factory>().create(hilt)

       @Provides fun fooRepository(g: AppMetroGraph): FooRepository = g.fooRepository
       @Provides fun viewModelFactory(g: AppMetroGraph): MetroViewModelFactory = g.metroViewModelFactory
   }

   class HiltOwnedBindingsImpl @Inject constructor(
       override val database: PennyWiseDatabase,
   ) : HiltOwnedBindings
   ```

4. **UI.** `MainActivity` gets `MetroViewModelFactory` injected and provides it in
   a `CompositionLocal`. Screens call `viewModel(factory = LocalMetroViewModelFactory.current)`
   (or `metroViewModel()` from `metrox-viewmodel-compose`). Hilt keeps owning
   the Activity, the nav entries' stores, workers, receivers and Glance.

5. **Guard rails.**
   - Keep a single-owner test like `MetroHiltSingleOwnerTest` for every binding
     that crosses the boundary.
   - Keep the Metro wiring in `di/` so `PackageEdgeRatchetTest` stays green.
   - Don't enable `includeHilt()` while `hilt-android-compiler` runs in the same
     module.
   - Never give Metro a provider for a type in `HiltOwnedBindings`.
   - Keep Kotlin, KSP and Metro in one Renovate group.

## How to reproduce

On `spike/m0-4-metro`:

```sh
./gradlew :spikes:di-common:testAndroidHostTest :spikes:di-common:iosSimulatorArm64Test --max-workers=2
./gradlew :app:testStandardDebugUnitTest --tests 'com.pennywiseai.tracker.spike.di.*' --max-workers=2
```

Timing script: each run appends a unique one-line edit to the file, runs
`./gradlew :app:compileStandardDebugKotlin --max-workers=2`, records the wall
time, and restores the file afterward.
