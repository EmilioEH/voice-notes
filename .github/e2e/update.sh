#!/usr/bin/env bash
# Two versions signed with the app's real key: the newer one installs over the older and nothing is lost.
set -eu
PKG=com.emilioeh.voxmotif
CODE=com.emilioeh.voicenotes
OUT=e2e-results
mkdir -p "$OUT"
run() {
  adb shell am instrument -w -e class "$CODE.e2e.UpdateTest#$1" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/$1.txt"
  grep -qE "^OK \(1 test\)" "$OUT/$1.txt"
}
adb shell settings put global hide_error_dialogs 1
sleep 30
adb install apks/old-app.apk
adb install apks/test.apk
run t01_fill
adb install -r apks/new-app.apk
adb shell dumpsys package $PKG | grep -E "versionCode|versionName"
run t02_kept
echo "The update installed and kept everything."
