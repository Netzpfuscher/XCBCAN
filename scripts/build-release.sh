#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

VERSION="$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts | head -1)"
DIST="$ROOT/dist"
mkdir -p "$DIST"

./gradlew :app:testDebugUnitTest :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk \
   "$DIST/XCB-CAN-Studio-${VERSION}-universal.apk"

./gradlew :app:assembleRelease -PxcbArm64Only=true
cp app/build/outputs/apk/release/app-arm64-v8a-release.apk \
   "$DIST/XCB-CAN-Studio-${VERSION}-arm64-v8a.apk"

echo
echo "Release artifacts:"
ls -lh "$DIST"/*.apk
