#!/usr/bin/env bash
set -Eeuo pipefail
source "$(dirname "$0")/_common.sh"
command -v adb >/dev/null 2>&1 || die "adb is required"
devices_out="$(adb devices)"
devices_raw="$(printf '%s\n' "$devices_out" | awk '{gsub(/\r/,"")} NR>1 && $2 == "device" {print $1}')"
devices=()
if [[ -n "$devices_raw" ]]; then
  while IFS= read -r serial; do
    serial="${serial%$'\r'}"
    [[ -n "$serial" ]] && devices+=("$serial")
  done <<< "$devices_raw"
fi
(( ${#devices[@]} == 1 )) || die "exactly one authorized Android device is required (found ${#devices[@]})"
"$ROOT_DIR/scripts/generate-debug-apk.sh"
apk="$(find "$ANDROID_DIR" -type f -path '*/build/outputs/apk/debug/*.apk' -print -quit)"
[[ -n "$apk" ]] || die "debug APK was not generated"
adb -s "${devices[0]}" install -r "$apk"
