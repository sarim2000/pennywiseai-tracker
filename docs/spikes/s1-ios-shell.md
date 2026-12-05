# Spike S1: the iOS shell (Compose UI under a native tab bar)

**Question.** Can the iOS app be one full-screen Compose Multiplatform view
controller with a native Liquid Glass `UITabBar`, Ask button and docked action
laid over it as sibling views, with navigation, theme and insets owned by
Kotlin? And do the parts of the Android design that iOS has to render (native
switches in lists, the variable font, blur, Material shapes, Arabic, Dynamic
Type, sheets and text input) hold up?

**Answer: yes, go.** This is the second run, on the rebuilt app
(`iosApp/PennyWise.xcodeproj`, iOS 26.0 minimum, Xcode 27.2, Swift 6 mode)
rather than a side target of the legacy project. On iOS 27.2 and 26.4 the glass
bar refracts the Compose content behind it in light, dark and AMOLED, touches
outside the controls reach Compose (now including the strip below the floating
platter, which the first run left open), Compose sheets and dialogs draw above
the bar, the software keyboard lifts a sheet's fields, and back stacks, theme
and layout direction stay in Kotlin. Findings that need follow-up:

1. **Glass buttons choose their own ink.** `.glass()` and `.prominentGlass()`
   ignore `baseForegroundColor`: content is label-coloured on plain glass and
   white on prominent glass. So the owl is black/white like the unselected tabs,
   not `primary` as on Android, and on Blue Owl dark (`primary` #90CAF9) the
   open Ask button and the docked action are white on light blue, about 1.7:1.
2. **iPad:** the bar is the compact centred platter, but Ask sits about 10 pt
   below its centre line; the S1 offset is tuned for the iPhone bar. Rotation
   was not run.
3. The three fixes from the first run still hold: the `UISwitch` drag gate and
   padded host, and hiding the overlay from VoiceOver while a sheet is up.

Runs: iPhone 18 Pro simulator (iOS 27.2), iPhone 17 simulator (iOS 26.4, the
26.x runtime installed for this run), iPad Pro 11-inch (M5) simulator (iOS
27.2). Simulator frame times are indicative only.

## What was built

| Piece | Where |
|---|---|
| `MainViewController(chrome)`, the whole Compose UI in one controller | `iosUmbrella/src/iosMain/.../MainViewController.kt` |
| `NavChromeBridge`: `StateFlow<RootTab?>` (null on pushed screens hides the bar), docked action, Ask visible / Ask open, theme `primary` ARGB and the app's own dark flag, layout direction, modal flag; `selectTab`, `onAsk`, `onDockedAction`, `setBottomBarInset`; `observe(onChange): Cancellable` on the main thread | `iosUmbrella/src/iosMain/.../NavChromeBridge.kt` |
| Spike screens (package `com.pennywiseai.ios.spike`), now the app's placeholder content and labelled "Preview · sample data": Home skeleton copy on synthetic INR/USD/AED data, four tabs with their own Navigation 3 back stacks, a pushed detail, Ask, a Settings list of 100 `UISwitch` rows with sticky headers and a frame-time recorder, an add-transaction `ModalBottomSheet`, a dialog, and the rendering checks. Theme: System, Light, Dark, AMOLED; an Ask toggle mirrors Android's hide-Ask setting | `iosUmbrella/src/iosMain/.../spike/` |
| The app's shell: `RootViewController` hosting the Compose controller as a child, and `ChromeOverlayView` with a standalone `UITabBar` (D2), the Ask glass button with the owl, and the docked action as a smaller prominent-glass button above it (in Ask's slot when Ask is hidden). iOS 26+ only: no pre-26 code path | `iosApp/PennyWise/Shell/` |
| The owl: Android's `ic_notification.xml` path exported to an SVG template image | `scripts/export-ios-ask-owl.py` → `iosApp/PennyWise/Assets.xcassets/AskOwl.imageset` |

Launch arguments `-pwTheme light|dark|amoled`, `-pwRtl YES` and
`-pwHideAsk YES` set the app's own appearance for scripted runs.

## Results

