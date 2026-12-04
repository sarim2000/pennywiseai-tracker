#!/usr/bin/env bash
#
# iOS performance baseline: launch time, memory, app size and Kotlin/Native link
# time for the rebuilt app (iosApp/PennyWise.xcodeproj) and the legacy SwiftUI app
# (built from LEGACY_REF). docs/perf-baselines.md has the conditions and results.
#
# Usage:
#   IOS_UDID=<simulator udid> scripts/perf/ios-baseline.sh <command>...
#
# Commands (run in the order given; `all` = build size launch link):
#   build        Release builds: simulator (arm64) to install, an unsigned device archive to size
#   size         .app, executable and Kotlin framework sizes, and an unsigned IPA zip
#   launch       cold (first launch after install) and warm launch, plus memory;
#                turns UI automation's accessibility off for the run (ios_baseline.py)
#   seed-legacy  10k synthetic rows into the legacy app's database, then warm launch
#   scroll       open Transactions on a 10k-row list and fling it (needs AGENT_DEVICE)
#   link         clean and incremental :iosUmbrella link times (deletes iosUmbrella/build)
#   hitches      Animation Hitches trace (physical devices only)
#
# Environment:
#   IOS_UDID       simulator to measure on (required by launch, seed-legacy, scroll, hitches)
#   PERF_OUT       results and build output (default: $TMPDIR/pennywise-perf)
#   LEGACY_REF     commit with the legacy app at iosApp/iosApp.xcodeproj (default below)
#   APPS           apps to measure (default: "legacy rebuilt")
#   RUNS, WARMUP   measured and discarded launches per mode (default 5 and 1)
#   LINK_RUNS      runs per link measurement (default 3)
#   AGENT_DEVICE   the agent-device command bound to IOS_UDID (scroll, hitches)
#
# Simulator numbers are indicative only: the simulator runs on the Mac's CPU and
# GPU, and has no hitch instrument. Signed device builds and App Store thinning
# need a provisioning profile: see docs/perf-baselines.md.

set -euo pipefail
cd "$(dirname "$0")/../.."
repo=$PWD

out=${PERF_OUT:-${TMPDIR:-/tmp}/pennywise-perf}
legacy_ref=${LEGACY_REF:-4c182e0c37de97ed17a9ae2227995676c5287beb}
apps=${APPS:-legacy rebuilt}
runs=${RUNS:-5}
warmup=${WARMUP:-1}
link_runs=${LINK_RUNS:-3}
bundle=com.pennywiseai.iosApp
helper=(python3 "$repo/scripts/perf/ios_baseline.py")
mkdir -p "$out"

export GRADLE_OPTS="${GRADLE_OPTS:-} -Dorg.gradle.workers.max=2"
JAVA_HOME=$("$repo/init.sh" jdk-home)
export JAVA_HOME

log() { printf '\n== %s (load %s)\n' "$*" "$(sysctl -n vm.loadavg | awk '{print $2}')" >&2; }
need_udid() { : "${IOS_UDID:?set IOS_UDID to a booted simulator (xcrun simctl list devices booted)}"; }

# The checkout an app builds from: this repo for the rebuilt app, a detached
# worktree of LEGACY_REF for the legacy one (they share the bundle ID).
source_dir() {
  if [[ $1 == rebuilt ]]; then
    echo "$repo"
    return
  fi
  local dir="$out/legacy-src"
  if [[ ! -d $dir ]]; then
    git -C "$repo" worktree add --detach "$dir" "$legacy_ref" >&2
  fi
  echo "$dir"
}

project() { [[ $1 == rebuilt ]] && echo iosApp/PennyWise.xcodeproj || echo iosApp/iosApp.xcodeproj; }
scheme() { [[ $1 == rebuilt ]] && echo PennyWise || echo iosApp; }
product() { [[ $1 == rebuilt ]] && echo PennyWise || echo iosApp; }
sim_app() { echo "$out/dd-$1/Build/Products/Release-iphonesimulator/$(product "$1").app"; }
device_app() { echo "$out/$1.xcarchive/Products/Applications/$(product "$1").app"; }
kotlin_module() { [[ $1 == rebuilt ]] && echo iosUmbrella || echo shared; }
kotlin_framework() { [[ $1 == rebuilt ]] && echo PennyWiseKit || echo Shared; }
# The legacy app starts with onboarding; its own UserDefaults key skips it.
launch_args() { [[ $1 == legacy ]] && echo "--launch-arg=-hasCompletedOnboarding --launch-arg=YES" || true; }

