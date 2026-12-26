#!/usr/bin/env bash
# The older app saves to a folder; the new one is installed beside it. Called by update-check.yml.
set -u
CODE=com.emilioeh.voicenotes
NEW=com.emilioeh.voxmotif
OLD=com.emilioeh.voicenotes
F=/sdcard/VoxFiles
OUT=e2e-results
mkdir -p "$OUT/shots"
result=0
run() { # <app> <test>
  adb shell am instrument -w -e class "$CODE.e2e.BesideTest#$2" "$1.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/$2.txt"
  grep -qE "^OK \(1 test\)" "$OUT/$2.txt" || { result=1; echo "$2 FAILED"; }
  adb pull "/sdcard/Android/data/$1/files/e2e-shots/." "$OUT/shots/" >/dev/null 2>&1 || echo "couldn't pull screenshots"
}
# Every file the older app saved, with its content and when it changed.
older() { adb shell "cd $F && find . -type f -not -path './Vox Motif library/*' -exec md5sum {} + | sort -k2; find . -type f -not -path './Vox Motif library/*' -exec stat -c '%n %Y %s' {} + | sort"; }
adb shell settings put global hide_error_dialogs 1
sleep 30
adb shell mkdir -p $F
adb install apks/old-app.apk && adb install apks/old-test.apk || exit 1
run $OLD t01_olderApp_savesToTheFolder
older | tee "$OUT/older-before.txt"
adb install apks/new-app.apk && adb install apks/new-test.apk || exit 1
echo "Both are installed:"; adb shell pm list packages | grep emilioeh
run $NEW t02_newApp_bringsItIn
older > "$OUT/older-after.txt"
diff "$OUT/older-before.txt" "$OUT/older-after.txt" && echo "The older app's files are as they were." || { result=1; echo "The older app's files CHANGED"; }
adb shell "cd $F && find . | sort"
adb push "$OUT/shots/everything.txt" /data/local/tmp/everything.txt; adb shell chmod 644 /data/local/tmp/everything.txt
adb uninstall $NEW.test; adb uninstall $NEW
adb install apks/new-app.apk && adb install apks/new-test.apk || exit 1
run $NEW t03_freshInstall_bringsItAllBack
older | diff "$OUT/older-before.txt" - && echo "Still as they were." || result=1
[ $result = 0 ] || adb logcat -d -s VoiceNotesE2E:V AndroidRuntime:E VoiceNotes:V | tail -60
cat "$OUT"/t0*.txt | grep -E "^OK|FAIL|Error"
bash .github/e2e/closes.sh || result=1
exit $result
