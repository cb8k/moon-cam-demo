#!/usr/bin/env bash
# Fetch the MediaPipe Pose Landmarker Lite model (Apache License 2.0, Google)
# into the two source-set asset locations that use it. The model binary is
# intentionally not committed to this repository; see THIRD_PARTY_NOTICES.md.
set -euo pipefail

URL="https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task"
SHA256="59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DESTS=(
  "$ROOT/app/src/directorPose/assets/pose_landmarker_lite.task"
  "$ROOT/app/src/isolatedPose/assets/moon_pose/pose_landmarker_lite.task"
)

check() {
  [ -f "$1" ] && [ "$(sha256sum "$1" | cut -d' ' -f1)" = "$SHA256" ]
}

tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT
if check "${DESTS[0]}"; then
  cp "${DESTS[0]}" "$tmp"
else
  echo "Downloading pose_landmarker_lite.task ..."
  curl -fL "$URL" -o "$tmp"
fi

actual="$(sha256sum "$tmp" | cut -d' ' -f1)"
if [ "$actual" != "$SHA256" ]; then
  echo "SHA-256 mismatch: got $actual, expected $SHA256" >&2
  exit 1
fi

for dest in "${DESTS[@]}"; do
  mkdir -p "$(dirname "$dest")"
  cp "$tmp" "$dest"
  echo "Installed $dest"
done