cmd_build() {
  local app src
  for app in $apps; do
    src=$(source_dir "$app")
    log "build $app (simulator) from $(git -C "$src" rev-parse --short HEAD)"
    xcodebuild build -quiet -project "$src/$(project "$app")" -scheme "$(scheme "$app")" \
      -configuration Release -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' \
      -derivedDataPath "$out/dd-$app" ARCHS=arm64 CODE_SIGNING_ALLOWED=NO
    # An archive strips symbols as the App Store build does; a plain build doesn't.
    log "archive $app (device, unsigned)"
    xcodebuild archive -quiet -project "$src/$(project "$app")" -scheme "$(scheme "$app")" \
      -configuration Release -destination 'generic/platform=iOS' \
      -derivedDataPath "$out/dd-$app" -archivePath "$out/$app.xcarchive" CODE_SIGNING_ALLOWED=NO
  done
}

# Apparent size in KB (file contents, not disk blocks).
kb() { find "$1" -type f -print0 | xargs -0 stat -f %z | awk '{s += $1} END {printf "%.0f", s / 1024}'; }

cmd_size() {
  local app src dev ipa fw
  {
    echo "| App | Simulator .app KB | Device .app KB | Device executable KB | Kotlin framework (static, arm64) KB | Unsigned IPA zip KB |"
    echo "|---|---|---|---|---|---|"
    for app in $apps; do
      src=$(source_dir "$app")
      dev=$(device_app "$app")
      # The folder name carries the SDK version (iphoneos27.2).
      fw=("$src/$(kotlin_module "$app")/build/xcode-frameworks/Release/iphoneos"*"/$(kotlin_framework "$app").framework")
      ipa="$out/$app-unsigned.ipa"
      rm -rf "$out/ipa-$app" "$ipa"
      mkdir -p "$out/ipa-$app/Payload"
      cp -R "$dev" "$out/ipa-$app/Payload/"
      (cd "$out/ipa-$app" && zip -qry -9 "$ipa" Payload)
      echo "| $app | $(kb "$(sim_app "$app")") | $(kb "$dev") | $(kb "$dev/$(product "$app")") | $(kb "${fw[0]}") | $(($(stat -f %z "$ipa") / 1024)) |"
    done
  } | tee "$out/size.md"
}

cmd_launch() {
  need_udid
  local app mode args
  for app in $apps; do
    read -r -a args <<<"$(launch_args "$app")"
    for mode in cold warm; do
      log "launch $app $mode"
      "${helper[@]}" launch --udid "$IOS_UDID" --bundle "$bundle" --app "$(sim_app "$app")" \
        --label "$app" --mode "$mode" --runs "$runs" --warmup "$warmup" \
        --out "$out/launch-$app-$mode.json" ${args[@]+"${args[@]}"}
    done
  done
  "${helper[@]}" report "$out"/launch-*.json | tee "$out/launch.md"
}

cmd_seed_legacy() {
  need_udid
  local args
  read -r -a args <<<"$(launch_args legacy)"
  log "seed-legacy: install, open once to create the database, then seed"
  "${helper[@]}" launch --udid "$IOS_UDID" --bundle "$bundle" --app "$(sim_app legacy)" \
    --label legacy-empty --mode warm --runs 1 --warmup 0 --out "$out/seed-first-open.json" "${args[@]}"
  "${helper[@]}" seed --udid "$IOS_UDID" --bundle "$bundle" --rows 10000
  log "launch legacy warm, 10k rows"
  "${helper[@]}" launch --udid "$IOS_UDID" --bundle "$bundle" --app "$(sim_app legacy)" \
    --label "legacy, 10k rows" --mode warm --no-install --runs "$runs" --warmup "$warmup" \
    --out "$out/launch-legacy-10k-warm.json" "${args[@]}"
}

# Flings the Transactions list through agent-device and reads memory afterwards.
# Assumes the app is installed (legacy: seeded); the rebuilt app gets 10k mock rows.
cmd_scroll() {
  need_udid
  : "${AGENT_DEVICE:?set AGENT_DEVICE to the agent-device command bound to IOS_UDID}"
  local app pid
  for app in $apps; do
    log "scroll $app"
    xcrun simctl install "$IOS_UDID" "$(sim_app "$app")"
    if [[ $app == rebuilt ]]; then
      "$AGENT_DEVICE" open "$bundle" --relaunch --launch-args -pwMockRows --launch-args 10000 >/dev/null
    else
      "$AGENT_DEVICE" open "$bundle" --relaunch --launch-args -hasCompletedOnboarding --launch-args YES >/dev/null
    fi
    sleep 3
    "$AGENT_DEVICE" snapshot -i >/dev/null
    "$AGENT_DEVICE" press 'label="Transactions"' --settle >/dev/null
    sleep 2
    "$AGENT_DEVICE" screenshot "$out/scroll-$app-top.png" >/dev/null
    "$AGENT_DEVICE" swipe 200 700 200 150 --count 30 --pause-ms 150 >/dev/null
    sleep 1
    "$AGENT_DEVICE" screenshot "$out/scroll-$app-flung.png" >/dev/null
    pid=$(xcrun simctl spawn "$IOS_UDID" launchctl list | awk -v b="UIKitApplication:$bundle" 'index($3, b) == 1 {print $1}')
    printf '%s: footprint after 30 flings %s MB (pid %s)\n' "$app" \
      "$(footprint -p "$pid" -f bytes -j "$out/scroll-$app-footprint.json" >/dev/null &&
        python3 -c 'import json,sys; print(round(json.load(open(sys.argv[1]))["processes"][0]["footprint"] / 1048576, 1))' \
          "$out/scroll-$app-footprint.json")" "$pid" | tee -a "$out/scroll.md"
  done
}

