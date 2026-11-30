#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

GRADLE_CMD="./gradlew"
if [ ! -x "$GRADLE_CMD" ]; then
  if command -v gradle >/dev/null 2>&1; then
    GRADLE_CMD="gradle"
  else
    echo "ERROR: Neither ./gradlew nor gradle was found on PATH."
    exit 1
  fi
fi

if [ -z "${KEYSTORE_PATH:-}" ] || [ ! -f "${KEYSTORE_PATH:-}" ]; then
  TEMP_KS="/tmp/captionpro_release_upload.jks"
  rm -f "$TEMP_KS"
  keytool -genkeypair -v \
    -keystore "$TEMP_KS" \
    -storetype PKCS12 \
    -storepass "captionpro_release_pass" \
    -keypass "captionpro_release_pass" \
    -alias upload \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=CaptionProAI, OU=Mobile, O=CaptionProAI, L=Unknown, ST=Unknown, C=US" >/dev/null 2>&1
  export KEYSTORE_PATH="$TEMP_KS"
  export STORE_PASSWORD="captionpro_release_pass"
  export KEY_PASSWORD="captionpro_release_pass"
fi

ATTEMPT=1
MAX_ATTEMPTS=2
while [ $ATTEMPT -le $MAX_ATTEMPTS ]; do
  echo "Building release APK (attempt $ATTEMPT/$MAX_ATTEMPTS)..."
  if "$GRADLE_CMD" :app:assembleRelease; then
    break
  fi
  if [ $ATTEMPT -eq $MAX_ATTEMPTS ]; then
    echo "ERROR: Release APK build failed."
    exit 1
  fi
  ATTEMPT=$((ATTEMPT + 1))
  "$GRADLE_CMD" --refresh-dependencies :app:assembleRelease || true
done

mkdir -p "$ROOT_DIR/release"
SOURCE_APK="$(find "$ROOT_DIR/app/build/outputs/apk/release" -maxdepth 2 -name "*.apk" | head -n 1)"
if [ -z "$SOURCE_APK" ] || [ ! -f "$SOURCE_APK" ]; then
  echo "ERROR: Release APK not found in app/build/outputs/apk/release/"
  exit 1
fi

cp "$SOURCE_APK" "$ROOT_DIR/release/CaptionProAI.apk"

if [ ! -s "$ROOT_DIR/release/CaptionProAI.apk" ]; then
  echo "ERROR: release/CaptionProAI.apk is missing or 0 bytes."
  exit 1
fi

echo "Release APK verified: $ROOT_DIR/release/CaptionProAI.apk ($(wc -c < "$ROOT_DIR/release/CaptionProAI.apk") bytes)"
