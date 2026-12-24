#!/usr/bin/env bash
# Fills the old app, installs the new one over it and checks nothing is lost. Called by update-check.yml.
set -eu
PKG=com.emilioeh.voicenotes
OUT=e2e-results
mkdir -p "$OUT/shots"
run() {
  adb shell am instrument -w -e class "$PKG.e2e.UpdateTest#$1" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/$1.txt"
  grep -qE "^OK \(1 test\)" "$OUT/$1.txt"
}
adb shell settings put global hide_error_dialogs 1
sleep 30
adb uninstall $PKG.test >/dev/null 2>&1 || true
adb uninstall $PKG >/dev/null 2>&1 || true
adb install apks/old-app.apk
adb install apks/old-test.apk
run t01_fill
adb install -r apks/new-app.apk
adb install -r apks/new-test.apk
result=0
run t02_kept || result=1
adb logcat -d -s VoiceNotesE2E:V AndroidRuntime:E | tail -40
adb pull "/sdcard/Android/data/$PKG/files/e2e-shots/." "$OUT/shots/" || echo "couldn't pull screenshots"
exit $result
