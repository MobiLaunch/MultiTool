#!/usr/bin/env bash
set -uo pipefail

mkdir -p app/build/android-test-diagnostics

gradle assembleDebugAndroidTest
build_status=$?
if [ "$build_status" -ne 0 ]; then
  echo "Android instrumentation APK build failed: $build_status"
  exit "$build_status"
fi

adb wait-for-device

# Emulator package-manager startup can briefly drop the ADB connection under CI
# load. Retry installs after confirming Android has completed boot and package
# service calls are responding instead of failing the entire instrumentation job.
wait_for_package_manager() {
  local attempt
  for attempt in 1 2 3 4 5 6; do
    if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] &&
       adb shell cmd package list packages >/dev/null 2>&1; then
      return 0
    fi
    echo "Waiting for Android package manager (attempt $attempt/6)..."
    sleep 5
    adb wait-for-device
  done
  echo "Android package manager did not become ready."
  return 1
}

install_apk() {
  local apk="$1"
  local label="$2"
  local attempt
  for attempt in 1 2 3; do
    wait_for_package_manager || return 1
    echo "Installing $label (attempt $attempt/3)..."
    if adb install -r "$apk"; then
      return 0
    fi
    echo "$label installation failed; reconnecting to emulator before retry."
    adb reconnect offline >/dev/null 2>&1 || true
    sleep $((attempt * 5))
    adb wait-for-device
  done
  echo "$label installation failed after 3 attempts."
  return 1
}

if ! install_apk app/build/outputs/apk/debug/app-debug.apk "debug APK"; then
  echo "Debug APK installation failed."
  exit 1
fi

if ! install_apk app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "instrumentation APK"; then
  echo "Instrumentation APK installation failed."
  exit 1
fi

adb logcat -c
adb logcat -b all -v threadtime > app/build/android-test-logcat.txt 2>&1 &
logcat_pid=$!

adb shell am instrument -w -r com.mobilaunch.multitool.debug.test/androidx.test.runner.AndroidJUnitRunner
test_status=$?

sleep 2
kill "$logcat_pid" >/dev/null 2>&1 || true
wait "$logcat_pid" >/dev/null 2>&1 || true

adb shell dumpsys activity exit-info com.mobilaunch.multitool.debug > app/build/android-test-diagnostics/exit-info.txt 2>&1 || true
adb root >/dev/null 2>&1 || true
adb wait-for-device || true
adb shell ls -la /data/tombstones > app/build/android-test-diagnostics/tombstone-list.txt 2>&1 || true
adb pull /data/tombstones app/build/android-test-diagnostics/tombstones >/dev/null 2>&1 || true

exit "$test_status"
