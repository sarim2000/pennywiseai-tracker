---
status: proposed
---

# One KMP codebase with Compose Multiplatform and native iOS chrome

PennyWise is three codebases. The Android app (`app/`) has its own Room database (v75, `BigDecimal` amounts) and Compose UI. The Kotlin `shared/` module is used only by iOS and has a second Room database (v22, `Long` minor units, one file per profile) behind a wide `PennyWiseSharedFacade`. The SwiftUI app (`iosApp/`) re-implements formatting, analytics, budgets, insights, backup, CSV/XLSX, PWENC crypto and AI tools in Swift. Rules, budgets, recurring detection, statements, SMS import and backup exist two or three times. [ios-parity-roadmap.md](../ios-parity-roadmap.md) chose to share business rules and keep platform persistence and native UI. Most of the duplication comes from that choice, so this ADR supersedes it.

We will build one Kotlin Multiplatform codebase. Both apps run the same database, repositories, domain logic, ViewModels and Compose UI. The work is strangler-style: Android keeps shipping from `main`. The iOS app has no users yet, so the new iOS app is built in place and replaces the SwiftUI app in one App Store release at parity, with no data migration and no compatibility with today's Shortcuts, widgets or notifications.

## Decision

- **iOS UI is Compose Multiplatform 1.13 or later** (JetBrains `material3` 1.13.0, which tracks AndroidX Material3 1.5.0). The Android Compose BOM doesn't select the iOS artifacts, so versions are pinned in a dependency matrix. CMP 1.13 needs `compileSdk` 37.1 (today: 37), and that bump ships as its own PR before any module conversion.
- **The tab bar is a native overlay.** A standalone `UITabBar` sits as a sibling view over one full-screen `ComposeUIViewController`. Per-tab back stacks stay in shared Navigation 3. Ask and the tab's docked action are separate glass `UIButton`s in the same overlay. A hit-test-passthrough `UITabBarController` is the fallback if spike S1 finds a gap.
- **Interop stays narrow.** Swift calls only the entry points of one umbrella framework and implements `core/platform` interfaces. No SKIE unless an adapter needs Flows. No wide Swift-facing facades.
- **The iOS minimum is 26.0**, built with the iOS 27.2 SDK ([ADR-0011](0011-minimum-ios-26-built-with-the-ios-27-2-sdk.md)). Liquid Glass is on every supported device, so there are no pre-26 fallback paths.
- **The new app is built in place** in `iosApp` with the production bundle ID `com.pennywiseai.iosApp` ([ADR-0012](0012-rebuild-the-ios-app-in-place.md)). The legacy SwiftUI app and `:shared` are frozen from M1, kept as a porting reference, and deleted once ported. Development ships to internal TestFlight. One App Store release at parity replaces the current listing's binary. There is no data migration and no rollback constraint.
- **Every tool and library is on its latest stable release** ([ADR-0013](0013-latest-stable-toolchain.md)).
- **iOS mirrors Android's product.** Confirmed by the maintainer on 2026-12-04:
  - Nothing is Pro on iPhone. iOS has no paywall or Pro UI, and every feature is unlocked, like Android's always-entitled `fdroid` flavor.
  - The default palette is Blue Owl. iOS offers the same themes as Android (Blue Owl, Rosé Pine with its 12 accents, the 13 fixed palettes, AMOLED and the font choices) minus Dynamic (Material You), which iOS has no equivalent for.
  - The tabs, Ask with the owl mascot, and Settings behind the profile avatar are Android's.

### iOS native allowlist

Everything else follows Android: top bars, sheets, dialogs, chips, cards, charts, lists, typography, colours and motion. A new native exception needs a row here and maintainer sign-off.

| Surface | iOS rendering |
|---|---|
| Bottom tab bar: Home · Transactions · Plan · Insights, with Android's tabs, order, labels and hide-a-tab setting | Native `UITabBar` overlaid on the Compose root, in Liquid Glass |
| Ask (chat) | A separate native glass button at the trailing end of the bar (`UIButton.Configuration.glass()`), holding the same owl mascot Android draws in its Ask squircle. The image is generated from the mascot's Compose vector, so there is one source. Selected (Ask open), it uses `.prominentGlass()` tinted with the theme's `primary`. Not `UISearchTab`, which brings search semantics Ask doesn't have |
| The tab's docked primary action (Add, Add budget, Add bill, New goal) | A smaller `.prominentGlass()` button stacked above Ask, as on Android. With Ask hidden, it takes Ask's slot |
| Switches | `PennyWiseSwitch` expect/actual: M3 `Switch` on Android, `UISwitch` in `UIKitView` on iOS |
| Share sheet, document and photo pickers, QuickLook, Mail | System controllers presented through `core/platform` |
| Face ID / passcode, notification permission, Shortcuts setup | System |
| Text input, caret, selection menu | CMP's native iOS text input |

