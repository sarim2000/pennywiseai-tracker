# KMP dependency matrix

The versions the Kotlin Multiplatform modules build against, and why they fit
together. On Android, the Compose BOM picks the `androidx.compose.*` versions.
It doesn't select the iOS artifacts, which come from JetBrains (Compose
Multiplatform) under their own versions. These pieces are coupled, so this
table pins them in one place.

**Rules**

- `gradle/libs.versions.toml` is the source of truth for library and plugin
  versions. This file explains it. Change both in the same PR.
- `compileSdk` isn't in the catalog. The build files in its row below declare
  it, and they change together.
- Kotlin, KSP, Compose Multiplatform (`org.jetbrains.compose`,
  `org.jetbrains.androidx.*`) and Metro move together. Renovate holds them for
  approval on the Dependency Dashboard (`renovate.json`, "Kotlin toolchain").
- Every row is the latest stable release that works with the rest, on the
  check date. Alphas, betas and release candidates aren't adopted. Where a
  newer stable release exists but doesn't fit yet (Kotlin 2.5.0, LiteRT-LM
  0.20.x), [Kotlin 2.5](#kotlin-25) says why.
- Before you bump one, read its compatibility source below. Then run
  `./init.sh`, assemble both flavors and link the iOS frameworks. `:shared`
  must keep building, because the Android app uses it. The legacy iOS app is
  frozen: it gets no fixes, and it stops being a CI gate when the rebuilt app
  replaces it (M1.5). Until then a bump has to keep its CI job green.

"Added in M1.2" means the version is chosen here but the catalog entry arrives
with the KMP convention plugins. Checked on 2026-12-04.

## Toolchain

| Component | Version | Used by | Compatibility source | Notes |
|---|---|---|---|---|
| Kotlin (+ compose and serialization compiler plugins) | 2.4.21 | every module | [KMP compatibility guide](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html) | CMP 1.13 is built with 2.4.20 and needs at least 2.4.0 for Kotlin/Native. The guide lists Gradle 7.6.3–9.7.0, AGP 8.5.2–9.3.1 and Xcode 26.4 as tested for 2.4.20–2.4.21. This repo runs newer Gradle, AGP and Xcode (below), and they build cleanly. Konsist (0.18.1) and ktlint each embed their own Kotlin compiler; see the catalog comments. 2.5.0 is out but not adopted yet; see [Kotlin 2.5](#kotlin-25) |
| KSP | 2.3.15 | `app`, `shared`, `feature/*` (Hilt, Room) | [KSP releases](https://github.com/google/ksp/releases) | KSP2 is versioned apart from Kotlin. 2.3.15 needs Kotlin Gradle Plugin 2.2.10 or later and Gradle 8.13 or later |
| Android Gradle Plugin | 9.5.3 | Android and KMP-Android modules (`com.android.kotlin.multiplatform.library`) | [AGP release notes](https://developer.android.com/build/releases/gradle-plugin) | Has the `compileSdk { version = release(37) { minorApiLevel = 1 } }` DSL, both in `android {}` and in KMP `kotlin { android {} }` |
| compileSdk | 37.1 | `app/build.gradle.kts`, `baselineprofile/build.gradle.kts`, `shared/build.gradle.kts`, `build-logic/.../pennywise.android.compose-library.gradle.kts` | [CMP 1.13.0 release notes](https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.13.0) ("`compileSdk` 37.1 is required") | `targetSdk` stays 36 and `minSdk` 26 (CMP 1.13 needs 24 or later). On CI, AGP downloads `platforms;android-37.1` itself, because `setup-android` installs only `platform-tools` |
| Gradle | 9.9.3 | wrapper | [Gradle compatibility matrix](https://docs.gradle.org/current/userguide/compatibility.html) | Runs on JDK 21 (`./init.sh jdk-home`) |
| Xcode | 27.2 (iOS 27.2 SDK) | Kotlin/Native link, the rebuilt `iosApp` | [Xcode support](https://developer.apple.com/support/xcode/), [KMP compatibility guide](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html) | Newer than the guide's tested 26.4; the iOS frameworks link with it. Minimum iOS 26.0, set on every target in the iOS rebuild PR. The legacy app is frozen and doesn't have to build |
| Swift | 6.4 (6.4.2 in Xcode 27.2), Swift 6 language mode | the rebuilt `iosApp` shell, intents, widgets, adapters | [Swift releases](https://www.swift.org/install/) | Complete strict concurrency. Set (`SWIFT_VERSION = 6`) in the iOS rebuild PR; the legacy project still says 5.0. New Swift tests use Swift Testing |

## Compose

| Component | Version | Used by | Compatibility source | Notes |
|---|---|---|---|---|
| Compose Multiplatform Gradle plugin `org.jetbrains.compose` | 1.13.0 | KMP Compose modules (added in M1.2) | [CMP 1.13.0 release notes](https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.13.0), [CMP compatibility](https://kotlinlang.org/docs/multiplatform/compose-compatibility-and-versioning.html) | Apply it together with the Kotlin compose compiler plugin at the Kotlin version |
| `org.jetbrains.compose.runtime:runtime` / `.ui:ui` / `.foundation:foundation` | 1.13.0 | KMP Compose modules (added in M1.2) | same | On Android these resolve to the AndroidX Jetpack Compose artifacts: **1.13.1** with the app's BOM 2026.12.00. See the BOM row |
| `org.jetbrains.compose.material3:material3` | 1.13.0 | KMP Compose modules (added in M1.2) | same | Based on AndroidX material3 **1.5.0**, the same version `app` pins today |
| `org.jetbrains.compose.components:components-resources` | 1.13.0 | `core/resources` (added in M1.2) | same | Compose resources (strings, plurals, drawables, fonts), the single string source (D7) |
| `org.jetbrains.compose.ui:ui-tooling-preview` | 1.13.0 | KMP Compose modules, optional (added in M1.2) | same | `@Preview` in commonMain |
| Material icons | `org.jetbrains.compose.material:material-icons-extended` **1.7.3** (added in M1.2) | ported screens that use `Icons.*` | [CMP-9684](https://youtrack.jetbrains.com/projects/CMP/issues/CMP-9684), [AndroidX icons reference](https://developer.android.com/reference/kotlin/androidx/compose/material/icons/package-summary) | JetBrains no longer publishes this artifact. 1.7.3 is the final version, and Google stopped updating the AndroidX one too. The `Icons.*` API stays source-compatible for ports, and on Android Gradle resolves it to the BOM's AndroidX artifact. Kotlin/Native drops unused icons; check the IPA size (M0.6). Longer term, move to Material Symbols vector drawables in `core/resources` |
| AndroidX Compose BOM | 2026.12.00 | `app`, `core/designsystem`, `feature/*` | [BOM mapping](https://developer.android.com/develop/ui/compose/bom/bom-mapping) | Jetpack Compose **1.13.1** and material3 1.5.0, the AndroidX side of CMP 1.13. So `app` already runs the Compose version a CMP 1.13 module would pull in. Compose 1.13 needs `compileSdk` 37.1, so the BOM moves with that bump |

## Navigation, lifecycle, state

| Component | Version | Used by | Compatibility source | Notes |
|---|---|---|---|---|
| `org.jetbrains.androidx.navigation3:navigation3-ui` | 1.2.0 | `pennywise.kmp.feature`, `core/navigation` (added in M1.2) | [CMP 1.13.0 components](https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.13.0) | The version CMP 1.13.0 ships; `app` uses AndroidX `navigation3` **1.2.2**. On Android the JetBrains artifact resolves to the AndroidX one, so Gradle picks 1.2.2 wherever both meet. `androidx.navigation3:navigation3-runtime` (1.2.2) is published for iOS by AndroidX, so it needs no JetBrains twin |
| `org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose` / `lifecycle-runtime-compose` / `lifecycle-viewmodel-navigation3` | 2.11.0 | `pennywise.kmp.feature` (added in M1.2) | same | The version CMP 1.13.0 ships; `app` uses AndroidX `lifecycle` **2.11.1**, which Gradle picks on Android wherever both meet |
| `org.jetbrains.androidx.savedstate:savedstate` (+ `-compose`) | 1.4.0 | navigation, ViewModels (added in M1.2) | same | Native has no reflection: Navigation 3 needs an explicit `SavedStateConfiguration` with polymorphic `NavKey` serializers |
| `org.jetbrains.androidx.navigationevent:navigationevent-compose` | 1.1.0 | back handling (added in M1.2) | same | Based on AndroidX navigationevent 1.1.1 |

## Data, network, platform

| Component | Version | Used by | Compatibility source | Notes |
|---|---|---|---|---|
| Room (`androidx.room3`) | 3.0.3 | `app`, `shared`, later `core/database` | [Room releases](https://developer.android.com/jetpack/androidx/releases/room) | Room 3 is KMP. KSP runs once per target (`kspAndroid`, `kspIosArm64`, `kspIosSimulatorArm64`). 3.1 is still alpha |
| `androidx.sqlite` (`sqlite-bundled`, `sqlite-framework`) | 2.7.1 | `app`, `shared` | [SQLite releases](https://developer.android.com/jetpack/androidx/releases/sqlite) | 2.7 dropped `iosX64`, so `shared` builds no Intel simulator. Android keeps the framework driver; the bundled driver is iOS (and test) only |
| DataStore (`androidx.datastore:datastore-preferences-core`) | 1.3.0 | `core/datastore` (added in M1.2) | [DataStore releases](https://developer.android.com/jetpack/androidx/releases/datastore) | `-core` is the KMP artifact. `app` already uses `datastore-preferences` 1.3.0 |
| Ktor (`ktor-client-*`) | 3.6.2 | `app` (OkHttp engine), later `core/network` | [Ktor releases](https://github.com/ktorio/ktor/releases) | `ktor-client-darwin` uses the same `ktorVersion` (added in M1.2). 3.6.1 required `kotlinx-datetime` 0.8.0-0.6.x-compat (through `ktor-openapi-schema`); 3.6.2 requires 0.6.2, so the catalog's 0.8.0 wins |
| kotlinx-coroutines | 1.11.0 | all | [releases](https://github.com/Kotlin/kotlinx.coroutines/releases) | Keep 1.11.0 or later (LiteRT-LM, see the catalog comment) |
| kotlinx-serialization-json | 1.13.0 | all | [releases](https://github.com/Kotlin/kotlinx.serialization/releases) | Needs the serialization compiler plugin at the Kotlin version |
| kotlinx-datetime | 0.8.0 | `parser-core` (`api`), `shared` | [releases](https://github.com/Kotlin/kotlinx-datetime/releases) | Common date type behind the `AppDates` layer (D5). Every module and target resolves 0.8.0, not the `-0.6.x-compat` build. `Instant` and `Clock` are `kotlin.time`'s; the `kotlinx.datetime` aliases are deprecated |
| Metro (`dev.zacsweers.metro`) | 1.6.1 (added in M1.2) | `pennywise.kmp.feature`, the common DI graph | [Metro compatibility](https://github.com/ZacSweers/metro/blob/main/docs/compatibility.md), [releases](https://github.com/ZacSweers/metro/releases) | 1.2.0 and later support Kotlin 2.4.20. 2.4.21 has no compat module of its own and uses the 2.4.20 one, the nearest version below it. 1.6.1 also supports Kotlin 2.5.0. Hilt interop (`includeHilt()`) and scoping are proven in spike S3 |
| cryptography-kotlin (`dev.whyoleg.cryptography`) | 0.6.0 (added in M1.2) | `core/backup` (PWENC), transaction hashes | [repository](https://github.com/whyoleg/cryptography-kotlin), [operations by provider](https://whyoleg.github.io/cryptography-kotlin/primitives/operations) | Chosen over hand-written expect/actual crypto. PWENC needs PBKDF2-HMAC-SHA256 and AES-GCM, and hashes need MD5 and SHA-256. On JVM/Android the `jdk` provider calls the same JCA code `app` uses today. On Apple, `cryptokit` supplies AES-GCM and `apple` (CommonCrypto) the rest; `provider-optimal` picks between them. Built with Kotlin 2.3.20, which a 2.4 compiler can consume. Common tests must prove byte-identical output against the JVM before PWENC moves |
| Coil 3 (`io.coil-kt.coil3:coil-compose`) | 3.6.3 | `app`; KMP | [Coil releases](https://github.com/coil-kt/coil/releases) | Built against CMP 1.12.0, which CMP 1.13 runs |
| Haze (`dev.chrisbanes.haze`) | 2.2.0 | `app`, `feature/exchangerates`; KMP | [Haze releases](https://github.com/chrisbanes/haze/releases) | Needs CMP 1.12.2 or later |

## Kotlin 2.5

Kotlin 2.5.0 shipped on 2026-12-02. It moves together with every tool that
reads Kotlin sources or metadata, and each needs a stable release that works
with it first. Checked on 2026-12-04:

| Tool | Stable today | Kotlin 2.5.0 | Source |
|---|---|---|---|
| Konsist | 0.18.1 | **Blocks.** 0.18.1 and the newer 1.0.0-beta.1 both bundle `kotlin-compiler-embeddable` 2.4.21, and Konsist has to match the project's Kotlin (catalog comment). No release, stable or beta, is built against 2.5 | [releases](https://github.com/LemonAppDev/konsist/releases), Maven Central POMs |
| Hilt (Dagger) | 2.61 | **Blocks without a workaround.** It reads metadata with `kotlin-metadata-jvm` 2.3.21, which reads up to 2.4 metadata. Since 2.57 the library is unshaded, so forcing `kotlin-metadata-jvm` 2.5.0 onto the KSP classpath is the known fix. No Dagger release declares 2.5 | [Dagger 2.61](https://github.com/google/dagger/releases/tag/dagger-2.61), [dagger#5190](https://github.com/google/dagger/issues/5190) |
| KSP | 2.3.15 | Not declared. Built with Kotlin 2.4.21's Analysis API; needs KGP 2.2.10 or later, no upper bound stated | [KSP 2.3.15](https://github.com/google/ksp/releases/tag/2.3.15) |
| Metro | 1.6.1 | Supported ("Support Kotlin `2.5.0`") | [changelog](https://github.com/ZacSweers/metro/blob/main/CHANGELOG.md) |
| ktlint | 1.8.0 | Works for 2.4-level syntax. It parses with its own embedded Kotlin 2.2.21, not the project's, so it can't parse syntax new in 2.5 | [releases](https://github.com/pinterest/ktlint/releases) |
| detekt | 1.23.8 | Same as ktlint: syntax only, embedded Kotlin 2.0.21. It's advisory and not part of `./init.sh`. detekt 2.0 is still alpha | [releases](https://github.com/detekt/detekt/releases) |
| LiteRT-LM | 0.19.1 | Ships Kotlin 2.4 metadata, which a 2.5 compiler reads. 0.20.x is held back for another reason: it's Java 25 bytecode, and the unit tests run on JDK 21 (catalog comment) | [releases](https://github.com/google-ai-edge/LiteRT-LM/releases) |

The bump waits until Konsist has a stable release built against 2.5, or the
architecture rules move to a Konsist-free check.
