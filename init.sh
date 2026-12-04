#!/usr/bin/env bash
#
# init.sh — the verification gate for coding agents (and humans).
#
# Runs the format, compile and test steps .github/workflows/test.yml gates on.
# CI also assembles the debug APKs and runs Android Lint, zizmor, ShellCheck and
# the release-guard test, so "green here" is a fast pre-check, not a guarantee.
# Every target starts with the format check (ktlint via Spotless,
# files changed since origin/main only), which never edits files. Schema changes
# also run database-upgrade-test.yml, which needs an emulator and isn't run here.
# Prefer this over `./gradlew build` / `lint`, which are heavier and are NOT part
# of the gate.
#
# Usage:
#   ./init.sh            # verify everything (default)
#   ./init.sh parser     # parser-core JVM tests only  (fast; use for parser work)
#   ./init.sh app        # app compile + unit tests (:app, :core:designsystem, :feature:*) only
#   ./init.sh kmp        # KMP modules (:shared, core/*): JVM host tests; on macOS also
#                        # their iOS simulator compile and the PennyWiseKit framework link
#   ./init.sh all        # same as no argument (format, parser, app, and kmp on macOS)
#   ./init.sh format     # format check only (what the .githooks/pre-push hook runs)
#   ./init.sh jdk-home   # print the path to an already installed JDK 21
#
# Exit code is non-zero if any step fails (fail-fast).

set -euo pipefail

cd "$(dirname "$0")"

# --- JDK 21 -----------------------------------------------------------------
# Gradle here needs a JDK 21 (matches CI). Find one and verify its major
# version rather than trusting whatever JAVA_HOME happens to point at — a stray
# JDK 17/11 would otherwise fail the build with a cryptic error, and older
# Android Studio JBRs are 17, not 21.

jdk_major() {
  # Print the major version of the JDK at $1 (e.g. "21"), or nothing if unusable.
  local home="$1"
  [[ -n "$home" && -x "$home/bin/java" ]] || return 1
  "$home/bin/java" -version 2>&1 | awk -F'"' '/version/ {print $2; exit}' | cut -d. -f1
}

find_jdk21() {
  local c major
  local -a candidates=()
  # 1. An already-correct JAVA_HOME wins (no surprise switching).
  [[ -n "${JAVA_HOME:-}" ]] && candidates+=("$JAVA_HOME")
  # 2. macOS: ask the OS for a registered JDK 21.
  if [[ -x /usr/libexec/java_home ]]; then
    c="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    [[ -n "$c" ]] && candidates+=("$c")
  fi
  # 3. Android Studio's bundled JBR (used only if it is actually 21).
  candidates+=("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
  # 4. Common SDKMAN install.
  candidates+=("${SDKMAN_DIR:-$HOME/.sdkman}/candidates/java/current")
  # 5. A JDK 21 Gradle's toolchain support downloaded (macOS bundle or plain
  #    layout, with or without the jdk-21.x.y subdirectory newer Gradles add).
  candidates+=("$HOME"/.gradle/jdks/*21*{,/*}{/Contents/Home,})

  for c in "${candidates[@]}"; do
    major="$(jdk_major "$c" || true)"
    if [[ "$major" == "21" ]]; then
      printf '%s\n' "$c"
      return 0
    fi
  done
  return 1
}

if [[ "${1:-}" == "jdk-home" ]]; then
  find_jdk21
  exit
fi

if JDK21="$(find_jdk21)"; then
  if [[ "${JAVA_HOME:-}" != "$JDK21" ]]; then
    echo "→ Using JDK 21 at: $JDK21"
    export JAVA_HOME="$JDK21"
  fi
else
  echo "⚠️  No JDK 21 found. CI builds on JDK 21 and Gradle here needs it too." >&2
  if [[ -n "${JAVA_HOME:-}" ]]; then
    echo "    JAVA_HOME points at a JDK $(jdk_major "$JAVA_HOME" 2>/dev/null || echo '?'), not 21." >&2
  fi
  echo "    Install one (e.g. Temurin 21, or Android Studio's JBR) and either set" >&2
  echo "    JAVA_HOME to it or make it discoverable via /usr/libexec/java_home, then re-run." >&2
  exit 1
fi

TARGET="${1:-all}"

run() {
  echo ""
  echo "▶ $*"
  "$@"
}

verify_format() {
  # Check-only on purpose: a gate that rewrote files could clobber unrelated
  # uncommitted work. Fixing is one explicit command away.
  if run ./gradlew spotlessCheck --continue -q; then
    return 0
  fi
  echo "" >&2
  # Spotless ratchets from origin/main unless -PspotlessRatchetFrom says otherwise
  # (build.gradle.kts). Only diagnose the ref after a failure, so a configured
  # ref or a full check is never blocked by a missing origin/main.
  if ! git merge-base HEAD origin/main >/dev/null 2>&1; then
    echo "✗ origin/main is missing or shares no history with HEAD. If Spotless" >&2
    echo "  reported a missing ref or merge base, fetch first (spotlessApply needs it too):" >&2
    echo "  git fetch origin main   (shallow clone: git fetch --unshallow origin)" >&2
  fi
  echo "✗ Formatting check failed. Fix with: ./gradlew spotlessApply" >&2
  echo "  then review and commit the diff. Errors marked 'no autocorrection'" >&2
  echo "  (e.g. a comment inside the import list) need a manual edit first." >&2
  return 1
}

verify_parser() {
  run ./gradlew :parser-core:test
}

verify_app() {
  run ./gradlew :app:compileStandardDebugKotlin --configuration-cache
  run ./gradlew :app:testStandardDebugUnitTest :core:designsystem:testDebugUnitTest :feature:exchangerates:testDebugUnitTest :feature:learnedcategories:testDebugUnitTest :shared:testAndroidHostTest
}

# :shared and every core/* or feature/* module built with a pennywise.kmp.* plugin.
kmp_modules() {
  local script dir
  echo ":shared"
  for script in core/*/build.gradle.kts feature/*/build.gradle.kts; do
    if grep -q 'id("pennywise\.kmp\.' "$script"; then
      dir="${script%/build.gradle.kts}"
      echo ":${dir//\//:}"
    fi
  done
}

verify_kmp() {
  local module
  local -a tasks=()
  while IFS= read -r module; do
    tasks+=("$module:testAndroidHostTest")
    if [[ "$(uname)" == "Darwin" ]]; then
      tasks+=("$module:compileKotlinIosSimulatorArm64")
    fi
  done < <(kmp_modules)
  if [[ "$(uname)" == "Darwin" ]]; then
    tasks+=(":iosUmbrella:linkDebugFrameworkIosSimulatorArm64")
  fi
  run ./gradlew "${tasks[@]}"
}

case "$TARGET" in
  format) verify_format ;;
  parser) verify_format; verify_parser ;;
  app)    verify_format; verify_app ;;
  kmp)    verify_format; verify_kmp ;;
  all)
    verify_format; verify_parser; verify_app
    # macOS only: the KMP gate is mostly the iOS compile, which needs Xcode.
    if [[ "$(uname)" == "Darwin" ]]; then verify_kmp; fi
    ;;
  *)
    echo "Unknown target: '$TARGET' (expected: format | parser | app | kmp | all)" >&2
    exit 2
    ;;
esac

echo ""
echo "✅ Verification passed ($TARGET)."
echo "   Note: runtime/UI changes still need an on-device check (emulator-verify skill)."
