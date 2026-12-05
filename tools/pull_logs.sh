#!/usr/bin/env bash
# Pull the run log off the device (debug builds only: run-as needs debuggable=true).
set -euo pipefail

cd "$(dirname "$0")/.."
ADB="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}/platform-tools/adb"
OUT="${1:-runs-$(date +%Y%m%d-%H%M%S).jsonl}"

"$ADB" exec-out run-as com.skat.coupondash cat files/runs.jsonl > "$OUT" || {
  echo "failed: is the app installed as a debug build and the device connected?" >&2
  exit 1
}

echo "wrote $OUT ($(wc -l < "$OUT") lines)"
