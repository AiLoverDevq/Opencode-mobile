#!/usr/bin/env bash
# android-emulator-runner executes each YAML script line in a separate /bin/sh.
# Keep pipeline status and EXIT diagnostics in this single explicit bash process.
set -euo pipefail
mkdir -p build/ui-smoke
collect_diagnostics() {
  result=$?
  trap - EXIT
  set +e
  adb logcat -d > build/ui-smoke/logcat.txt
  adb pull /sdcard/Android/data/dev.openport.mobile/files/original-ui-proof/. build/ui-smoke
  exit "$result"
}
trap collect_diagnostics EXIT
adb logcat -c
timeout --kill-after=10 240 adb shell am instrument -w -r \
  dev.openport.mobile.test/androidx.test.runner.AndroidJUnitRunner | tee build/ui-smoke/ui-test.log
grep -q 'OK (1 test)' build/ui-smoke/ui-test.log
