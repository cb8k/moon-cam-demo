#!/usr/bin/env bash
# Fetch Moon-Cam binary assets (recipe covers, reference photos, sounds,
# gradle wrapper jar) from the v1.4.1 GitHub Release and unpack them into
# the source tree. Binaries are kept out of git history; see
# THIRD_PARTY_NOTICES.md for attribution.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://github.com/cb8k/moon-cam-demo/releases/download/v1.4.1/moon-cam-binary-assets.zip"
SHA="462c663459099470468275426b3c1de06ac5039b083be3f4d42d40d70f5a9cdc"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
curl -fL "$URL" -o "$TMP/assets.zip"
echo "$SHA  $TMP/assets.zip" | sha256sum -c -
unzip -o -q "$TMP/assets.zip"
echo "Binary assets installed."
