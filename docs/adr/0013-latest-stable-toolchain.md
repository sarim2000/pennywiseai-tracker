---
status: proposed
---

# Latest stable toolchain on both platforms

The program adds Compose Multiplatform, Metro and a rebuilt iOS project on top of a toolchain that is a few releases behind, and the iOS project still uses Swift 5 language mode. Moving code while also catching up on versions mixes two kinds of risk in one PR.

We use the latest **stable** release of every tool and library. Alphas, betas and release candidates are not adopted; Renovate tracks them. The versions below were checked on 2026-12-04 against Maven Central, Google Maven, services.gradle.org and Apple's Xcode support page. The upgrade (M1.0) lands as several small PRs before any module conversion, and Renovate keeps the versions current afterwards.

**iOS:**

| Item | Today | Target |
|---|---|---|
| Xcode | Project last upgraded with 26.3 (`LastUpgradeCheck = 2630`), CI image `xcode-27` | Xcode 27.2; CI image pinned to 27.2 |
| Swift | `SWIFT_VERSION = 5.0` | Swift 6.4 in Swift 6 language mode, complete strict concurrency |
| SDK and minimum | iOS 26.x SDK, minimum 16.0 | iOS 27.2 SDK, minimum 26.0 ([ADR-0011](0011-minimum-ios-26-built-with-the-ios-27-2-sdk.md)) |
| Project format | `objectVersion = 56` | Xcode 27.2's JSON `.xcproj` with folder-synchronized groups ([ADR-0012](0012-rebuild-the-ios-app-in-place.md)) |
| Tests | XCTest only | Swift Testing for new Swift tests |
| Kotlin → Swift interop | Objective-C export | Objective-C export stays. Swift export and SwiftPM import are Beta in Kotlin 2.5; re-evaluate at Stable |

**Kotlin and Android:**

| Library | Today | Target |
|---|---|---|
| Kotlin | 2.4.21 | 2.5.0 (released 2026-12-02), once its coupled set is stable |
| KSP | 2.3.13 | 2.3.15 |
| Gradle | 9.8.2 | 9.9.3 |
| AGP | 9.5.0 | 9.5.3 |
| Compose BOM | 2026.09.00 | 2026.12.00 |
| Compose Multiplatform (+ JetBrains material3) | — | 1.13.0 (material3 1.13.0 tracks AndroidX 1.5.0) |
| Navigation3 (AndroidX / JetBrains) | 1.2.0 | 1.2.2 / 1.2.0 |
| Lifecycle (AndroidX / JetBrains) | 2.11.0 | 2.11.1 / 2.11.0 |
| Room 3 / sqlite | 3.0.3 / 2.7.1 | Unchanged (3.1 and 2.8 are alphas) |
| DataStore | 1.3.0 | Unchanged |
| kotlinx-serialization | 1.12.0 | 1.13.0 |
| kotlinx-datetime | 0.7.1 (`:app` resolves `0.8.0-0.6.x-compat`) | 0.8.0 everywhere |
| kotlinx-coroutines | 1.11.0 | Unchanged |
| Ktor | 3.6.1 | 3.6.2 |
| Coil 3 | 3.6.3 | Unchanged |
| Haze | 2.1.0 | 2.2.0 |
| Hilt | 2.60.1 | 2.61 |
| Metro (new) | — | 1.6.1 |
| cryptography-kotlin (new) | — | 0.6.0 |
| LiteRT-LM | 0.19.0 | 0.20.1; re-check the Qwen chat-template note in `libs.versions.toml` |
| Konsist | 0.18.1 | 0.18.1 is pinned to Kotlin 2.4.21; the only 2.5-compatible release is `1.0.0-beta.1` |

**The coupled Kotlin set moves together.** Kotlin, KSP, Hilt, Metro, Konsist, and the compilers embedded in ktlint and detekt (plus LiteRT-LM's metadata) must agree on one Kotlin version. Everything else is bumped first. Kotlin 2.5.0 lands as its own PR once each of those has a compatible stable release. Konsist is the known blocker: if it stays on a beta, either wait for the first 2.5.x patch or move the architecture rules off Konsist.

`compileSdk` rises to 37.1, which CMP 1.13 requires, as a standalone PR. `docs/kmp-dependency-matrix.md` records each pinned version with its compatibility source.

## Rejected alternatives

- **Pin today's versions to avoid churn.** CMP 1.13 already forces the SDK bump, and the gap only grows during a program this long.
- **Adopt betas where they unblock something (Kotlin 2.5's Swift export, Konsist 1.0 beta, Room 3.1).** A beta in the coupled set can break every module at once.

## Consequences

- Each upgrade PR assembles both Android flavors, passes `./init.sh`, and links `iosArm64` and `iosSimulatorArm64`. The legacy iOS app is frozen and doesn't have to keep building.
- Renovate puts the coupled set (Kotlin, CMP, Metro, KSP, Hilt) in its approval-required group.
- Remaining Swift (shell, intents, widgets, adapters) is written for Swift 6 strict concurrency from the start.