| # | Item | Result | Evidence | Mitigation / note |
|---|---|---|---|---|
| 1 | Liquid Glass refraction over Compose content, iOS 27.2 | **PASS** | The bar bends and blurs the rows scrolling under it in light, dark and AMOLED (light shown: [home-light](../pr-assets/kmp-s1/home-light.png), [glass-bar](../pr-assets/kmp-s1/glass-bar.png), first row) | Glass needs no Compose cooperation |
| 1b | Same, iOS 26.4 | **PASS** | Same overlay, same code. In light the 26.4 platter is frostier (less of the content shows through) than on 27.2; dark/AMOLED look alike ([glass-bar](../pr-assets/kmp-s1/glass-bar.png), second row, light) | The system's material, nothing to tune |
| 2 | Theme to the bar | **PASS** | `tintColor` = Kotlin's `primary` (selected tab); `overrideUserInterfaceStyle` follows the app's Light/Dark/AMOLED choice, not the system's | |
| 2b | Ask and the docked action follow the theme | **FAIL → open** | `.glass()` draws the owl in the label colour and `.prominentGlass()` draws white, whatever `baseForegroundColor` says. A colour transformer tints the owl `primary` on first display but is dropped once the button is hidden and shown (any pushed screen), so it isn't used. White on Blue Owl dark's `primary` (#90CAF9) is about 1.7:1. The screenshot ([glass-bar](../pr-assets/kmp-s1/glass-bar.png), "Ask open") is the light theme, where white on the darker `primary` holds | M7.2: tint the prominent buttons with a role that holds contrast against white in every theme (dark themes' `primary` is light), or put the glyph in its own image view above the glass. The unselected owl in label colour matches the unselected tabs; accept it or use the image view |
| 3 | Hit testing: bar items, Ask, docked action | **PASS** | Coordinate taps on the platter switch tabs; Ask opens Ask with no tab selected and `[selected]` on Ask; the action opens the sheet (Home) or the dialog (Plan) | |
| 3b | Hit testing: strip below and beside the platter | **FAIL → fixed** | The `UITabBar` frame (y 791–874 pt, x 0–326) covers the home-indicator strip and the margins around the floating platter. `ChromeOverlayView` now hit-tests the bar and takes the touch only when it lands on one of the bar's subviews (the platter or an item), not on the bar view itself. A tap at y 866 under the platter opens the row beneath it, on iOS 27.2 and 26.4; taps on the items still switch tabs | Unit-tested (`ChromeOverlayViewTests`) |
| 4 | Bottom inset into Compose scrollables | **PASS** | Swift reports `view.maxY − tabBar.minY` = 83 pt; Home's last line ends at y 767, above the bar at 791 | The docked action floats above the bar like Android's FAB and isn't included |
| 5 | Sheets and dialogs vs the bar | **PASS** | `ModalBottomSheet` and `AlertDialog` (scrim included) draw above the native bar ([sheet](../pr-assets/kmp-s1/sheet-over-bar.png), [dialog](../pr-assets/kmp-s1/dialog-over-bar.png)), on 27.2 and 26.4 | Never re-add or `bringSubviewToFront` the overlay after launch |
| 5b | VoiceOver behind a sheet or dialog | **PASS** | With the sheet or dialog up, the accessibility tree has only the sheet's elements: no bar, Ask or action (`overlay.accessibilityElementsHidden = modalVisible`) | |
| 6 | Native text input in the sheet | **PASS** | `usingNativeTextInput(true)`; fields are UIKit text views to accessibility; typing "Sample Bakery" lands in Merchant with QuickType suggestions | |
| 6b | Keyboard insets in the sheet | **PASS** | The software keyboard came up this run; the sheet rises above it and every field and Save stay visible ([sheet-keyboard](../pr-assets/kmp-s1/sheet-keyboard.png)) | |
| 7 | iPad layout | **PARTIAL** | iPad Pro 11-inch: the bar is iPadOS's compact centred platter with inline labels, the content uses the full width, Ask and the action sit at the trailing edge; Ask is about 10 pt below the platter's centre ([ipad](../pr-assets/kmp-s1/ipad.png)). The Swift tests pass on the iPad simulator | Centre Ask on the platter, not on a fixed offset from the bar's top (M7.2) |
| 7b | iPad rotation | **NOT RUN** | The device tools have no orientation command | Check on a device or in M7.2 |
| 8 | VoiceOver order across layers | **PASS** | Compose content (header, hero, rows) → docked action → tab bar items → Ask; with Ask hidden: content → tab items → action | Set `overlay.accessibilityElements` if the bar should come before the action |
| 9 | Edge-swipe back | **PASS** | From a pushed detail, agent-device's leading-edge back swipe pops to the tab root and the bar returns. A slow synthetic pan from x = 1 did not trigger it | CMP's `BackGestureRecognizer` is a `UIScreenEdgePanGestureRecognizer`; confirm the feel on a device. `pwPop`/`pwPredictivePop` arrive with core/navigation |
| 10 | Back-stack save/restore with an explicit `SavedStateConfiguration` | **PASS (in process)** | "Save + restore UI" on Insights → Settings disposes the shell and rebuilds it: Settings is still on top, and back lands on the Insights root with Insights selected | Process death isn't covered; M7 decides whether to persist the stacks |
| 11 | `UISwitch` list: frame times | **PASS (indicative)** | Below: no measurable cost over Compose's own `Switch` | Measure on a ProMotion device |
| 12 | `UISwitch` list: callback rebinding and reuse | **PASS** | A tap on row 5's switch toggles row 5; 67 hosts built over a full auto-scroll of 100 rows (13 at rest) | |
| 13 | `UISwitch` list: white box and clipping | **PASS** | The padded `SwitchHost` from the first run: no white box, the glass knob isn't clipped | |
| 14 | `UISwitch` list: clipping under sticky headers | **PASS** | The "Section 1" header covers the switch scrolling under it ([crop](../pr-assets/kmp-s1/switch-sticky-header.png)) | Keep `placedAsOverlay = false` |
| 15 | `UISwitch` list: scroll vs drag | **PASS** | A vertical pan starting on row 5's switch scrolls the list (rows 1–18 move) and leaves it off; a tap then toggles it | `VerticalDragGate` from the first run |
| 16 | `UISwitch` list: one accessible toggle per row | **PASS** | `[switch] "Notify for item N" [checked]`, one per row | |
| 17 | RTL mirroring | **PASS** | Rows, switches, the bar (Home rightmost), Ask and the action (leading side) mirror, checked with `-pwRtl YES` on Home and Settings | Root view, overlay and controls share one `semanticContentAttribute`; amounts are LTR-isolated |
| 18 | Google Sans Flex axes via compose-resources | **PASS** | `wght` 300/800, `ROND` 0/100, `opsz` 18/57, `GRAD` 0/100 differ visibly ([axes](../pr-assets/kmp-s1/flex-axes.png)) | Pre-instanced static fonts aren't needed |
| 19 | Arabic shaping and system fallback | **PASS** | Joined Arabic in the system Arabic font with Arabic-Indic digits | |
| 20 | Haze blur, `MaterialShapes`, `LinearWavyProgressIndicator` | **PASS** | [showcase](../pr-assets/kmp-s1/showcase-haze-shapes.png) | |
| 21 | Dynamic Type at AX sizes | **PASS** | AX5 (largest): Compose text scales, the hero amount auto-sizes, rows truncate; the tab labels, owl and `+` keep their size ([AX5](../pr-assets/kmp-s1/home-ax5.png)) | The large content viewer covers the native controls |
| 22 | Ask hidden | **PASS** | `-pwHideAsk YES`: the docked action moves into Ask's slot ([glass-bar](../pr-assets/kmp-s1/glass-bar.png), last row) | |
| 23 | Framework and app size | measured | below | Thinned IPA size needs a signed device archive: **NOT RUN** (M0.6) |
| 24 | Link time | measured | below | |

### Frame times (`UISwitch` list, iPhone 18 Pro simulator, iOS 27.2, 60 Hz)

Frame-to-frame intervals during the list's auto-scroll (`animateScrollBy`
12,000 pt down and back, 12 s), one run each.

