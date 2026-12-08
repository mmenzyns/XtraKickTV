#!/usr/bin/env bash
# Called by semantic-release (@semantic-release/exec, prepare step) with the new version, after CHANGELOG.md was
# written: puts the notes of this version in docs/release-notes.md (shown in the app), builds the signed release APK
# and copies it to dist/ under a versioned name and under a fixed one (the latest-download link and Downloader code).
set -euo pipefail
version="$1"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+ ]] || { echo "bad version: $version" >&2; exit 1; }

# the section of this version in CHANGELOG.md: from its heading to the next version heading
{
  echo "# XtraKick TV $version"
  echo
  awk 'f && /^##? \[?[0-9]+\.[0-9]+\.[0-9]+/ {exit} f {print} /^##? \[?[0-9]+\.[0-9]+\.[0-9]+/ && !f {f=1}' CHANGELOG.md
} > docs/release-notes.md

args=(-PVERSION_NAME="$version")
if [[ -n "${RELEASE_KEYSTORE_BASE64:-}" ]]; then
  echo "$RELEASE_KEYSTORE_BASE64" | base64 -d > "$RUNNER_TEMP/release-keystore.jks"
  args+=(-PRELEASE_KEYSTORE_FILE="$RUNNER_TEMP/release-keystore.jks"
         -PRELEASE_KEYSTORE_PASSWORD="${RELEASE_KEYSTORE_PASSWORD:-}"
         -PRELEASE_KEY_ALIAS="${RELEASE_KEY_ALIAS:-}"
         -PRELEASE_KEY_PASSWORD="${RELEASE_KEY_PASSWORD:-}")
fi
./gradlew assembleRelease --no-daemon --stacktrace "${args[@]}"

mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk "dist/XtraKickTV-$version.apk"
cp app/build/outputs/apk/release/app-release.apk dist/XtraKickTV.apk
