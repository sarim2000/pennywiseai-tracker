# :iosUmbrella

Builds `PennyWiseKit`, the static framework the iOS app links to reach the
Kotlin Multiplatform modules. It holds the iOS entry points and exports what
Swift needs. It is the iOS composition root, so it renders Compose
Multiplatform UI (`pennywise.kmp.compose-base`).

- **Belongs here:** iOS entry points and the `export(...)` list.
- **Doesn't belong here:** feature, data or UI code (it lives in `core/*` and
  `feature/*`), Swift-facing facades that wrap whole repositories.
- **Swift API:** Swift calls only these entry points and implements the
  `core/platform` interfaces. Export a module only when Swift needs its types,
  and prefer plain Kotlin interfaces over wrappers. No SKIE unless an adapter
  needs Flows.
- **May depend on:** any `core/*` or `feature/*` module.
- **Package:** `com.pennywiseai.ios`
- **Owner:** maintainers

## Entry points

| Kotlin | Swift | What |
|---|---|---|
| `MainViewController(chrome)` | `MainViewControllerKt.MainViewController(chrome:)` | The whole shared UI in one `UIViewController` |
| `NavChromeBridge` | `NavChromeBridge()` | The native tab bar's contract: Compose publishes `NavChromeState` (root tab or none, docked action, Ask, theme `primary` ARGB and dark flag, layout direction, modal up); Swift reports `selectTab(index:)`, `onAsk()`, `onDockedAction()` and `setBottomBarInset(points:)` |
| `NavChromeBridge.observe(onChange:)` | returns `Cancellable` | Main-thread delivery of the current state and every change, until `cancel()` |

`iosApp/PennyWise/Shell/RootViewController.swift` is the one caller.

## Spike code

`com.pennywiseai.ios.spike` is spike S1's UI (`docs/spikes/s1-ios-shell.md`):
a simplified copy of Android's Home skeleton and the rendering checks, on
synthetic data. It is replaced by `core/designsystem`, `core/ui`,
`core/navigation` and the feature modules in M6–M8; don't build on it.

    ./gradlew :iosUmbrella:linkDebugFrameworkIosSimulatorArm64

iOS targets only, so `settings.gradle.kts` includes it on macOS only. The
frozen legacy app (`iosApp/Legacy`) linked `:shared`'s `Shared` framework
instead; nothing builds it any more.