| Switch | n | p50 | p95 | p99 | max | frames > 16.7 ms |
|---|---|---|---|---|---|---|
| `UISwitch` | 698 | 16.6 | 16.6 | 36.9 | 40.4 | 22 |
| Compose `Switch` | 704 | 16.6 | 16.6 | 34.0 | 40.6 | 16 |

The first run's touch-fling numbers showed the same parity. Real numbers need
a ProMotion device (120 Hz, 8.3 ms budget).

### Size and build time

| What | Value |
|---|---|
| `PennyWiseKit.framework`, static, Debug, simulator | 241 MB (252,417,440 B; unlinked archive with debug info) |
| `PennyWiseKit.framework`, static, Release, simulator | 113 MB (118,943,648 B) |
| `PennyWise.app`, Release-iphonesimulator | 37 MB (executable 37.5 MB, unstripped; `compose-resources` 592 KB; widget and Share extensions 84 KB + 64 KB) |
| `PennyWise.app`, Debug-iphonesimulator | 62 MB |
| Thinned IPA (device, signed) | **NOT RUN**: needs signing |
| First `xcodebuild build` of the scheme (warm Kotlin/Native caches) | 72 s, of which Gradle 42 s |
| Release simulator build of the scheme (release link) | 199 s |
| `:iosUmbrella:linkDebugFrameworkIosSimulatorArm64 --rerun` (warm caches) | 9 s |
| Incremental: one-line edit in `:iosUmbrella`, compile + link | 8 s |

