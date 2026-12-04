# Performance baselines (M0.6)

The starting point for the budgets in ADR-0004
(`docs/adr/0004-one-kmp-codebase-with-compose-multiplatform.md`), measured
before any feature moves to common code. The scripts are the regression
baseline: rerun them, on the same conditions, whenever the numbers need checking.

**Everything here comes from simulators and emulators on one Mac, December
2026. No physical iPhone or Android phone was available, so every figure is
indicative only.** A simulator runs the app on the Mac's CPU and GPU, so it says
nothing about an iPhone 11's speed, and it has no hitch instrument. The rebuilt
app still shows spike S1's screens on synthetic data, without the database. The
hardware runs at the end of this page are what ADR-0004's budgets are judged on.

## Conditions

| | |
|---|---|
| Host | Apple M3, 8 cores, 24 GB, macOS 27.2.1, Xcode 27.2 (27B52). Shared with other jobs: each table gives the one-minute load average during its runs |
| iOS simulators | `pw-perf iPhone 18 Pro iOS 27.2` and `pw-perf iPhone 17 iOS 26.4`, created for these runs, nothing else installed. The Mac draws their frames, so the device's refresh rate doesn't apply |
| Android emulators | `PennyWise_Perf`: API 36, `sdk_gphone16k_arm64`, 4 cores, 4 GB, 1080×2400, 60 Hz, host GPU (`ro.hardware.egl=emulation`). `Api26_Migration`: API 26, arm64, 4 cores, 2 GB |
| Rebuilt iOS app | `kmp/m0-6-baselines` (on `kmp/m1-5-ios-rebuild`), scheme PennyWise, Release, PennyWiseKit linked as a static framework |
| Legacy iOS app | `main` at `4c182e0c3`, scheme iosApp, Release, `Shared` linked as a static framework. The same bundle ID, so each measurement reinstalls the app it measures |
| Android app | The same commit: Compose BOM 2026.12.00, compileSdk 37.1, AGP 9.5.3. `benchmarkRelease` (minified, app baseline profile installed) for timings, unsigned `standardRelease` for size |
| iOS launch | Process spawn to the first frame: launchd_sim's "spawned with pid" to FrontBoard's "scene content state changed: ready" for the app's scene, read from the simulator log. **Cold** is the first launch after a fresh install (no dyld closure, launch snapshot or app data yet); **warm** is a relaunch after terminating the app. 1 discarded + 5 measured launches each, 3 s of quiet before each |
| iOS memory | Physical footprint (`footprint`) 5 s after the first frame |
| Android timings | Macrobenchmark `startupProfile` and `scrollProfile` (10 iterations, `CompilationMode.Partial(Require)`), seeded with 10,000 rows over 365 days |
| Data | Rebuilt app: its 12 synthetic rows (INR, USD, AED); `-pwMockRows 10000` for the list. Legacy app: empty for launch; 10,000 synthetic rows (`seed-legacy`) for the 10k runs. Android: `BenchmarkSeedReceiver`, 10,000 rows in INR, USD and AED |

UI automation leaves a simulator slower: an XCUITest runner (agent-device, UI
tests) turns on `AccessibilityEnabled`, `ApplicationAccessibilityEnabled` and
`AutomationEnabled` in `com.apple.Accessibility`, and they stay on, even across
a reboot. Every app then builds its accessibility tree at launch. With them on,
the rebuilt app's warm launch went from 353 to 1,781 ms and its footprint from
38 to 48 MB, and the legacy app's from 1,817 to 2,022 ms and 37 to 43 MB.
`ios_baseline.py launch` turns them off for its run and restores them afterwards.

## iOS results

### Launch and memory

iPhone 18 Pro simulator, iOS 27.2:

| App | Launch | Median ms | p90 ms | Footprint MB | Load |
|---|---|---|---|---|---|
| Legacy SwiftUI | cold | 1,914 | 1,982 | 37.6 | 2.8 |
| Legacy SwiftUI | warm | 1,768 | 1,845 | 36.5 | 4.4 |
| Legacy SwiftUI, 10k rows | warm | 1,998 | 2,017 | 55.5 | 3.9 |
| Rebuilt (Compose) | cold | 911 | 968 | 38.2 | 3.3 |
| Rebuilt (Compose) | warm | 353 | 382 | 38.2 | 1.9 |

Two earlier runs, on SpringBoard's equivalent `contentState:ready` line, agree within 5%:
legacy cold 1,951 and 1,976 ms, legacy warm 1,802 and 1,817, rebuilt cold 873 and 887, rebuilt warm 362 and 350.

