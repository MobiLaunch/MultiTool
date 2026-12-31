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

adb install -r app/build/outputs/apk/debug/app-debug.apk
app_install_status=$?
if [ "$app_install_status" -ne 0 ]; then
  echo "Debug APK installation failed: $app_install_status"
  exit "$app_install_status"
fi

adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
test_install_status=$?
if [ "$test_install_status" -ne 0 ]; then
  echo "Instrumentation APK installation failed: $test_install_status"
  exit "$test_install_status"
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
