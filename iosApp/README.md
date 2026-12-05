# iosApp

The iOS app: a thin Swift shell around the shared Compose Multiplatform UI in
`PennyWiseKit` (`:iosUmbrella`), plus the widget and Share extensions. It is
built in place of the SwiftUI app, which is frozen in [`Legacy/`](Legacy/README.md)
as a porting reference.

| Folder | Target | Bundle ID |
|---|---|---|
| `PennyWise/` | App (scheme **PennyWise**) | `com.pennywiseai.iosApp` |
| `PennyWiseWidgets/` | WidgetKit extension, a placeholder for now | `com.pennywiseai.iosApp.PennyWiseWidgets` |
| `PennyWiseShare/` | Share extension, a placeholder for now | `com.pennywiseai.iosApp.PennyWiseShare` |
| `PennyWiseTests/` | Swift Testing tests of the shell, hosted in the app | `com.pennywiseai.iosApp.PennyWiseTests` |

All three products share the App Group `group.com.pennywiseai.iosApp`. Every
target has an iOS 26.0 minimum, runs in the Swift 6 language mode (complete
strict concurrency) and builds for iPhone and iPad.

## The shell

`PennyWise/Shell/RootViewController.swift` hosts `MainViewController(chrome:)`
full-screen and lays the native chrome over it as sibling views: a standalone
`UITabBar` (Home · Transactions · Plan · Insights), the Ask button with the owl
and the tab's docked action. Compose owns navigation, theme and layout
direction and publishes them through `NavChromeBridge`; Swift draws the chrome
and reports taps and the bar's height back. `ChromeOverlayView` passes every
touch outside the controls through to Compose, including the tab bar's strip
around and below its floating platter.

The Ask owl (`AskOwl` in the asset catalog) is generated from Android's
`ic_notification.xml` by `scripts/export-ios-ask-owl.py`; rerun it after the
drawable changes.

## Building

The "Build PennyWiseKit" phase runs
`./gradlew :iosUmbrella:embedAndSignAppleFrameworkForXcode` (with a JDK 21
lookup, as `./init.sh` does), and the app links the static framework with
`-framework PennyWiseKit`.

```bash
xcodebuild test -project iosApp/PennyWise.xcodeproj -scheme PennyWise \
  -destination 'platform=iOS Simulator,name=iPhone 18 Pro' \
  -derivedDataPath "$TMPDIR/pennywise-dd" CODE_SIGNING_ALLOWED=NO
```

The `simulator-verify` skill covers installing and checking the app on a
simulator. `fastlane beta` (in `fastlane/`) archives the same scheme for
internal TestFlight builds.

## Project format

`PennyWise.xcodeproj/project.xcproj` is the JSON project format Xcode 27 writes
(`xcodebuild -convert-project "Xcode Project"` produces it from a
`project.pbxproj`; there is no `project.pbxproj`). The four target folders are
folder-synchronized (`"kind": "folder"`), so adding, moving or deleting a file
needs no project edit: everything in a target's folder is a member, except
the `membership-exceptions` (each target's `Info.plist`; Xcode leaves
entitlements files out by itself). The file is JSON (with trailing commas),
small enough to review and edit by hand; there is no generator to rerun. Keep
it in the form Xcode writes: running `-convert-project "Xcode Project"` on a
copy must leave it unchanged. Open and build it with Xcode 27.2, the version CI
uses.

The target and product `id`s are fixed, readable values; the shared scheme
(`xcshareddata/xcschemes/PennyWise.xcscheme`) refers to them, so keep them when
editing.
