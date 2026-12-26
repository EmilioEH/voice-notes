#!/usr/bin/env bash
# Closes the app for real the way Android does (signal 9, which needs a root shell), and checks which closes get
# the "closed unexpectedly" message on the next open. Called by update-check.yml after beside.sh.
set -u
P=com.emilioeh.voxmotif
CODE=com.emilioeh.voicenotes
OUT=e2e-results; mkdir -p "$OUT/shots"
result=0
adb root >/dev/null; sleep 5; adb wait-for-device
adb shell id | grep -q "uid=0" || { echo "::error::No root shell"; exit 1; }
adb uninstall $P.test >/dev/null 2>&1; adb uninstall $P >/dev/null 2>&1
adb install -r apks/new-app.apk >/dev/null || exit 1
adb shell pm grant $P android.permission.RECORD_AUDIO; adb shell pm grant $P android.permission.POST_NOTIFICATIONS
open() { adb shell am start -W -n $P/$CODE.MainActivity >/dev/null; sleep 6; }
home() { adb shell input keyevent KEYCODE_HOME; sleep 4; }
state() { adb shell "cd /data/data/$P/files/diag/runs && cat \$(ls | tail -1)/state.json"; echo; }
kill9() { adb shell "kill -9 \$(pidof $P)"; sleep 3; }
exits() { adb shell dumpsys activity exit-info $P | grep -E "reason=|importance=" | head -2; }
expect() { # <name> <yes|no>
  open
  adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1; adb shell cat /sdcard/w.xml > "$OUT/closes-$1.xml"
  adb exec-out screencap -p > "$OUT/shots/closes-$1.png"
  local got=no; grep -q "closed unexpectedly" "$OUT/closes-$1.xml" && got=yes
  if [ $got = "$2" ]; then echo "CLOSES $1: message $got, as it should be"; else echo "CLOSES $1: message $got, WRONG"; result=1; fi
  [ $got = yes ] && grep -oE "(Type|When|Vox Motif was|Last step before it closed)[^&]*" "$OUT/closes-$1.xml" | head -4
  # A fresh start for the next one, without a close that counts.
  adb shell am force-stop $P; sleep 2
}
open; adb shell am force-stop $P
open; home; echo "state: $(state)"; kill9; exits; expect background no
open; echo "state: $(state)"; kill9; exits; expect on-screen yes
open; adb shell am start -W -a $CODE.action.RECORD -n $P/$CODE.MainActivity >/dev/null; sleep 6; home; echo "state: $(state)"; kill9; exits; expect recording yes
open; home; adb shell am crash $P; sleep 3; exits; expect crash-in-background yes
open; home; adb shell "kill -11 \$(pidof $P)"; sleep 5; exits; expect engine-crash-in-background yes
exit $result
