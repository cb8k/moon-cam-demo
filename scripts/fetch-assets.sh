#!/usr/bin/env bash
# Fetch Moon-Cam binary assets (recipe covers, reference photos, sounds,
# gradle wrapper jar) from the v1.3.2 GitHub Release and unpack them into
# the source tree. Binaries are kept out of git history; see
# THIRD_PARTY_NOTICES.md for attribution.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://github.com/cb8k/moon-cam-demo/releases/download/v1.3.2/moon-cam-binary-assets.zip"
SHA="0da230474340d52e244fdd70b516520ab8012cb5b5b67e086f7bcaf65f77b117"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
curl -fL "$URL" -o "$TMP/assets.zip"
echo "$SHA  $TMP/assets.zip" | sha256sum -c -
unzip -o -q "$TMP/assets.zip"
echo "Binary assets installed."