### Invariants for every PR in the program

1. Android ships from `main` with no user-visible regression and no rewrite of existing Android data. Moving the database keeps its logical schema, file path and identity. The only Android schema changes are additive migrations that make room for iOS-only features the program keeps ([ADR-0005](0005-android-schema-is-canonical.md)). Both flavors (`standard`, `fdroid`) assemble.
2. The AGENTS.md hard constraints move with the code, and so do their guard tests (`CurrencyFormatterTest`, `BackupSchemaGuardTest`, `StringPlaceholderParityTest`, migration tests).
3. Persisted names never change: Room tables and columns, DataStore keys, backup field names, enums stored by name, WorkManager worker class names, and widget, tile and listener component names (ADR-0003). Classes bound to those names are wrapped, not moved.
4. One concern per PR. Each compiles and passes `./init.sh`. Moves are mechanical and kept apart from refactors.
5. `commonMain` imports no `android.*`, no `R` and no `java.*` except through the `core/decimal` actuals. An extended Konsist `ArchitectureTest` enforces it.
6. The legacy iOS app and `:shared` are frozen. No fixes or features go into them; everything new lands in common code.

## Performance budgets

Measured on release builds with the same synthetic ledger. Devices: the oldest iPhone that runs iOS 26 (iPhone 11 class) and a current iPhone, plus the API 26 AVD and a current Android phone. The baseline numbers are recorded in `docs/perf-baselines.md` (M0.6).

| Metric | Budget |
|---|---|
| iOS cold start | At most the legacy SwiftUI app's time + 20% |
| Transactions scroll, 10k rows | Hitch rate no worse than the Android app on comparable hardware |
| Thinned download size | At most 20 MB larger than the legacy SwiftUI app |

A miss blocks the App Store release unless the maintainer approves a new baseline.

## Rejected alternatives

- **SwiftUI restyled to look like Material.** Every feature is still built twice, and the two UIs drift apart permanently.
- **All of iOS in Compose, with imitated glass.** Liquid Glass is a system material Compose can't draw, and the maintainer wants the real one for tabs and switches.
- **SwiftUI `TabView` and `NavigationStack` with one Compose controller per screen.** Navigation would be split between Swift and Kotlin, back-stack state duplicated, route titles needed in Swift, and `TabView` draws over Compose and takes its touches.
- **Mixing SwiftUI and Compose screens in one build.** That needs two data layers during the transition.
- **A parallel app with its own bundle ID, then a migration release.** It exists only to protect existing users and their data, and the iOS app has none.

## Consequences

- iOS stops getting features in Swift. The legacy app isn't fixed or shipped again; it stays in `iosApp/Legacy/` as a porting reference until the porting inventory is closed.
- `iosApp/` shrinks to the app shell, native chrome, App Intents, WidgetKit, the Share extension and adapters for Apple-only frameworks (Foundation Models, Vision, PDFKit, BackgroundTasks, UserNotifications, LocalAuthentication).
- Shortcuts, widgets, notifications, the URL scheme and the App Group are redesigned from Android's feature set, not kept compatible with the legacy app.
- Every UI PR is checked on both platforms, in light and dark. iOS also gets Arabic RTL and a large Dynamic Type size.
- Kotlin/Native link time joins the iteration loop. UI work happens on Android first, and debug builds link only `iosSimulatorArm64`.
- The details follow in [ADR-0005](0005-android-schema-is-canonical.md) (schema), [ADR-0006](0006-decimal-amounts-in-common-code.md) (amounts), [ADR-0007](0007-kotlinx-datetime-with-byte-identical-storage.md) (dates), [ADR-0008](0008-di-metro-with-hilt-at-the-android-boundary.md) (DI), [ADR-0009](0009-compose-resources-as-the-single-string-source.md) (strings), [ADR-0010](0010-one-database-with-profile-rows-on-both-platforms.md) (profiles), [ADR-0011](0011-minimum-ios-26-built-with-the-ios-27-2-sdk.md) (iOS minimum), [ADR-0012](0012-rebuild-the-ios-app-in-place.md) (in-place rebuild) and [ADR-0013](0013-latest-stable-toolchain.md) (toolchain).
