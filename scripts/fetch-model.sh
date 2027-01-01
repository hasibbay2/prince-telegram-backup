#!/usr/bin/env bash
# Downloads the face-embedding model that ships inside the APK and verifies
# its SHA-256. The model binary is not stored in this repository; the pinned
# upstream copy below is byte-identical to the bundled one (hash-checked).
set -euo pipefail

MODEL_URL="https://raw.githubusercontent.com/hugocornellier/face_detection_tflite/4a533e273fcced0d9c0b2f272655b15d9e994d0a/assets/models/intel0095_float32.tflite"
MODEL_SHA256="0dd1addf3b165e61b1f1a1a957eeeaf1b9ce0c33472d48faa52b92a4fc9a83a0"
DEST="$(cd "$(dirname "$0")/.." && pwd)/android/app/src/main/assets/models/intel0095_float32.tflite"

mkdir -p "$(dirname "$DEST")"
if [ -f "$DEST" ] && echo "$MODEL_SHA256  $DEST" | sha256sum -c - >/dev/null 2>&1; then
  echo "Model already present and verified: $DEST"
  exit 0
fi

curl -fL --retry 3 -o "$DEST.tmp" "$MODEL_URL"
echo "$MODEL_SHA256  $DEST.tmp" | sha256sum -c -
mv "$DEST.tmp" "$DEST"
echo "Model downloaded and verified: $DEST"
