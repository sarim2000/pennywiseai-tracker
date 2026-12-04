---
status: proposed
---

# One KMP codebase with Compose Multiplatform and native iOS chrome

PennyWise is three codebases. The Android app (`app/`) has its own Room database (v75, `BigDecimal` amounts) and Compose UI. The Kotlin `shared/` module is used only by iOS and has a second Room database (v22, `Long` minor units, one file per profile) behind a wide `PennyWiseSharedFacade`. The SwiftUI app (`iosApp/`) re-implements formatting, analytics, budgets, insights, backup, CSV/XLSX, PWENC crypto and AI tools in Swift. Rules, budgets, recurring detection, statements, SMS import and backup exist two or three times. [ios-parity-roadmap.md](../ios-parity-roadmap.md) chose to share business rules and keep platform persistence and native UI. Most of the duplication comes from that choice, so this ADR supersedes it.

We will build one Kotlin Multiplatform codebase. Both apps run the same database, repositories, domain logic, ViewModels and Compose UI. The work is strangler-style: Android keeps shipping from `main`, and a parallel iOS app replaces the SwiftUI app in one release once it reaches parity.

## Decision

- **iOS UI is Compose Multiplatform 1.13 or later** (JetBrains `material3` 1.13.0, which tracks AndroidX Material3 1.5.0). The Android Compose BOM doesn't select the iOS artifacts, so versions are pinned in a dependency matrix. CMP 1.13 needs `compileSdk` 37.1 (today: 37), and that bump ships as its own PR before any module conversion.
- **The tab bar is a native overlay.** A standalone `UITabBar` sits as a sibling view over one full-screen `ComposeUIViewController`. Per-tab back stacks stay in shared Navigation 3. Ask and the tab's docked action are separate glass `UIButton`s in the same overlay. A hit-test-passthrough `UITabBarController` is the fallback if spike S1 finds a gap.
- **Interop stays narrow.** Swift calls only the entry points of one umbrella framework and implements `core/platform` interfaces. No SKIE unless an adapter needs Flows. No wide Swift-facing facades.
- **The iOS minimum stays at 16.** Liquid Glass is automatic on iOS 26. iOS 16–25 get the standard bar and switch. Raise the minimum only if a spike shows a concrete need.
- **Rollout uses a separate app first.** Daily builds ("PennyWise Next") use bundle ID `com.pennywiseai.iosApp.next` with their own App Group, extensions and framework, so they install beside the store app. Upgrade rehearsals use signed builds with the production bundle ID over the store app. At parity, one App Store release migrates data and swaps the UI. That release is forward-only: once the new store accepts a write, recovery is a fixed build that reads the new store, never a build that reopens the legacy one. Legacy files are deleted per install, after that install's cutover is verified.

### iOS native allowlist

Everything else follows Android: top bars, sheets, dialogs, chips, cards, charts, lists, typography, colours and motion. A new native exception needs a row here and maintainer sign-off.

| Surface | iOS rendering |
|---|---|
| Bottom tab bar (Home · Transactions · Plan · Insights) | Native `UITabBar` overlaid on the Compose root. Liquid Glass on iOS 26, standard bar on 16–25 |
| Ask and the docked primary action | Native `UIButton.Configuration.glass()` / `.prominentGlass()` tinted with the theme's `primary`. Not `UISearchTab`, which brings search semantics Ask doesn't have |
| Switches | `PennyWiseSwitch` expect/actual: M3 `Switch` on Android, `UISwitch` in `UIKitView` on iOS |
| Share sheet, document and photo pickers, QuickLook, Mail | System controllers presented through `core/platform` |
| Face ID / passcode, notification permission, Shortcuts setup | System |
| Text input, caret, selection menu | CMP's native iOS text input |

### Invariants for every PR in the program

1. Android ships from `main` with no user-visible regression and no rewrite of existing Android data. Moving the database keeps its logical schema, file path and identity. The only Android schema changes are additive migrations that make room for iOS-only data ([ADR-0005](0005-android-schema-is-canonical.md)). Both flavors (`standard`, `fdroid`) assemble.
2. The AGENTS.md hard constraints move with the code, and so do their guard tests (`CurrencyFormatterTest`, `BackupSchemaGuardTest`, `StringPlaceholderParityTest`, migration tests).
3. Persisted names never change: Room tables and columns, DataStore keys, backup field names, enums stored by name, WorkManager worker class names, and widget, tile and listener component names (ADR-0003). Classes bound to those names are wrapped, not moved.
4. One concern per PR. Each compiles and passes `./init.sh`. Moves are mechanical and kept apart from refactors.
5. `commonMain` imports no `android.*`, no `R` and no `java.*` except through the `core/decimal` actuals. An extended Konsist `ArchitectureTest` enforces it.
6. The legacy iOS app keeps working until cutover. Its bug fixes go to legacy code; new features go to shared code only.

## Performance budgets

Measured on release builds with the same synthetic ledger. Devices: an iPhone 11 on the oldest available iOS and a current iPhone. The legacy baseline numbers are recorded in `docs/perf-baselines.md` (M0.6).

| Metric | Budget |
|---|---|
| iOS cold start | At most the legacy app's time + 20% |
| Transactions scroll, 10k rows | Hitch rate no worse than the legacy app |
| Thinned download size | At most 20 MB larger than the legacy app |

A miss blocks the cutover release unless the maintainer approves a new baseline.

## Rejected alternatives

- **SwiftUI restyled to look like Material.** Every feature is still built twice, and the two UIs drift apart permanently.
- **All of iOS in Compose, with imitated glass.** Liquid Glass is a system material Compose can't draw, and the maintainer wants the real one for tabs and switches.
- **SwiftUI `TabView` and `NavigationStack` with one Compose controller per screen.** Navigation would be split between Swift and Kotlin, back-stack state duplicated, route titles needed in Swift, and `TabView` draws over Compose and takes its touches.
- **Mixing SwiftUI and Compose screens in production builds.** That needs two data layers during the transition.
- **A rollback path to the legacy UI.** Impossible once users have written to the new store.

## Consequences

- iOS stops getting new features in Swift. Until cutover, two iOS codebases exist; the legacy one gets fixes only.
- `iosApp/` shrinks to the app shell, native chrome, App Intents, WidgetKit, the Share extension and adapters for Apple-only frameworks (Foundation Models, Vision, PDFKit, BackgroundTasks, UserNotifications, LocalAuthentication).
- Every UI PR is checked on both platforms, in light and dark. iOS also gets Arabic RTL and a large Dynamic Type size.
- Kotlin/Native link time joins the iteration loop. UI work happens on Android first, and debug builds link only `iosSimulatorArm64`.
- Data decisions follow in ADR-0005 (schema), ADR-0006 (amounts), ADR-0007 (dates), ADR-0008 (DI), ADR-0009 (strings) and ADR-0010 (iOS profiles).
