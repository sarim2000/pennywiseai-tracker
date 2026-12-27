#!/bin/bash

# Cuts a release: version bump, changelogs, APKs, tag, push, GitHub release.
# Usage: ./scripts/release.sh [patch|minor|major] [--yes] [--play] [--no-claude] [--web] [--no-relay] [--dry-run]
#
# One-shot headless release (build + Claude notes + tag + push + GitHub release
# + Play Console draft upload):
#   ./scripts/release.sh patch --yes --play

set -e

# Colors
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

# Global variables for cleanup
CHANGELOG_FILE=""
CHANGELOG_DIR="fastlane/metadata/android/en-US/changelogs"
CHANGES_MADE=false

# Cleanup function for interruptions
cleanup_on_exit() {
    if [ "$CHANGES_MADE" = true ]; then
        echo ""
        echo -e "${YELLOW}⚠️  Script interrupted. Reverting changes...${NC}"
        git checkout -- app/build.gradle.kts 2>/dev/null || true
        if [ -n "$CHANGELOG_FILE" ] && [ -f "$CHANGELOG_FILE" ]; then
            rm -f "$CHANGELOG_FILE"
        fi
        if [ -f "$CHANGELOG_DIR/default.txt" ]; then
            git checkout -- "$CHANGELOG_DIR/default.txt" 2>/dev/null || rm -f "$CHANGELOG_DIR/default.txt"
        fi
        echo -e "${YELLOW}Changes reverted.${NC}"
    fi
}

# Set trap for cleanup on exit
trap cleanup_on_exit EXIT INT TERM

# Parse arguments (order-independent): bump keyword + flags.
#   -y, --yes     auto-confirm every prompt (non-interactive / CI)
#   --play        after building the .aab, upload it to Play Console as a draft
#                 via scripts/upload-play.sh (implies building the bundle)
#   --no-claude   skip Claude release-note generation, use the commit-list format
#   --web         also deploy pennywise-web to Cloudflare
#   --no-relay    skip the AI relay deploy (it otherwise deploys when relay/ changed)
#   --dry-run     print the plan + release notes, change nothing
VERSION_BUMP="patch"
DRY_RUN=""
AUTO_YES=""
DO_PLAY=""
NO_CLAUDE=""
DO_WEB=""
NO_RELAY=""
for arg in "$@"; do
    case "$arg" in
        patch|minor|major) VERSION_BUMP="$arg" ;;
        -y|--yes)          AUTO_YES="true" ;;
        --play)            DO_PLAY="true" ;;
        --no-claude)       NO_CLAUDE="true" ;;
        --web)             DO_WEB="true" ;;
        --no-relay)        NO_RELAY="true" ;;
        --dry-run)         DRY_RUN="true"; echo -e "${YELLOW}🔍 DRY RUN MODE${NC}" ;;
        *) echo -e "${RED}Unknown argument: $arg${NC}"
           echo "Usage: $0 [patch|minor|major] [--yes] [--play] [--no-claude] [--web] [--no-relay] [--dry-run]"
           exit 1 ;;
    esac
done

