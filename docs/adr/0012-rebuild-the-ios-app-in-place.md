---
status: proposed
---

# Rebuild the iOS app in place

The SwiftUI app in `iosApp/` is published under the bundle ID `com.pennywiseai.iosApp`, with a widget extension and a Share extension. Its project dates from Xcode 14 (`objectVersion = 56`), uses Swift 5 language mode and an iOS 16 minimum, and links the `Shared` framework from `:shared`. A parallel app with its own bundle ID would let the new app install beside the old one and give it a migration release, but that protects existing users and their data, and the iOS app has none ([ADR-0004](0004-one-kmp-codebase-with-compose-multiplatform.md)).

We build the new app **in place** in `iosApp`, under the production bundle ID.

- **Freeze the legacy app.** Its SwiftUI sources (`Screens/`, `ViewModels/`, `Components/`, `Theme/`, and the Swift logic in `Extensions/` and `App/`) move to `iosApp/Legacy/`, outside every target, as a read-only porting reference. From M1, the legacy app and `:shared` get no fixes or features and don't have to keep building.
- **New project.** Created with Xcode 27.2 in its JSON `.xcproj` format with folder-synchronized groups, iOS 26 minimum ([ADR-0011](0011-minimum-ios-26-built-with-the-ios-27-2-sdk.md)) and Swift 6 language mode ([ADR-0013](0013-latest-stable-toolchain.md)). Targets: the app, widgets, the Share extension and tests. The app keeps `com.pennywiseai.iosApp`. The App Group and extension IDs may be renamed freely.
- **Framework.** A build phase runs `./gradlew :iosUmbrella:embedAndSignAppleFrameworkForXcode`. The umbrella framework replaces `Shared` for the new app.
- **Distribution.** Internal TestFlight builds during development. One App Store release at parity replaces the current listing's binary, as a new version of the same App Store record. There is no data migration and nothing to roll back to.
- **CI.** `ios-tests.yml` builds and tests the new project, and drops the legacy `xcodebuild test` and the `:shared` Native tests. parser-core's Native tests (`IosParityTest`) stay.

## Rejected alternatives

- **A parallel "Next" app with its own bundle ID, App Group and extensions, then a migration release.** Only needed to protect existing users and their data. It would also need upgrade rehearsals over the store app and a forward-only migration, none of which has a purpose without users.
- **Keep the legacy app building and fixed until parity.** Engineering time spent on an app no one uses, and every fix would delay the port.
- **Upgrade the existing project file in place.** The Xcode 14-era groups would carry over, and the legacy targets reference sources that are about to move out.

## Consequences

- `iosApp/Legacy/` and `:shared` are deleted once the porting inventory has no open rows (M5). Until then, nothing builds them.
- Shortcuts, widgets, notifications, the URL scheme and the App Group are designed from Android's feature set; none of them keeps compatibility with the legacy app.
- The App Store listing changes its screenshots and metadata to the Android look at release, and stays free with no in-app purchases.
