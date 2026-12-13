#!/usr/bin/env bash
# Runs the end-to-end tests on the emulator one at a time and writes e2e-results/results.md.
# Called by .github/workflows/e2e.yml once the emulator has booted.
set -u
PKG=com.emilioeh.voicenotes
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
OUT=e2e-results
mkdir -p "$OUT/logs" "$OUT/logcat" "$OUT/shots"

TESTS="${E2E_TESTS:-MainFlowsTest#t01_firstLaunch_permissions_andRecording MainFlowsTest#t02_noteScreen_andPlayer MainFlowsTest#t03_stillToDo_andCheckboxes MainFlowsTest#t04_agreements_andSpeakerNames MainFlowsTest#t05_lightAndDarkThemes MainFlowsTest#t06_configChange_duringPlayback MainFlowsTest#t07_makeNotes_whisperTiny MainFlowsTest#t08_summaryModel_agreementsSummaryTodos}"

{
  echo "Device: $(adb shell getprop ro.product.model | tr -d '\r'), Android $(adb shell getprop ro.build.version.release | tr -d '\r') (API $(adb shell getprop ro.build.version.sdk | tr -d '\r')), $(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
  echo "CPU flags: $(adb shell grep -m1 flags /proc/cpuinfo | tr -d '\r' | grep -oE 'avx2|avx|fma|f16c|sse4_2' | sort -u | tr '\n' ' ')"
  echo "Memory: $(adb shell grep MemTotal /proc/meminfo | tr -d '\r')"
} | tee "$OUT/device.txt"

# Let the freshly booted emulator settle, and keep Android's "isn't responding" boxes out of the way
# (the 2-core emulator is slow; those boxes are about the emulator, not the app).
adb shell settings put global hide_error_dialogs 1
sleep 45

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

echo "| Flow | Result | Time | What broke |" > "$OUT/results.md"
echo "|---|---|---|---|" >> "$OUT/results.md"
fails=0
for t in $TESTS; do
  name="${t#*#}"
  echo "::group::$t"
  adb logcat -c
  adb shell am force-stop $PKG
  if [[ "$name" == t01_* ]]; then
    # The first-launch flow needs the app as new: no permissions given yet.
    for perm in android.permission.RECORD_AUDIO android.permission.POST_NOTIFICATIONS; do
      adb shell pm revoke $PKG $perm 2>/dev/null
      adb shell pm clear-permission-flags $PKG $perm user-set user-fixed 2>/dev/null
    done
  fi
  start=$(date +%s)
  timeout "${E2E_TEST_TIMEOUT:-2400}" adb shell am instrument -w -e class "$PKG.e2e.$t" "$RUNNER" > "$OUT/logs/$name.txt" 2>&1
  secs=$(( $(date +%s) - start ))
  adb logcat -d -b main,system,crash > "$OUT/logcat/$name.txt" 2>&1
  # A test that ran out of time: note where the app's main thread was.
  if [ "$secs" -ge "${E2E_TEST_TIMEOUT:-2400}" ]; then
    pid=$(adb shell pidof $PKG | tr -d '\r')
    [ -n "$pid" ] && adb shell "kill -3 $pid" && sleep 5 && adb shell "cat /data/anr/traces.txt 2>/dev/null || ls /data/anr" > "$OUT/logcat/$name-threads.txt" 2>&1
    adb logcat -d -b main,system,crash > "$OUT/logcat/$name.txt" 2>&1
  fi
  cat "$OUT/logs/$name.txt"
  if grep -q "^OK (1 test)" "$OUT/logs/$name.txt"; then
    result="pass"; why=""
  else
    result="FAIL"; fails=$((fails + 1))
    why=$(grep -m1 -E "AssertionError|Exception|Error:|shortMsg|Problems:" "$OUT/logs/$name.txt" | tr '|' '/' | cut -c1-300)
    [ -z "$why" ] && why="no result (timed out or the runner stopped)"
    crash=$(grep -m1 -E "FATAL EXCEPTION|Fatal signal" "$OUT/logcat/$name.txt" | cut -c1-200)
    [ -n "$crash" ] && why="$why · app crash: $crash"
  fi
  echo "| $name | $result | ${secs}s | $why |" >> "$OUT/results.md"
  grep "VoiceNotesE2E" "$OUT/logcat/$name.txt" | tail -40
  if [ "$result" = "FAIL" ]; then
    echo "--- crash stacks"
    grep -A40 -E "FATAL EXCEPTION|Fatal signal" "$OUT/logcat/$name.txt" | head -120
    echo "--- errors"
    grep -E " [EW] (AndroidRuntime|MediaPlayer|AudioTrack|AudioFlinger|VoiceNotes|VoiceLab|DownloadManager|Models|libc)" "$OUT/logcat/$name.txt" | tail -40
  fi
  echo "::endgroup::"
done

# Screenshots live in the app's own files; read them as the app (debug build).
adb pull "/sdcard/Android/data/$PKG/files/e2e-shots/." "$OUT/shots/" \
  || adb exec-out run-as $PKG sh -c "cd /sdcard/Android/data/$PKG/files/e2e-shots && tar cf - ." | tar xf - -C "$OUT/shots" \
  || echo "couldn't pull screenshots"
ls -la "$OUT/shots"

cat "$OUT/results.md"
echo "$fails" > "$OUT/failures.txt"
exit 0
