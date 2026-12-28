#!/usr/bin/env bash
set -uo pipefail

mkdir -p artifacts
adb logcat -c
adb logcat -v threadtime > artifacts/arm64-emulator-logcat.txt &
LOGCAT_PID=$!

cleanup() {
  kill "$LOGCAT_PID" 2>/dev/null || true
  wait "$LOGCAT_PID" 2>/dev/null || true
}
trap cleanup EXIT

RESULT=0

if adb install -r artifacts/apks/app-debug.apk; then
  if adb install -r artifacts/apks/app-debug-androidTest.apk; then
    set +e
    adb shell am instrument -w -r it.droidian.desktop.test/androidx.test.runner.AndroidJUnitRunner \
      2>&1 | tee artifacts/instrumentation.txt
    RESULT=${PIPESTATUS[0]}
    set -e
  else
    echo "Instrumentation APK installation failed." | tee artifacts/instrumentation.txt
    RESULT=1
  fi
else
  echo "Application APK installation failed." | tee artifacts/instrumentation.txt
  RESULT=1
fi

adb shell dumpsys activity activities > artifacts/activities.txt 2>&1 || true
adb shell ps -A > artifacts/processes.txt 2>&1 || true
exit "$RESULT"
