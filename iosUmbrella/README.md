# :iosUmbrella

Builds `PennyWiseKit`, the static framework the iOS app links to reach the
Kotlin Multiplatform modules. It holds the iOS entry points (the Compose root
view controller and platform registration, added with the iOS shell) and
exports what Swift needs.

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

iOS targets only (`pennywise.kmp.base`), so `settings.gradle.kts` includes it
on macOS only. The legacy app still links `:shared`'s `Shared` framework; both build
from the same checkout.

    ./gradlew :iosUmbrella:linkDebugFrameworkIosSimulatorArm64
