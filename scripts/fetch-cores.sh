#!/usr/bin/env bash
# Fetch pinned cores for Styx v0.1.0 (arm64-v8a only) and verify SHA-256.
#   Xray:    2dust/AndroidLibXrayLite libv2ray.aar  -> android/app/libs/
#   Aether:  CluvexStudio/Aether android-arm64      -> jniLibs libaether.so
#   Psiphon: pt/psiphon-tunnel-core inside the Aether archive -> libpsiphon.so
set -euo pipefail
cd "$(dirname "$0")/.."

XRAY_VERSION="v26.12.22"
XRAY_SHA256="6dd2e2a0d7a07713790b96109020667594db920153c5a0e924a7dbfa166330e0"
AETHER_VERSION="v2.5.0"
AETHER_SHA256="24e5ada7cab528da4c876c6686c3b67f3500a70e4a146139f18a620800c12c5f"

LIBS="android/app/libs"
JNI="android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$LIBS" "$JNI"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

verify() { # file expected
  echo "$2  $1" | sha256sum -c -
}

if [ ! -s "$LIBS/libv2ray.aar" ]; then
  echo "Downloading libv2ray.aar $XRAY_VERSION"
  curl --fail --location --retry 3 --max-time 600 \
    "https://github.com/2dust/AndroidLibXrayLite/releases/download/$XRAY_VERSION/libv2ray.aar" \
    -o "$tmp/libv2ray.aar"
  verify "$tmp/libv2ray.aar" "$XRAY_SHA256"
  cp "$tmp/libv2ray.aar" "$LIBS/libv2ray.aar"
else
  verify "$LIBS/libv2ray.aar" "$XRAY_SHA256"
fi

if [ ! -s "$JNI/libaether.so" ] || [ ! -s "$JNI/libpsiphon.so" ]; then
  echo "Downloading Aether $AETHER_VERSION (android-arm64)"
  curl --fail --location --retry 3 --max-time 600 \
    "https://github.com/CluvexStudio/Aether/releases/download/$AETHER_VERSION/aether-android-arm64.tar.gz" \
    -o "$tmp/aether.tar.gz"
  verify "$tmp/aether.tar.gz" "$AETHER_SHA256"
  mkdir -p "$tmp/aether"
  tar xzf "$tmp/aether.tar.gz" -C "$tmp/aether"
  install -m 755 "$tmp/aether/aether" "$JNI/libaether.so"
  install -m 755 "$tmp/aether/pt/psiphon-tunnel-core" "$JNI/libpsiphon.so"
fi

echo "Cores ready:"
ls -la "$LIBS" "$JNI"