With the iOS 26.0 minimum, the first run's link warning (Skiko's `libicu`
built for iOS 18.5 against a 16.0 minimum) is gone.

## Go / no-go

| Item | Decision |
|---|---|
| Overlay tab bar as a sibling `UITabBar` (D2) | **Go.** No `UITabBarController` fallback needed |
| `NavChromeBridge` contract (Compose owns navigation, Swift draws) | **Go** |
| Compose sheets and dialogs over the native bar | **Go**, with the accessibility hiding |
| Hit testing | **Go**: only the platter, items and buttons take touches |
| Bottom-inset reporting | **Go** |
| Edge-swipe back, explicit `SavedStateConfiguration` | **Go**; process-death restoration is an M7 task |
| `UISwitch` via `UIKitView` in lists | **Go with mitigations** (padded host, drag gate, rebinding); confirm frame times on a device |
| Google Sans Flex variable axes from compose-resources | **Go**; static instances not needed |
| Arabic, RTL | **Go**, with LTR isolation for amounts (already Android's rule) |
| Haze, `MaterialShapes`, wavy progress | **Go** |
| Dynamic Type | **Go**, with auto-sizing heroes and fixed-size native glyphs |
| Native text input and keyboard insets in sheets | **Go** |
| Ask and docked-action colours | **Go with a fix in M7.2** (finding 1) |
| iPad | **Go with a fix in M7.2** (Ask alignment); rotation still to check |

## Mitigations to carry into M6–M7

1. `PennyWiseSwitch` (iOS actual) = `SwitchHost`: the switch in an 8 pt padded
   host painted with the row's colour, `VerticalDragGate` in front of the
   switch's own pan and long press, `update` rebinding the callback and state,
   `onReset` clearing it, the switch as the row's only accessible element.
2. The overlay is added once, above the Compose view, and never moved;
   CMP's popup layers then land above it. Hide it from accessibility while a
   Compose modal is up (`modalVisible` in the chrome state).
3. The overlay takes a touch only on a control's own content: the tab bar's
   frame (strip, margins) passes through (`ChromeOverlayView`).
4. The root view, the overlay and its controls share one
   `semanticContentAttribute`, set from Kotlin's layout direction.
5. Report the bar's occupied height on every layout pass; scrollables add it.
6. Amounts in RTL are LTR-isolated (LRI…PDI), as `CurrencyFormatter` does.
7. Hero figures use `TextAutoSize`; native glyphs use a fixed size and the
   large content viewer.
8. Glass picks the ink of its buttons: choose the prominent tint per theme so
   white holds contrast on it, or draw the glyph outside the configuration.
9. Centre Ask and the action on the platter (iPhone and iPad bars differ).
10. Measure frame times, rotation and the thinned IPA on hardware before M6
    closes.
