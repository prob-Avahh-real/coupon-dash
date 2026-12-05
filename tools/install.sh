#!/usr/bin/env bash
# Build, install and launch 手快 on the connected device.
set -euo pipefail

cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"

GRADLE=$(ls "$HOME"/.gradle/wrapper/dists/gradle-8.11.1-bin/*/gradle-8.11.1/bin/gradle | head -1)
ADB="$ANDROID_HOME/platform-tools/adb"
PKG=com.skat.coupondash

echo "== device"
"$ADB" devices -l

echo "== build"
"$GRADLE" assembleDebug --console=plain

echo "== install"
"$ADB" install -r app/build/outputs/apk/debug/app-debug.apk

echo "== grant notification permission"
"$ADB" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true

echo "== launch"
"$ADB" shell am start -n "$PKG/.MainActivity"
"$ADB" shell dumpsys window | grep -E "mCurrentFocus" | head -2
