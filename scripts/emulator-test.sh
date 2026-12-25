#!/usr/bin/env bash
# Runs the instrumented tests on the emulator that is already started. The Gradle task would
# uninstall the app at the end and delete the screenshots with it, so this does the steps itself.
set -uo pipefail
app=com.custom.v2rayn.android
out=emulator-results
mkdir -p "$out"
adb logcat -c || true
./gradlew installDebug installDebugAndroidTest -PABI_FILTERS=x86_64 --stacktrace || exit 1
adb shell am instrument -w "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/result.txt"
adb root > /dev/null 2>&1; sleep 2; adb wait-for-device
adb pull "/sdcard/Android/data/$app/files/screenshots" "$out/" || true
adb logcat -d > "$out/logcat.txt" || true
# "am instrument" ends with 0 even when tests fail.
grep -q '^OK (' "$out/result.txt"