iPhone 17 simulator, iOS 26.4 (the minimum OS):

| App | Launch | Median ms | p90 ms | Footprint MB | Load |
|---|---|---|---|---|---|
| Legacy SwiftUI | cold | 785 | 806 | 43.6 | 3.7 |
| Legacy SwiftUI | warm | 710 | 714 | 43.6 | 3.0 |
| Rebuilt (Compose) | cold | 889 | 916 | 40.2 | 2.2 |
| Rebuilt (Compose) | warm | 328 | 341 | 40.4 | 1.8 |

On iOS 27.2 the legacy app spends about 1.3 s between launchd's spawn and the
exec of its binary, every launch, which it doesn't on 26.4 and the rebuilt app
doesn't on either. Rebuilding it with a 26.0 deployment target didn't change
that (1,795 ms warm), and the cause wasn't investigated further: the legacy app
is frozen. Until hardware says otherwise, compare against the legacy app on iOS 26.

### Size

Unsigned arm64 device archives (`xcodebuild archive`, symbols stripped as for
the App Store), Release:

| | Legacy | Rebuilt | Change |
|---|---|---|---|
| `.app` | 23,692 KB | 27,080 KB | +3,388 KB |
| Executable | 21,896 KB | 25,460 KB | +3,564 KB |
| Unsigned IPA, zipped (stands in for the download) | 8,954 KB | 10,155 KB | +1,201 KB |
| Kotlin static framework, arm64 (`Shared` / `PennyWiseKit`, before linking) | 40,201 KB | 116,419 KB | |
| Simulator `.app`, unstripped | 46,513 KB | 38,214 KB | |

The static framework is an archive of everything the app might use; the linker
keeps only what's reached, which is why the executable grows by 3.5 MB, not 76.
The rebuilt executable holds Compose Multiplatform, Material 3, Navigation 3 and
the spike screens; it has none of the data layer yet, and the legacy one has all of it.

### Kotlin/Native link

`scripts/perf/ios-baseline.sh link`, 3 runs each. Clean removes
`iosUmbrella/build`, so the module's compile and link both run (the upstream
klibs stay up to date); incremental adds one line of code to a file in
`:iosUmbrella`.

| Task | Clean median | Incremental median | Load |
|---|---|---|---|
| `:iosUmbrella:linkDebugFrameworkIosSimulatorArm64` | 4.7 s (4.5–8.4) | 5.8 s (4.6–5.9) | 3.1–3.9 |
| `:iosUmbrella:linkReleaseFrameworkIosArm64` | 163.3 s (157.7–172.0) | 161.0 s (157.8–163.5) | 2.7–4.0 |

A release link is whole-program, so a one-line change costs as much as a clean
build. It's the floor for every Release build of the app (and so of an archive).

### Transactions scroll, 10k rows

Not measured on a simulator: xctrace's Animation Hitches template stops with
"Hitches is not supported on this platform", and frame times on the Mac's GPU
wouldn't transfer to a phone anyway. What `scroll` checks today is that both
apps fling a 10,000-row list (legacy: its seeded All Time ledger; rebuilt: the
spike list via `-pwMockRows 10000`) and what that costs in memory. After 30
flings, with accessibility automation on (agent-device drives the list): legacy
247.3 MB, rebuilt 76.3 MB. The rebuilt list is a simplified copy of the real
one; the comparison becomes meaningful when Transactions lands in common code (M8 wave A).

## Android results

`PennyWise_Perf`, `scripts/perf-report.sh -- <emulator flags> -Pandroid.testInstrumentationRunnerArguments.pennywise.benchmark.rows=10000`,
load 6.8 at the start and 8.8 at the end:

| Metric | Median | Range |
|---|---|---|
| Time to initial display | 767 ms | 570–976 |
| Time to full display | 2,117 ms | 1,637–2,529 |
| Java heap after start | 19.3 MB | 18.4–19.8 |
| Anonymous RSS after start | 95.8 MB | 95.2–98.6 |
| Scroll frame CPU time P50 / P90 / P95 / P99 | 77.5 / 96.8 / 105.6 / 129.7 ms | |
| Scroll frame overrun P50 / P90 / P99 | 91.3 / 119.7 / 172.0 ms | |
| Peak anonymous RSS while scrolling | 134.8 MB | 133.7–138.6 |
| APK, unsigned standard release | arm64-v8a 39,681 KB, universal 66,027 KB | compressed dex 7,175 KB |

