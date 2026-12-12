---
status: proposed
---

# Minimum iOS 26, built with the iOS 27.2 SDK

Every target in `iosApp/iosApp.xcodeproj` sets `IPHONEOS_DEPLOYMENT_TARGET = 16.0`. Keeping iOS 16 would give the new app two visual code paths: Liquid Glass for the tab bar, Ask, the docked action and `UISwitch` on iOS 26 and later, and the standard bar and switch on 16–25. The iOS app has no users yet ([ADR-0004](0004-one-kmp-codebase-with-compose-multiplatform.md)), so a higher minimum strands nobody.

We set the minimum to **iOS 26.0** on every target and build with the **iOS 27.2 SDK** (Xcode 27.2, [ADR-0013](0013-latest-stable-toolchain.md)). One code path gets:

- the glass tab bar, glass buttons and glass `UISwitch` on every device, with no pre-26 fallbacks
- the `UITab`-era UIKit APIs
- Foundation Models, subject to the device's Apple Intelligence eligibility
- Xcode 27's debugging and Instruments support, which needs iOS 17 or later

The 27 SDK requires a launch screen; `UILaunchScreen` is already in `Info.plist`.

## Rejected alternatives

- **Keep iOS 16.** Two visual code paths and older APIs, for no users.
- **iOS 27.** Newer than any API this program needs, and it leaves out iPhones that haven't updated from 26. Apple supports 27 on the same iPhones as 26.

## Consequences

- Performance budgets are measured on the oldest iPhone that runs iOS 26 (iPhone 11 class) and a current iPhone (ADR-0004).
- Open question Q8: the maintainer can still choose 27 over 26. This ADR picks 26 (same APIs, and it includes iPhones not yet updated to 27). Choosing 27 changes only the deployment target. iOS 27 runs on the same iPhones as 26 (iPhone 11 and later, iPhone SE 2nd generation and later), so the oldest test device stays the same.
- Revisit only if reaching older iPhones becomes a goal.
