#!/usr/bin/env bash
#
# Cold start with `am start -W` on any API level, for devices the Macrobenchmarks
# can't use (they need API 34+; docs/performance.md). Installs a benchmark APK,
# seeds it like the benchmarks do, and prints TotalTime (launch to first frame).
#
# Usage:
#   ANDROID_SERIAL=<serial> scripts/perf/android-cold-start.sh <benchmarkRelease apk> [rows]
#
# Build the APK with ./gradlew :app:assembleStandardBenchmarkRelease (debug-signed,
# minified like release). RUNS (default 5) measured launches follow one warm-up.

set -euo pipefail

: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the device to measure (adb devices)}"
apk=${1:?pass the standard benchmarkRelease APK}
rows=${2:-10000}
runs=${RUNS:-5}
package=com.pennywiseai.tracker.benchmark
activity=$package/com.pennywiseai.tracker.MainActivity

adb install -r "$apk" >/dev/null
# Launch once so the app creates its database, then seed it (BenchmarkSeedReceiver).
adb shell am start -W -n "$activity" >/dev/null
adb shell "am broadcast -f 32 -n $package/com.pennywiseai.tracker.benchmark.BenchmarkSeedReceiver --ei rows $rows" |
  tail -n 1

times=()
for i in $(seq 0 "$runs"); do
  adb shell am force-stop "$package"
  sleep 3
  load=$(sysctl -n vm.loadavg | awk '{print $2}')
  t=$(adb shell am start -W -n "$activity" | awk -F': ' '/TotalTime/ {print $2}' | tr -d '\r')
  if ((i == 0)); then
    echo "warm-up: ${t} ms (load $load)"
  else
    echo "run $i: ${t} ms (load $load)"
    times+=("$t")
  fi
  sleep 5
done
adb shell am force-stop "$package"

printf '%s\n' "${times[@]}" | sort -n |
  awk '{a[NR] = $1} END {printf "median %s ms over %d runs (min %s, max %s)\n", (NR % 2) ? a[(NR + 1) / 2] : (a[NR / 2] + a[NR / 2 + 1]) / 2, NR, a[1], a[NR]}'
