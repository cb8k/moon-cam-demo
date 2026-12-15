#!/usr/bin/env bash
# Fetch Moon-Cam binary assets (recipe covers, reference photos, sounds,
# gradle wrapper jar) from the v1.1.1 GitHub Release and unpack them into
# the source tree. Binaries are kept out of git history; see
# THIRD_PARTY_NOTICES.md for attribution.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://github.com/kinggoer2088/moon-cam-demo/releases/download/v1.1.1/moon-cam-binary-assets.zip"
SHA="ac06394d0e1c4e2969b3f13010caf105f5ba58b7327ee989780fffdec7174a75"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
curl -fL "$URL" -o "$TMP/assets.zip"
echo "$SHA  $TMP/assets.zip" | sha256sum -c -
unzip -o -q "$TMP/assets.zip"
echo "Binary assets installed."