# 0. Refuse the wrong tree: the script commits to the current branch, tags it
# and pushes main, so it must run on a clean main that matches origin/main,
# and the Tests workflow must have passed on that commit: main isn't
# branch-protected, so a PR can merge with red or unfinished CI.
# Untracked files don't count — the release commit only adds files it writes.
# A dry run reports the same problems as warnings and carries on.
# Tested by scripts/test-release-guard.sh (CI: Tests / Release Guard Test).
GUARD_PROBLEMS=()
CURRENT_BRANCH=$(git rev-parse --abbrev-ref HEAD)
[ "$CURRENT_BRANCH" = "main" ] || GUARD_PROBLEMS+=("On branch '$CURRENT_BRANCH', not main")
[ -z "$(git status --porcelain --untracked-files=no)" ] || GUARD_PROBLEMS+=("Uncommitted changes to tracked files (see git status)")
# Fetch only when the local checks pass (or on a dry run), and compare against
# FETCH_HEAD: a custom fetch refspec may not update origin/main.
if [ ${#GUARD_PROBLEMS[@]} -gt 0 ] && [ "$DRY_RUN" != "true" ]; then
    :
elif ! git fetch --quiet origin main; then
    GUARD_PROBLEMS+=("Could not fetch origin/main to check that HEAD is current")
elif [ "$(git rev-parse HEAD)" != "$(git rev-parse --verify FETCH_HEAD)" ]; then
    GUARD_PROBLEMS+=("HEAD is not origin/main (pull, or push your commits through a PR first)")
else
    HEAD_SHA=$(git rev-parse HEAD)
    # owner/repo from an ssh or https remote URL.
    ORIGIN_REPO=$(git remote get-url origin | sed -E 's#\.git$##; s#^.*[:/]([^/]+/[^/]+)$#\1#')
    if ! command -v gh >/dev/null 2>&1; then
        GUARD_PROBLEMS+=("gh CLI not found; it's needed to check CI on $HEAD_SHA")
    elif ! CI_RESULT=$(gh run list -R "$ORIGIN_REPO" --workflow test.yml --event push --commit "$HEAD_SHA" \
                         --json status,conclusion --jq '.[0] // empty | "\(.status) \(.conclusion)"' 2>&1); then
        GUARD_PROBLEMS+=("Could not read CI for $HEAD_SHA: $CI_RESULT")
    elif [ "$CI_RESULT" != "completed success" ]; then
        GUARD_PROBLEMS+=("Tests on $HEAD_SHA: ${CI_RESULT:-no run found}, not 'completed success' (wait, or fix main first)")
    fi
fi
for problem in "${GUARD_PROBLEMS[@]}"; do
    if [ "$DRY_RUN" = "true" ]; then echo -e "${YELLOW}⚠️  $problem${NC}"; else echo -e "${RED}❌ $problem${NC}"; fi
done
if [ ${#GUARD_PROBLEMS[@]} -gt 0 ] && [ "$DRY_RUN" != "true" ]; then
    echo "Release from an up-to-date, clean main: git checkout main && git pull --ff-only"
    exit 1
fi

echo -e "${GREEN}🚀 Starting release (${VERSION_BUMP} bump)${NC}"

# 1. Get current version
CURRENT_VERSION=$(grep "versionName = " app/build.gradle.kts | sed 's/.*"\(.*\)".*/\1/')
CURRENT_CODE=$(grep "versionCode = " app/build.gradle.kts | head -1 | sed 's/[^0-9]*//g')
echo "Current version: $CURRENT_VERSION (code: $CURRENT_CODE)"

# 2. Calculate next version
IFS='.' read -r MAJOR MINOR PATCH <<< "$CURRENT_VERSION"

if [ "$VERSION_BUMP" = "major" ]; then
    MAJOR=$((MAJOR + 1))
    MINOR=0
    PATCH=0
elif [ "$VERSION_BUMP" = "minor" ]; then
    MINOR=$((MINOR + 1))
    PATCH=0
elif [ "$VERSION_BUMP" = "patch" ]; then
    PATCH=$((PATCH + 1))
fi

NEXT_VERSION="$MAJOR.$MINOR.$PATCH"
NEXT_CODE=$((CURRENT_CODE + 1))
echo "Next version: $NEXT_VERSION (code: $NEXT_CODE)"

# 3. Check if tag exists
TAG_NAME="v$NEXT_VERSION"
if git rev-parse "$TAG_NAME" >/dev/null 2>&1; then
    echo -e "${RED}❌ Tag $TAG_NAME already exists locally${NC}"
    exit 1
fi

# 4. Generate changelog
LAST_TAG=$(git describe --tags --abbrev=0 2>/dev/null || echo "")

# The AI relay (relay/, ADR 0002) ships with the app: deploy it whenever it
# changed since the last release, so the live relay matches the app's tools.
DO_RELAY=""
if [ -z "$NO_RELAY" ] && { [ -z "$LAST_TAG" ] || ! git diff --quiet "$LAST_TAG" HEAD -- relay/; }; then
    DO_RELAY="true"
fi

# Commit subjects for the store notes. Website and iOS changes aren't in this app, and
# Play doesn't allow a website offer (such as a Pro sale) in What's New.
app_commits() {
    git log "$LAST_TAG"..HEAD --pretty=format:"%s" | grep -vE '^[a-z]+\((web|ios)\)' || true
}

# Generate release notes via the Claude Agent SDK with schema-enforced
# structured output. Runs on the local Claude subscription (same auth as the
# `claude` CLI — no API key). One call returns {summary, highlights[]}; both the
# GitHub notes and the F-Droid/Play changelog are formatted from it below, so
# there is never any stray preamble or markdown fence to strip. Needs node + jq;
# falls back to the commit-list format otherwise (or with --no-claude).
NOTES_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/release-notes"
NOTES_JSON=""
USE_CLAUDE=false

if [ -z "$NO_CLAUDE" ] && [ -n "$LAST_TAG" ] && command -v node &> /dev/null && command -v jq &> /dev/null; then
    PROCEED_AI=true
    # Ask only at a terminal: with no terminal `read` fails and `set -e` ends
    # the script without a message.
    if [ -z "$AUTO_YES" ] && [ -t 0 ]; then
        echo ""
        read -p "Generate release notes with Claude? (y/n) " -n 1 -r
        echo
        [[ $REPLY =~ ^[Yy]$ ]] || PROCEED_AI=false
    fi

    if [ "$PROCEED_AI" = true ]; then
        echo -e "${YELLOW}🤖 Generating release notes with the Claude Agent SDK...${NC}"

        # Install the generator's dependency on first use. `npm ci` installs
        # exactly what the committed lockfile pins (reproducible; errors if it
        # has drifted from package.json).
        if [ ! -d "$NOTES_DIR/node_modules" ]; then
            (cd "$NOTES_DIR" && npm ci --silent) || echo -e "${YELLOW}⚠️  npm ci failed${NC}"
        fi

        # Guard against an indefinitely-hanging API call so a release never
        # blocks on note generation. Use timeout/gtimeout when available.
        NOTES_RUN=(node "$NOTES_DIR/index.mjs")
        if command -v timeout &> /dev/null; then
            NOTES_RUN=(timeout "${RELEASE_NOTES_TIMEOUT:-120}" "${NOTES_RUN[@]}")
        elif command -v gtimeout &> /dev/null; then
            NOTES_RUN=(gtimeout "${RELEASE_NOTES_TIMEOUT:-120}" "${NOTES_RUN[@]}")
        else
            echo -e "${YELLOW}    Note: no timeout/gtimeout on PATH — the note call has no hard time cap.${NC}"
            echo -e "${YELLOW}    (install coreutils for one; falling back is still safe either way.)${NC}"
        fi

        # Capture the generator's stderr so a real failure (bad install, SDK
        # API change, auth, timeout) is surfaced on fallback instead of lost.
        NOTES_ERR=$(mktemp)
        COMMITS=$(app_commits | sed 's/^/- /')
        echo -e "${YELLOW}    → generator: $NOTES_DIR/index.mjs  model: ${RELEASE_NOTES_MODEL:-claude-sonnet-4-6}${NC}"
        echo -e "${YELLOW}    → this can take 30-120s; it is Ctrl+C-safe (no version changes made yet)...${NC}"

        # Run the generator WITHOUT letting a hiccup abort the release. The
        # trailing '|| NOTES_EXIT=$?' keeps set -e from firing on a non-zero
        # exit, so we always reach the fallback below (commit-list changelog)
        # and print a diagnostic instead of the whole release dying silently.
        NOTES_EXIT=0
        NOTES_JSON=$(printf '%s' "$COMMITS" \
            | RELEASE_VERSION="$NEXT_VERSION" \
              RELEASE_NOTES_MODEL="${RELEASE_NOTES_MODEL:-claude-sonnet-4-6}" \
              "${NOTES_RUN[@]}" 2>"$NOTES_ERR") || NOTES_EXIT=$?
        echo -e "${YELLOW}    → generator exited with code $NOTES_EXIT${NC}"

        if [ "$NOTES_EXIT" -eq 0 ] && [ -n "$NOTES_JSON" ] && printf '%s' "$NOTES_JSON" | jq -e . >/dev/null 2>&1; then
            USE_CLAUDE=true
            HL_COUNT=$(printf '%s' "$NOTES_JSON" | jq -r '.highlights | length' 2>/dev/null || echo "?")
            echo -e "${GREEN}    ✓ structured notes received ($HL_COUNT highlights)${NC}"
        else
            echo -e "${YELLOW}⚠️  AI note generation did not succeed (exit $NOTES_EXIT) — falling back to the commit-list changelog.${NC}"
            if [ -s "$NOTES_ERR" ]; then
                echo -e "${YELLOW}    ┌─ generator stderr ─────────────────────────────${NC}"
                sed 's/^/    │ /' "$NOTES_ERR"
                echo -e "${YELLOW}    └────────────────────────────────────────────────${NC}"
            else
                echo -e "${YELLOW}    (generator produced no stderr — likely an empty/invalid response or a kill)${NC}"
            fi
            NOTES_JSON=""
        fi
        rm -f "$NOTES_ERR"
    fi
fi

# Build the GitHub RELEASE_NOTES.md from the structured notes.
if [ "$USE_CLAUDE" = true ]; then
    SUMMARY=$(printf '%s' "$NOTES_JSON" | jq -r '.summary // ""')
    {
        echo "# Release v$NEXT_VERSION"
        echo ""
        if [ -n "$SUMMARY" ]; then
            echo "$SUMMARY"
            echo ""
        fi
        echo "## What's New"
        printf '%s' "$NOTES_JSON" | jq -r '.highlights[]? | "- \(.)"'
        echo ""
        echo "---"
        echo "### Installation"
        echo "Download the APK below and install it on your Android device."
    } > RELEASE_NOTES.md
    echo -e "${GREEN}✅ AI-powered release notes generated${NC}"
fi

# Fallback to standard changelog if Claude not used or failed
if [ "$USE_CLAUDE" = false ]; then
    echo "# Release v$NEXT_VERSION" > RELEASE_NOTES.md
    echo "" >> RELEASE_NOTES.md

    if [ -n "$LAST_TAG" ]; then
        echo "## Changes since $LAST_TAG" >> RELEASE_NOTES.md
        echo "" >> RELEASE_NOTES.md
        git log $LAST_TAG..HEAD --pretty=format:"- %s (%h)" >> RELEASE_NOTES.md
    else
        echo "## Initial Release" >> RELEASE_NOTES.md
        echo "" >> RELEASE_NOTES.md
        echo "First release of PennyWise" >> RELEASE_NOTES.md
    fi

    echo "" >> RELEASE_NOTES.md
    echo "---" >> RELEASE_NOTES.md
    echo "### Installation" >> RELEASE_NOTES.md
    echo "Download the APK below and install it on your Android device." >> RELEASE_NOTES.md

    echo -e "${GREEN}✅ Changelog generated${NC}"
fi

if [ "$DRY_RUN" = "true" ]; then
    echo -e "${YELLOW}🔍 DRY RUN SUMMARY${NC}"
    echo "=================="
    echo "Current version: $CURRENT_VERSION"
    echo "Next version: $NEXT_VERSION"
    echo "Version code: $NEXT_CODE"
    echo "Deploy AI relay: $([ -n "$DO_RELAY" ] && echo yes || echo no)"
    echo ""
    echo "📝 Release Notes:"
    cat RELEASE_NOTES.md
    exit 0
fi

# 5. Update version (versionName and versionCode)
# Use sed -i '' for macOS, sed -i for Linux
# Note: Use '/val /!' to skip lines containing "val " (avoids modifying copyChangelog task's versionCode)
if [[ "$OSTYPE" == "darwin"* ]]; then
    sed -i '' "s/versionName = \".*\"/versionName = \"$NEXT_VERSION\"/" app/build.gradle.kts
    sed -i '' '/val /!s/versionCode = .*/versionCode = '"$NEXT_CODE"'/' app/build.gradle.kts
else
    sed -i "s/versionName = \".*\"/versionName = \"$NEXT_VERSION\"/" app/build.gradle.kts
    sed -i '/val /!s/versionCode = .*/versionCode = '"$NEXT_CODE"'/' app/build.gradle.kts
fi
CHANGES_MADE=true  # Mark that we've made changes
echo -e "${GREEN}✅ Version updated: $NEXT_VERSION (code: $NEXT_CODE)${NC}"

# 5a. Update fastlane changelog
CHANGELOG_FILE="$CHANGELOG_DIR/${NEXT_CODE}.txt"

# Build the F-Droid / Play changelog from the same structured notes.
if [ "$USE_CLAUDE" = true ] && [ -n "$NOTES_JSON" ]; then
    echo -e "${YELLOW}🤖 Writing store changelog...${NC}"
    # Bullets only — no header (F-Droid and Play prepend their own "New in
    # version X"), no preamble, no fences. Keep whole bullet lines up to 500
    # characters (the Play Store changelog limit).
    printf '%s' "$NOTES_JSON" \
        | jq -r '.highlights[]? | "• \(.)"' \
        | awk 'BEGIN{n=0} { add=length($0)+1; if (n+add>500) exit; print; n+=add }' \
        > "$CHANGELOG_FILE"
    if [ -s "$CHANGELOG_FILE" ]; then
        echo -e "${GREEN}✅ Store changelog generated${NC}"
    else
        echo -e "${YELLOW}⚠️  Empty changelog, using standard format${NC}"
        USE_CLAUDE=false
    fi
fi

# Fallback to standard changelog if Claude not used
if [ "$USE_CLAUDE" = false ]; then
    # Generate simple changelog for fastlane
    if [ -n "$LAST_TAG" ]; then
        echo "Version $NEXT_VERSION" > "$CHANGELOG_FILE"
        echo "" >> "$CHANGELOG_FILE"
        # Get features
        FEATURES=$(app_commits | grep "^feat" 2>/dev/null | sed -E 's/^feat(\([^)]*\))?!?: */• /' | head -5)
        FIXES=$(app_commits | grep "^fix" 2>/dev/null | sed -E 's/^fix(\([^)]*\))?!?: */• /' | head -5)

        if [ -n "$FEATURES" ]; then
            echo "New Features:" >> "$CHANGELOG_FILE"
            echo "$FEATURES" >> "$CHANGELOG_FILE"
            echo "" >> "$CHANGELOG_FILE"
        fi

        if [ -n "$FIXES" ]; then
            echo "Bug Fixes:" >> "$CHANGELOG_FILE"
            echo "$FIXES" >> "$CHANGELOG_FILE"
        fi

        # If no conventional commits, just use recent commits
        if [ -z "$FEATURES" ] && [ -z "$FIXES" ]; then
            app_commits | sed 's/^/• /' | head -5 >> "$CHANGELOG_FILE"
        fi
    else
        echo "Initial release" > "$CHANGELOG_FILE"
    fi
fi

# Also update default.txt
cp "$CHANGELOG_FILE" "$CHANGELOG_DIR/default.txt"
echo -e "${GREEN}✅ Fastlane changelog created: $CHANGELOG_FILE${NC}"

# 6. Build APKs
echo -e "${YELLOW}🔨 Building APKs...${NC}"

# Function to revert changes on failure
revert_changes() {
    echo -e "${RED}❌ Build failed! Reverting changes...${NC}"

    CHANGES_MADE=false  # Reset flag so cleanup_on_exit doesn't run again

    # Revert build.gradle.kts
    git checkout -- app/build.gradle.kts

    # Remove fastlane changelog files
    if [ -f "$CHANGELOG_FILE" ]; then
        rm -f "$CHANGELOG_FILE"
    fi
    if [ -f "$CHANGELOG_DIR/default.txt" ]; then
        git checkout -- "$CHANGELOG_DIR/default.txt" 2>/dev/null || rm -f "$CHANGELOG_DIR/default.txt"
    fi

    echo -e "${YELLOW}⚠️  Changes reverted. Please fix the build errors and try again.${NC}"
    exit 1
}

# Try to build with error handling
if ! ./gradlew clean; then
    revert_changes
fi

# Build parser-core module first to ensure it compiles
echo -e "${YELLOW}🔧 Building parser-core module...${NC}"
if ! ./gradlew :parser-core:build; then
    revert_changes
fi
echo -e "${GREEN}✅ Parser-core module built${NC}"

if ! ./gradlew assembleStandardRelease; then
    revert_changes
fi

if ! ./gradlew assembleFdroidRelease; then
    revert_changes
fi

echo -e "${GREEN}✅ APKs built${NC}"

# 7. Rename APKs to their published names
STANDARD_PATH="app/build/outputs/apk/standard/release"
FDROID_PATH="app/build/outputs/apk/fdroid/release"

# Rename universal APK
if [ -f "$STANDARD_PATH/app-standard-universal-release.apk" ]; then
    mv "$STANDARD_PATH/app-standard-universal-release.apk" \
       "$STANDARD_PATH/PennyWise-v${NEXT_VERSION}-universal.apk"
fi

# Rename architecture-specific APKs
for arch in armeabi-v7a arm64-v8a x86 x86_64; do
    if [ -f "$STANDARD_PATH/app-standard-${arch}-release.apk" ]; then
        mv "$STANDARD_PATH/app-standard-${arch}-release.apk" \
           "$STANDARD_PATH/PennyWise-v${NEXT_VERSION}-${arch}.apk"
    fi
done

# Rename F-Droid APK
if [ -f "$FDROID_PATH/app-fdroid-release-unsigned.apk" ]; then
    mv "$FDROID_PATH/app-fdroid-release-unsigned.apk" \
       "$FDROID_PATH/PennyWise-fdroid-v${NEXT_VERSION}.apk"
fi

echo -e "${GREEN}✅ APKs renamed${NC}"

# 8. Calculate SHA256
ORIGINAL_DIR="$PWD"
cd "$STANDARD_PATH"
for apk in PennyWise-v${NEXT_VERSION}*.apk; do
    if [ -f "$apk" ]; then
        sha256sum "$apk" > "${apk}.sha256"
    fi
done

cd "$ORIGINAL_DIR/$FDROID_PATH"
if [ -f "PennyWise-fdroid-v${NEXT_VERSION}.apk" ]; then
    sha256sum "PennyWise-fdroid-v${NEXT_VERSION}.apk" > "PennyWise-fdroid-v${NEXT_VERSION}.apk.sha256"
fi
cd "$ORIGINAL_DIR"

echo -e "${GREEN}✅ SHA256 calculated${NC}"

# 9. Commit and tag
if [ -f "app/build.gradle.kts" ]; then
    git add app/build.gradle.kts
else
    echo -e "${RED}Error: app/build.gradle.kts not found${NC}"
    exit 1
fi

if [ -f "$CHANGELOG_FILE" ]; then
    git add "$CHANGELOG_FILE"
fi

if [ -f "$CHANGELOG_DIR/default.txt" ]; then
    git add "$CHANGELOG_DIR/default.txt"
fi

git commit -m "chore(release): bump version to $NEXT_VERSION [skip ci]"
git tag -a "v$NEXT_VERSION" -m "Release v$NEXT_VERSION"
CHANGES_MADE=false  # Changes are now committed, no need to revert
echo -e "${GREEN}✅ Commit and tag created${NC}"

# 10. Push to GitHub
if [ -n "$AUTO_YES" ]; then
    REPLY=y
else
    echo ""
    read -p "Push to GitHub? (y/n) " -n 1 -r
    echo
fi
PUBLISHED=""
if [[ $REPLY =~ ^[Yy]$ ]]; then
    PUBLISHED="true"
    git push origin main
    git push origin "v$NEXT_VERSION"
    echo -e "${GREEN}✅ Pushed to GitHub${NC}"
    
    # Create GitHub release with gh CLI
    if command -v gh &> /dev/null; then
        echo "Creating GitHub release..."
        gh release create "v$NEXT_VERSION" \
            --title "Release v$NEXT_VERSION" \
            --notes-file RELEASE_NOTES.md \
            "$STANDARD_PATH/PennyWise-v${NEXT_VERSION}-universal.apk" \
            "$STANDARD_PATH/PennyWise-v${NEXT_VERSION}-universal.apk.sha256" \
            "$STANDARD_PATH/PennyWise-v${NEXT_VERSION}-arm64-v8a.apk" \
            "$STANDARD_PATH/PennyWise-v${NEXT_VERSION}-arm64-v8a.apk.sha256" \
            "$STANDARD_PATH/PennyWise-v${NEXT_VERSION}-armeabi-v7a.apk" \
            "$STANDARD_PATH/PennyWise-v${NEXT_VERSION}-armeabi-v7a.apk.sha256" \
            "$FDROID_PATH/PennyWise-fdroid-v${NEXT_VERSION}.apk" \
            "$FDROID_PATH/PennyWise-fdroid-v${NEXT_VERSION}.apk.sha256"
        echo -e "${GREEN}✅ GitHub release created${NC}"
    else
        echo -e "${YELLOW}gh CLI not found. Create release manually at:${NC}"
        echo "https://github.com/sarim2000/pennywiseai-tracker/releases/new?tag=v$NEXT_VERSION"
    fi
fi

# 11. Build Play Store Bundle (and optionally upload to Play Console)
# --play implies building the bundle (we need the .aab to upload).
if [ -n "$AUTO_YES" ] || [ -n "$DO_PLAY" ]; then
    REPLY=y
else
    echo ""
    read -p "Build Play Store Bundle (.aab)? (y/n) " -n 1 -r
    echo
fi
if [[ $REPLY =~ ^[Yy]$ ]]; then
    echo -e "${YELLOW}🔨 Building App Bundle for Play Store...${NC}"
    ./gradlew bundleStandardRelease
    
    # Rename AAB file
    AAB_PATH="app/build/outputs/bundle/standardRelease"
    if [ -f "$AAB_PATH/app-standard-release.aab" ]; then
        mv "$AAB_PATH/app-standard-release.aab" \
           "$AAB_PATH/PennyWise-v${NEXT_VERSION}.aab"
        echo -e "${GREEN}✅ App Bundle created: $AAB_PATH/PennyWise-v${NEXT_VERSION}.aab${NC}"
        
        # Show file size
        SIZE=$(du -h "$AAB_PATH/PennyWise-v${NEXT_VERSION}.aab" | cut -f1)
        echo "Size: $SIZE"
        
        if [ -n "$DO_PLAY" ]; then
            # Direct upload to Play Console (draft) via the existing fastlane
            # wrapper. It reads the same .aab + the fastlane changelog and uses
            # secrets/play-store-key.json. Left as a DRAFT to roll out by hand.
            echo ""
            echo -e "${YELLOW}⬆️  Uploading .aab to Play Console (draft) via upload-play.sh...${NC}"
            if "$ORIGINAL_DIR/scripts/upload-play.sh" release; then
                echo -e "${GREEN}✅ Uploaded to Play Console as a DRAFT — review & roll out in Play Console.${NC}"
            else
                echo -e "${RED}❌ Play upload failed.${NC} Retry manually: ./scripts/upload-play.sh release"
            fi
        else
            echo ""
            echo -e "${YELLOW}📱 Play Store Upload Instructions:${NC}"
            echo "1. Go to https://play.google.com/console"
            echo "2. Select PennyWise app"
            echo "3. Go to Release > Production (or Testing)"
            echo "4. Create new release"
            echo "5. Upload: $AAB_PATH/PennyWise-v${NEXT_VERSION}.aab"
            echo "6. Add release notes from RELEASE_NOTES.md"
        fi
    fi
fi

# 12. Deploy webapp (optional). Only with explicit --web; plain --yes skips it
# so a routine app release never redeploys the site by surprise.
if [ -n "$DO_WEB" ]; then
    REPLY=y
elif [ -n "$AUTO_YES" ]; then
    REPLY=n
else
    echo ""
    read -p "Deploy webapp (pennywise-web) to Cloudflare? (y/n) " -n 1 -r
    echo
fi
if [[ $REPLY =~ ^[Yy]$ ]]; then
    echo -e "${YELLOW}🌐 Deploying webapp to Cloudflare...${NC}"

    WEBAPP_DIR="$ORIGINAL_DIR/pennywise-web"

    if [ -d "$WEBAPP_DIR" ]; then
        # The deploy script lives at pennywise-web/scripts/deploy.sh (what
        # `bun run redeploy` runs). Older layouts kept it at the web root, so
        # accept either.
        WEB_DEPLOY=""
        if [ -f "$WEBAPP_DIR/scripts/deploy.sh" ]; then
            WEB_DEPLOY="scripts/deploy.sh"
        elif [ -f "$WEBAPP_DIR/deploy.sh" ]; then
            WEB_DEPLOY="deploy.sh"
        fi

        if [ -n "$WEB_DEPLOY" ]; then
            cd "$WEBAPP_DIR"
            if bash "$WEB_DEPLOY"; then
                echo -e "${GREEN}✅ Webapp deployed successfully${NC}"
            else
                echo -e "${RED}❌ Webapp deployment failed${NC}"
                echo -e "${YELLOW}You can retry manually: cd pennywise-web && bun run redeploy${NC}"
            fi
            cd "$ORIGINAL_DIR"
        else
            echo -e "${RED}❌ deploy script not found (looked for pennywise-web/scripts/deploy.sh and pennywise-web/deploy.sh)${NC}"
        fi
    else
        echo -e "${RED}❌ pennywise-web directory not found${NC}"
    fi
fi

# 13. Deploy the AI relay + dashboard (ai.pennywise.zynth.dev) when relay/ changed,
# and only for a release that was pushed: a local-only release keeps the relay as is.
if [ -n "$DO_RELAY" ] && [ -z "$PUBLISHED" ]; then
    echo -e "${YELLOW}Skipped the AI relay deploy: the release wasn't pushed.${NC}"
elif [ -n "$DO_RELAY" ]; then
    echo -e "${YELLOW}🤖 Deploying AI relay to Cloudflare...${NC}"
    cd "$ORIGINAL_DIR/relay"
    if npm ci --silent && npm --prefix dashboard ci --silent && npm test --silent && npm run deploy; then
        echo -e "${GREEN}✅ AI relay deployed${NC}"
    else
        echo -e "${RED}❌ AI relay deployment failed${NC}"
        echo -e "${YELLOW}You can retry manually: cd relay && npm run deploy${NC}"
    fi
    cd "$ORIGINAL_DIR"
fi

echo ""
echo -e "${GREEN}✨ Release $NEXT_VERSION complete!${NC}"