Every scroll frame overran its deadline: an emulator renders through the Mac's
GPU, and these frame times say nothing about a phone (the Galaxy S23 in
[performance.md](performance.md#last-measurement) is at 10.0 / 16.2 ms P50 / P90).
A first run that built the release APK while the benchmarks ran measured
1,897 ms to first display and was discarded; `perf-report.sh` builds the
benchmark APK and the release APK in one Gradle call, so run it once to build
and again to measure.

The scroll journey flings Transactions as it opens, on This Month, so of the
10,000 rows over 365 days it scrolls only this month's (about 140 on 5 December).
A 10k-row list needs the rows within the month (`pennywise.benchmark.days`) or a
journey that switches to All Time.

Cold start by `am start -W` (`scripts/perf/android-cold-start.sh`, benchmark APK,
10,000 rows, 5 runs after a warm-up), which works below API 34:

| Emulator | Median | Range | Load |
|---|---|---|---|
| `Api26_Migration` (API 26) | 689 ms | 554–888 | 3.3–4.9 |
| `PennyWise_Perf` (API 36) | 581 ms | 534–826 | 5.5–7.3 |

## Budgets (ADR-0004) and where the rebuilt app stands

| Budget | Today (simulator, spike content) | Verdict |
|---|---|---|
| iOS cold start at most the legacy app's + 20% | iOS 26.4: 889 vs 785 ms (+13%, the budget is 942). iOS 27.2: 911 vs 1,914 ms | Within budget on simulators. Not yet a fair test: the rebuilt app opens no database, while the legacy app opens its own through blocking facade calls at launch |
| Scroll hitch rate no worse than the Android app on comparable hardware | Neither side measurable here | Needs hardware |
| Thinned download at most 20 MB larger than the legacy app | Unsigned zipped IPA +1.2 MB, `.app` +3.3 MB | Within budget on the proxy; thinned size needs signing |

## Still needs hardware

| What | Device | How |
|---|---|---|
| Cold and warm launch | iPhone 11 class on iOS 26, and a current iPhone | Signed Release build. `xcrun xctrace record --template 'App Launch' --device <udid> --launch -- com.pennywiseai.iosApp` records launch phases on a device (on a simulator the template records none). Reboot the phone for a true cold start |
| Hitch rate and frame times, 10k rows | The same two iPhones, and an Android phone of the same era | `IOS_UDID=<device udid> AGENT_DEVICE=<bound command> scripts/perf/ios-baseline.sh hitches` records an Animation Hitches trace while agent-device flings the list. Android: `scripts/perf-report.sh` on the phone |
| Thinned download and install size | Any | Needs a provisioning profile for `com.pennywiseai.iosApp` (none on this Mac): archive signed, then `xcodebuild -exportArchive -archivePath <archive> -exportPath <dir> -exportOptionsPlist <plist>` with `method` `release-testing` and `thinning` `<thin-for-all-variants>`; the `App Thinning Size Report.txt` lists the compressed (download) and uncompressed (install) size per device. App Store Connect shows the same per build |
| Android startup and jank | A current phone, and an API 26-era phone | `scripts/perf-report.sh` (API 34+); `scripts/perf/android-cold-start.sh` below 34 |

## Rerunning

```sh
# iOS: a simulator with nothing else on it (the apps share a bundle ID)
export IOS_UDID=$(xcrun simctl create "pw-perf iPhone 18 Pro iOS 27.2" \
  com.apple.CoreSimulator.SimDeviceType.iPhone-18-Pro com.apple.CoreSimulator.SimRuntime.iOS-27-2)
xcrun simctl boot "$IOS_UDID"            # wait until the load settles (first boot is heavy)
scripts/perf/ios-baseline.sh build size launch seed-legacy
AGENT_DEVICE=<agent-device command bound to $IOS_UDID> scripts/perf/ios-baseline.sh scroll
scripts/perf/ios-baseline.sh link        # last: it deletes iosUmbrella/build

# Android
ANDROID_SERIAL=<serial> scripts/perf-report.sh -- \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.skipBenchmarksOnEmulator=false \
  -Pandroid.testInstrumentationRunnerArguments.pennywise.benchmark.rows=10000
ANDROID_SERIAL=<serial> scripts/perf/android-cold-start.sh \
  app/build/outputs/apk/standard/benchmarkRelease/app-standard-arm64-v8a-benchmarkRelease.apk
```

Results go to `$PERF_OUT` (default `$TMPDIR/pennywise-perf`): JSON per run, and
Markdown tables. The legacy app builds from a detached worktree of `LEGACY_REF`
(`4c182e0c3`, the last `main` commit measured here); keep that commit once
`main` deletes the SwiftUI app, so the comparison stays repeatable. Take medians
of at least three runs, note the load average, and don't drive the simulator
with UI automation between `launch` runs.
