#!/usr/bin/env bash
set -euo pipefail

mkdir -p device-diagnostics
status=0
if [[ -n "${CANDIDATE_APK:-}" ]]; then
  # These hashes come from the signing job, not from the downloaded artifact.
  python3 scripts/release_apk.py hash --candidate "$BASELINE_APK" --expected "$BASELINE_SHA256"
  python3 scripts/release_apk.py hash --candidate "$CANDIDATE_APK" --expected "$CANDIDATE_SHA256"
  baseline=("$BASELINE_APK")
  candidate=("$CANDIDATE_APK")
  fixture=(--stable-fixture --metrics device-diagnostics/signed-release-smoke.json)
else
  # Historical published-pair diagnostic, not the automated release gate.
  baseline=(baseline/*.apk)
  candidate=(candidate/*.apk)
  fixture=()
fi
python3 scripts/device_acceptance.py --serial emulator-5554 --package app.komori.reader \
  --baseline "${baseline[@]}" --candidate "${candidate[@]}" --seed-disposable-fixture "${fixture[@]}" \
  2>&1 | tee device-diagnostics/acceptance.log || status=$?

# Capture while android-emulator-runner still owns a live device; never wait forever.
timeout 15s adb logcat -d > device-diagnostics/device-log.txt || true
timeout 15s adb exec-out screencap -p > device-diagnostics/screen-after.png || true
timeout 15s adb shell uiautomator dump /data/local/tmp/komori-upgrade-final.xml || true
timeout 15s adb exec-out cat /data/local/tmp/komori-upgrade-final.xml > device-diagnostics/window-after.xml || true
timeout 15s adb shell dumpsys activity activities > device-diagnostics/activities-after.txt || true
exit "$status"
