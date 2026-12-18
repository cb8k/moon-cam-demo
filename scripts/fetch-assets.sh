#!/usr/bin/env bash
# Fetch Moon-Cam binary assets (recipe covers, reference photos, sounds,
# gradle wrapper jar) from the v1.5.3 GitHub Release and unpack them into
# the source tree. Binaries are kept out of git history; see
# THIRD_PARTY_NOTICES.md for attribution.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://github.com/cb8k/moon-cam-demo/releases/download/v1.5.3/moon-cam-binary-assets.zip"
SHA="587ec30636dcbd0de5f014486823d2dec1c7580f8abc58ff49a26ac8d08c5f64"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
curl -fL "$URL" -o "$TMP/assets.zip"
echo "$SHA  $TMP/assets.zip" | sha256sum -c -
unzip -o -q "$TMP/assets.zip"
echo "Binary assets installed."
