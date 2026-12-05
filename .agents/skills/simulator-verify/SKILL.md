---
name: simulator-verify
description: Prove a PennyWise iOS (Compose Multiplatform) change works on an iOS simulator by building the PennyWise scheme of iosApp/PennyWise.xcodeproj, installing it, driving the affected flow with the T3 device tools in light, dark, LTR and RTL (plus a large Dynamic Type size), and reporting PASS or BLOCKED with screenshots. Use after any runtime or UI change to iosUmbrella, the shared Compose UI or the Swift shell in iosApp.
---

# Verify on an iOS simulator

This is the iOS sibling of [emulator-verify](../emulator-verify/SKILL.md) and the
"iOS runtime / UI" row of the Verification table in [AGENTS.md](../../../AGENTS.md).
Before you start, write down three things: what changed, the flow to exercise
(entry point, steps, expected result), and whether the change touches the
native chrome (`iosApp/PennyWise/Shell/`, `NavChromeBridge`).

The app: bundle ID `com.pennywiseai.iosApp`, scheme **PennyWise** in
`iosApp/PennyWise.xcodeproj`, sources in `iosApp/PennyWise/` and the
`PennyWiseKit` framework from `:iosUmbrella` ([iosApp README](../../../iosApp/README.md)).
The frozen SwiftUI app in `iosApp/Legacy/` is never built or checked.

## 1. Gate and build

```bash
./init.sh kmp
xcodebuild build -project iosApp/PennyWise.xcodeproj -scheme PennyWise \
  -destination "platform=iOS Simulator,id=$UDID" \
  -derivedDataPath "$TMPDIR/pennywise-dd" CODE_SIGNING_ALLOWED=NO
APP="$TMPDIR/pennywise-dd/Build/Products/Debug-iphonesimulator/PennyWise.app"
```

The build's "Build PennyWiseKit" phase runs Gradle itself. On a shared machine
export `GRADLE_OPTS=-Dorg.gradle.workers.max=2` first, and keep the private
`-derivedDataPath`. `$UDID` comes from step 2; pick the device first.

## 2. Pick and open the device

Use the T3 device tools, so the user can watch in the Device panel:

1. `device_list`, and pick an iPhone simulator on the iOS version you need
   (`hostId` "local" unless the user named another host).
2. `device_open` with that `hostId` and `deviceId`. It returns an
   `agent-device` command bound to the device. Call it `$AD` below.
3. `device_screenshot` whenever you need to look.

The minimum is iOS 26: when the change touches the native chrome, check an
iOS 26 simulator as well as the newest one. `device_list` may leave out a
simulator that has never been booted; running the app's tests on it
(`xcodebuild test … -destination "platform=iOS Simulator,id=…"`) boots it once,
and then it is listed. Installing replaces whatever build with the production
bundle ID that simulator had.

Every launch, tap, text entry, setting and screenshot goes through `$AD`.
`xcrun simctl` and `xcodebuild` stay fine for builds and installs only. If a
device tool or `$AD` fails, quote the error, follow its advice once, then stop
with BLOCKED. Don't drive the simulator another way.

## 3. Install and launch

```bash
xcrun simctl install "$UDID" "$APP"
$AD open com.pennywiseai.iosApp --relaunch
```

Launch arguments set the app's own appearance (UserDefaults' argument domain),
so a run doesn't depend on tapping through Settings:

```bash
$AD open com.pennywiseai.iosApp --relaunch --launch-args -pwTheme --launch-args dark   # light | dark | amoled
$AD open com.pennywiseai.iosApp --relaunch --launch-args -pwRtl --launch-args YES
```

## 4. Seed synthetic data

Today the shell renders the S1 spike screens (`com.pennywiseai.ios.spike`),
which carry their own synthetic transactions in INR, USD and AED; there is
nothing to seed. When the shared data layer lands (M3), this step becomes a
debug seeding hook in `:iosUmbrella` (the iOS twin of `./scripts/seed-debug.sh`)
triggered by a launch argument. Use only made-up data, in two or more
currencies so totals exercise Hard Constraint 2.

## 5. Drive the flow, in every appearance

Walk the flow with `$AD snapshot -i`, `$AD press <ref|selector> --settle`,
`$AD fill`, `$AD scroll`, `$AD back` (it swipes from the leading edge when
there is no navigation bar, which is how Compose screens go back). Then
repeat it in:

| Pass | How |
|---|---|
| Light, LTR | `--launch-args -pwTheme --launch-args light` |
| Dark | `--launch-args -pwTheme --launch-args dark` |
| System theme, dark device | `$AD settings appearance dark`, launch without `-pwTheme`: the Compose content, the bar and the status bar all turn dark. Run `$AD settings appearance light` afterward |
| RTL | `--launch-args -pwRtl --launch-args YES` |
| Dynamic Type XL | `$AD settings text-size accessibility-extra-large`, relaunch; afterwards restore the value `$AD settings text-size` printed before |

Check the native chrome every time: the tab bar hides on pushed screens,
the selected tab matches the screen, Ask and the docked action follow the
tab, Compose sheets and dialogs cover the bar, and the last row of a list
clears the bar. Check against the accessibility checklist in
[docs/design.md](../../../docs/design.md); `$AD snapshot` is the accessibility
tree VoiceOver reads (one element per control, the bar after the content).

## 6. Evidence

```bash
mkdir -p build/simulator-verify
$AD screenshot build/simulator-verify/<flow>-<step>-<light|dark|rtl|ax>.png   # 1x points; --pixel-density 3 for full resolution
xcrun simctl spawn "$UDID" log show --last 5m --style compact \
  --predicate 'process == "PennyWise"' | tail -n 200
```

`$AD screenshot` can return before the file is written; wait a moment before
reading it. A crash, or a Kotlin exception in the log, is a FAIL. Look at every screenshot
before you report PASS.

## Safety

- Don't shut down, erase or reset a simulator you didn't boot, and don't kill
  Simulator, Xcode or Gradle processes. `device_close` only the devices you
  opened, once the user is done.
- Don't change global simulator preferences (they're shared with other
  agents). Restore the text size and appearance you changed.
- Never sign with or change the team's certificates; simulator builds use
  `CODE_SIGNING_ALLOWED=NO`.

## Stop with BLOCKED (don't improvise) when

- The gate or the build fails for reasons outside the change.
- `device_list` has no suitable simulator, or `device_open` / `$AD` keeps failing.
- The flow needs a signed build, a real account, Apple Intelligence or a
  physical device.
- The UI is unreachable after two different attempts.

## Report

```
simulator-verify: PASS | FAIL | BLOCKED
Change: <one line>   Flow: <steps>
Device: <name>, iOS <n>, <udid>   App: <path>
Checked: <what you saw: light, dark, RTL, Dynamic Type>   Data: <synthetic set>
Evidence: <screenshot paths>   Log: <clean | excerpt>
Blocked by / not covered: <reason or "none">
```
