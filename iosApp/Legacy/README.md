# Legacy SwiftUI app (frozen)

The SwiftUI app that shipped as PennyWise for iOS up to 1.2, kept as a
read-only porting reference while its features move to the shared Kotlin code.

- **Not built.** No target, scheme or CI job builds anything in this folder.
  `iosApp.xcodeproj` is the old project, moved here unchanged so it still opens
  for reading; its "Build KMP Framework" phase and framework search paths point
  one level too high now, and nobody needs to fix them.
- **Frozen.** No fixes and no features go in here. New iOS work lands in the
  shared Kotlin modules or in the new app's Swift shell (`iosApp/PennyWise`).
- **Deleted** once the shared code covers what it does (milestones M4/M8 of the
  iOS/Android unification), together with the `:shared` module it links.

| Folder | What it was |
|---|---|
| `iosApp/` | The app: SwiftUI screens, view models, components, theme, Swift business logic, bank logos, avatars, `Localizable.xcstrings` (en, ar) |
| `PennyWiseWidgets/` | The WidgetKit extension |
| `PennyWiseShare/` | The Share extension |
| `iosAppTests/` | Its XCTest suite |
