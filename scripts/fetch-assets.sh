#!/usr/bin/env bash
# Fetch Moon-Cam binary assets (recipe covers, reference photos, sounds,
# gradle wrapper jar) from the v1.4.0 GitHub Release and unpack them into
# the source tree. Binaries are kept out of git history; see
# THIRD_PARTY_NOTICES.md for attribution.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://github.com/cb8k/moon-cam-demo/releases/download/v1.4.0/moon-cam-binary-assets.zip"
SHA="63148e70d37ddb8e53615496f7c8f0e702d774d784260244a5d7a107f4d62d51"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
curl -fL "$URL" -o "$TMP/assets.zip"
echo "$SHA  $TMP/assets.zip" | sha256sum -c -
unzip -o -q "$TMP/assets.zip"
echo "Binary assets installed."
