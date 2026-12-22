#!/bin/bash
#
# Local Google Play uploader via `fastlane supply` — no CI minutes.
# Run it AFTER scripts/release.sh has built the .aab locally.
#
# Modes:
#   ./scripts/upload-play.sh release [--dry-run]   # AAB + release notes (default)
#   ./scripts/upload-play.sh listing [--dry-run]   # screenshots + store text only
#
#   release  -> uploads the built AAB and its release notes
#               (fastlane/metadata/android/en-US/changelogs/<versionCode>.txt).
#               Does NOT touch screenshots/description, so it can't clobber a
#               listing you edit by hand. Leaves the release as a DRAFT to review
#               and roll out in Play Console.
#   listing  -> uploads title/short/full description + phone & tablet
#               screenshots + feature graphic from fastlane/metadata. No binary.
#               Use this to push refreshed screenshots instead of dragging files
#               into Play Console.
#
# Setup (one time):
#   gem install fastlane
#   Play service-account JSON lives at secrets/play-store-key.json (git-ignored).
#   Override the path if needed:
#     export PLAY_JSON_KEY=/absolute/path/to/play-store-key.json
#
# Optional env overrides:
#   PLAY_TRACK   (default: production)   PLAY_STATUS (default: draft)

set -e

GREEN='\033[0;32m'; YELLOW='\033[1;33m'; RED='\033[0;31m'; NC='\033[0m'

# Parse args in any order: mode (release|listing) and optional --dry-run.
MODE="release"
DRY=""
for arg in "$@"; do
  case "$arg" in
    release|listing) MODE="$arg" ;;
    --dry-run)       DRY="--validate_only true" ;;
    *) echo "Unknown arg: $arg"; echo "Usage: $0 [release|listing] [--dry-run]"; exit 1 ;;
  esac
done

PACKAGE="com.pennywiseai.tracker"
JSON_KEY="${PLAY_JSON_KEY:-secrets/play-store-key.json}"
TRACK="${PLAY_TRACK:-production}"
STATUS="${PLAY_STATUS:-draft}"
META_PATH="fastlane/metadata/android"

# --- preflight ---
if ! command -v fastlane >/dev/null 2>&1; then
  echo -e "${RED}❌ fastlane not found. Install it:  gem install fastlane${NC}"; exit 1
fi
if [ ! -f "$JSON_KEY" ]; then
  echo -e "${RED}❌ Play service-account key not found at: $JSON_KEY${NC}"
  echo -e "${YELLOW}   Set PLAY_JSON_KEY=/path/to/play-store-key.json${NC}"; exit 1
fi

# Stage metadata: copy every repo locale, and mirror en-US -> en-GB if the repo
# has no dedicated en-GB folder. Play's DEFAULT listing locale for this app is
# en-GB, so without this only the (secondary) en-US listing would update and the
# default would drift stale. Repo keeps just en-US (also what F-Droid reads).
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
cp -R "$META_PATH"/. "$STAGE"/
if [ -d "$STAGE/en-US" ] && [ ! -d "$STAGE/en-GB" ]; then
  cp -R "$STAGE/en-US" "$STAGE/en-GB"
  echo -e "${YELLOW}↳ mirrored en-US → en-GB (Play default locale)${NC}"
fi

case "$MODE" in
  release)
    VERSION=$(grep 'versionName = ' app/build.gradle.kts | sed 's/.*"\(.*\)".*/\1/')
    AAB="app/build/outputs/bundle/standardRelease/PennyWise-v${VERSION}.aab"
    [ -f "$AAB" ] || AAB=$(ls app/build/outputs/bundle/standardRelease/*.aab 2>/dev/null | head -1)
    if [ -z "$AAB" ] || [ ! -f "$AAB" ]; then
      echo -e "${RED}❌ No .aab found. Build it first (release.sh -> 'Build Play Store Bundle').${NC}"; exit 1
    fi
    # release.sh writes this version's notes in en-US only. A translated
    # changelogs/default.txt is Crowdin's copy of an OLDER release's notes, so
    # sending it would show stale "What's new" text (and Play rejects the whole
    # upload when one runs past 500 characters).
    for dir in "$STAGE"/*/; do
      case "$(basename "$dir")" in
        en-US|en-GB) ;;
        *) rm -rf "${dir}changelogs" ;;
      esac
    done
    echo -e "${GREEN}⬆️  Uploading AAB + release notes${NC}  (track=$TRACK status=$STATUS)"
    echo "   $AAB"
    fastlane supply \
      --package_name "$PACKAGE" \
      --json_key "$JSON_KEY" \
      --aab "$AAB" \
      --track "$TRACK" \
      --release_status "$STATUS" \
      --metadata_path "$STAGE" \
      --skip_upload_metadata true \
      --skip_upload_images true \
      --skip_upload_screenshots true \
      $DRY
    echo -e "${GREEN}✅ Done.${NC} ${YELLOW}Left as a DRAFT — review & roll out in Play Console.${NC}"
    ;;
  listing)
    # Play rejects a language whose listing is incomplete ("This app has no full
    # description for language es-419") and throws away the WHOLE edit with it,
    # English included. Crowdin exports a locale's title and short text as soon
    # as they're translated but holds the long description back until it's
    # complete, so partial locales are normal — skip them here instead of
    # failing every listing push. (Release mode keeps them: it only sends
    # changelogs, and a locale's "What's new" doesn't need a full listing.)
    for dir in "$STAGE"/*/; do
      loc=$(basename "$dir")
      missing=""
      for f in title.txt short_description.txt full_description.txt; do
        [ -s "$dir$f" ] || missing="$missing $f"
      done
      if [ -n "$missing" ]; then
        rm -rf "$dir"
        echo -e "${YELLOW}↳ skipped $loc — incomplete listing (missing:$missing)${NC}"
      fi
    done
    # Skipping a translation is fine; skipping the source listing is not — that
    # would "succeed" while uploading nothing that matters.
    if [ ! -d "$STAGE/en-US" ]; then
      echo -e "${RED}❌ en-US listing is incomplete — refusing to upload translations without it.${NC}"; exit 1
    fi
    echo -e "${GREEN}⬆️  Uploading store listing (text + screenshots + feature graphic)${NC}"
    fastlane supply \
      --package_name "$PACKAGE" \
      --json_key "$JSON_KEY" \
      --track "$TRACK" \
      --metadata_path "$STAGE" \
      --skip_upload_aab true \
      --skip_upload_apk true \
      --skip_upload_changelogs true \
      $DRY
    echo -e "${GREEN}✅ Listing pushed.${NC} ${YELLOW}Store-listing changes go to Google review.${NC}"
    ;;
  *)
    echo "Usage: $0 [release|listing] [--dry-run]"; exit 1 ;;
esac