gradle_seconds() {
  local start
  start=$(python3 -c 'import time; print(time.time())')
  ./gradlew -q --max-workers=2 "$@" >/dev/null
  python3 -c "import time; print(round(time.time() - $start, 1))"
}

median() { tr ' ' '\n' | grep . | sort -n | awk '{a[NR] = $1} END {print (NR % 2) ? a[(NR + 1) / 2] : (a[NR / 2] + a[NR / 2 + 1]) / 2}'; }

# Clean: the module's own build directory removed, so its compile and link both run
# (upstream klibs stay up to date). Incremental: one code line changed in a file of
# the module, which recompiles and relinks it. The edit is reverted afterwards.
cmd_link() {
  local task file kind i t loads clean incr
  file=iosUmbrella/src/iosMain/kotlin/com/pennywiseai/ios/spike/MockData.kt
  cp "$file" "$out/MockData.kt.orig"
  # shellcheck disable=SC2064 # expand now: the locals are gone when the trap runs
  trap "cp '$out/MockData.kt.orig' '$repo/$file'" EXIT
  {
    echo "| Task | Clean median s | Incremental median s | Runs | Load (1 min) at start |"
    echo "|---|---|---|---|---|"
    for task in :iosUmbrella:linkDebugFrameworkIosSimulatorArm64 :iosUmbrella:linkReleaseFrameworkIosArm64; do
      gradle_seconds "$task" --offline >/dev/null # warm the daemon and upstream tasks
      clean="" incr="" loads=""
      for i in $(seq "$link_runs"); do
        for kind in clean incremental; do
          loads+="$(sysctl -n vm.loadavg | awk '{print $2}') "
          if [[ $kind == clean ]]; then
            rm -rf iosUmbrella/build
            t=$(gradle_seconds "$task" --offline --no-build-cache)
            clean+="$t "
          else
            printf '\ninternal val perfBaselineEdit = %d\n' "$i" >>"$file"
            t=$(gradle_seconds "$task" --offline --no-build-cache)
            cp "$out/MockData.kt.orig" "$file"
            incr+="$t "
          fi
          log "$task $kind run $i: ${t}s"
        done
      done
      echo "| \`$task\` | $(echo "$clean" | median) | $(echo "$incr" | median) | $link_runs | ${loads% } |"
    done
  } | tee "$out/link.md"
  # Leave the module built again, as the edit left it stale.
  gradle_seconds :iosUmbrella:linkDebugFrameworkIosSimulatorArm64 --offline >/dev/null
}

# Animation Hitches only records on a physical device. Set IOS_UDID to the
# device's UDID (xcrun xctrace list devices) and AGENT_DEVICE to a command bound to it.
cmd_hitches() {
  need_udid
  if xcrun simctl list devices | grep -q "$IOS_UDID"; then
    echo "hitches: $IOS_UDID is a simulator; xctrace answers 'Hitches is not supported on this platform'" >&2
    return 2
  fi
  local trace
  trace="$out/hitches-$(date +%Y%m%d-%H%M%S).trace"
  log "hitches on $IOS_UDID"
  if [[ -n ${AGENT_DEVICE:-} ]]; then
    (sleep 4 && "$AGENT_DEVICE" swipe 200 700 200 150 --count 30 --pause-ms 150 >/dev/null) &
  fi
  xcrun xctrace record --template 'Animation Hitches' --device "$IOS_UDID" \
    --attach "$(product rebuilt)" --time-limit 20s --output "$trace"
  wait
  xcrun xctrace export --input "$trace" --toc >"$trace.toc.xml"
  echo "Trace: $trace (open in Instruments: Hitches track, hitch time ratio)"
}

[[ $# -gt 0 ]] || { sed -n '2,/^$/p' "$0" | sed 's/^# \{0,1\}//'; exit 1; }
for command in "$@"; do
  case $command in
    all) cmd_build && cmd_size && cmd_launch && cmd_link ;;
    build) cmd_build ;;
    size) cmd_size ;;
    launch) cmd_launch ;;
    seed-legacy) cmd_seed_legacy ;;
    scroll) cmd_scroll ;;
    link) cmd_link ;;
    hitches) cmd_hitches ;;
    *) echo "unknown command: $command" >&2; exit 1 ;;
  esac
done
