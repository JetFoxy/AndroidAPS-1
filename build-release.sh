#!/bin/bash
set -e

echo "Building AndroidAPS release APK..."
echo "Branch: $(git rev-parse --abbrev-ref HEAD)"
echo "Keystore: /Users/jetcat/Downloads/123.jks"
echo ""

./gradlew :app:assembleFullRelease \
  -Pandroid.injected.signing.store.file=/Users/jetcat/Projects/Dia/AndroidAPS/123.jks \
  -Pandroid.injected.signing.store.password=123456 \
  -Pandroid.injected.signing.key.alias=key0 \
  -Pandroid.injected.signing.key.password=123456

echo ""
echo "Build complete. Checking for APK..."
if [ -f "app/build/outputs/apk/full/release/app-full-release.apk" ]; then
    APK_PATH="app/build/outputs/apk/full/release/app-full-release.apk"
    APK_SIZE=$(ls -lh "$APK_PATH" | awk '{print $5}')
    echo "✓ APK created: $APK_PATH ($APK_SIZE)"
else
    echo "✗ APK not found at expected location"
    find app/build/outputs -name "*.apk" -type f 2>/dev/null || echo "No APKs found"
fi
