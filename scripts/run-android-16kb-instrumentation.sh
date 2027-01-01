#!/usr/bin/env bash
set -euo pipefail

adb wait-for-device
PAGE_SIZE="$(adb shell getconf PAGE_SIZE | tr -d '\r')"
echo "Android runtime page size: $PAGE_SIZE"
if [[ "$PAGE_SIZE" != "16384" ]]; then
  echo "FAIL: expected a 16 KB page-size emulator (16384), got $PAGE_SIZE" >&2
  exit 1
fi

bash scripts/run-android-instrumentation.sh
