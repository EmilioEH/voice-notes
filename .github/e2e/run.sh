#!/usr/bin/env bash
# Runs the end-to-end tests on the emulator one at a time and writes e2e-results/results.md.
# Called by .github/workflows/e2e.yml once the emulator has booted.
set -u
PKG=com.emilioeh.voxmotif
CODE=com.emilioeh.voicenotes
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
OUT=e2e-results
mkdir -p "$OUT/logs" "$OUT/logcat" "$OUT/shots"

TESTS="${E2E_TESTS:-MainFlowsTest#t01_firstLaunch_permissions_andRecording MotionTest#t01_movesOn_opensAndComesToRest MainFlowsTest#t02_noteScreen_andPlayer MainFlowsTest#t03_todosPage_andCheckboxes MainFlowsTest#t04_agreements_andSpeakerNames MainFlowsTest#t05_lightAndDarkThemes MainFlowsTest#t06_configChange_duringPlayback MainFlowsTest#t07_makeNotes_whisperTiny MainFlowsTest#t08_summaryModel_agreementsSummaryTodos MainFlowsTest#t09_speakerLabels_english_andRerunKeepsWork MainFlowsTest#t10_longRecording_readInParts_keepsTheEnd SearchTest#t01_indexAndSearch_findsTheRightPassage FolderIdeasTest#t01_suggestsTheRightFolder_moveAndNo FolderIdeasTest#t02_vagueFolderGetsNothing_alikeItemsGetANewFolder MainFlowsTest#t11_recapPage MainFlowsTest#t12_waysIn_landRight_andBackGoesToToday NotesQualityTest#t01_everydayRecordings_noDecisionsOrTodos_recapStaysShort AskTest#t01_askWhileListening_answersFromThePieceThenItsFolder}"

{
  echo "Device: $(adb shell getprop ro.product.model | tr -d '\r'), Android $(adb shell getprop ro.build.version.release | tr -d '\r') (API $(adb shell getprop ro.build.version.sdk | tr -d '\r')), $(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
  echo "CPU flags: $(adb shell grep -m1 flags /proc/cpuinfo | tr -d '\r' | grep -oE 'avx2|avx|fma|f16c|sse4_2' | sort -u | tr '\n' ' ')"
  echo "Memory: $(adb shell grep MemTotal /proc/meminfo | tr -d '\r')"
} | tee "$OUT/device.txt"

# Let the freshly booted emulator settle, and keep Android's "isn't responding" boxes out of the way
# (the 2-core emulator is slow; those boxes are about the emulator, not the app).
adb shell settings put global hide_error_dialogs 1
sleep 45

# Take off any copy left on the emulator from an earlier run (it can fill the storage or be signed with
# another key, and then the new build doesn't install and the tests run the old one).
adb uninstall $PKG.test >/dev/null 2>&1 || true
adb uninstall $PKG >/dev/null 2>&1 || true
adb shell df -h /data | tail -1 || true
adb install -r app/build/outputs/apk/debug/app-debug.apk || { echo "::error::The app didn't install on the emulator"; exit 1; }
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || { echo "::error::The tests didn't install on the emulator"; exit 1; }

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
  # Live view in the job log: the test's own steps, crashes, and every minute what's using the CPU,
  # so a test that gets stuck still shows where.
  timeout -k 10 "${E2E_TEST_TIMEOUT:-2400}" adb logcat -v time VoiceNotesE2E:V AndroidRuntime:E TestRunner:I ActivityManager:W Choreographer:I *:S &
  live=$!
  ( while sleep 60; do echo "--- top at +$(( $(date +%s) - start ))s"; timeout -k 5 20 adb shell top -b -n 1 -m 6 2>&1 | tail -8; done ) &
  watch=$!
  # A test that logs "PLEASE CALL" gets a phone call, which rings for twelve seconds and is hung up.
  call=
  if [[ "$name" == t35_* ]]; then
    adb logcat -c
    ( grep -q -m1 "PLEASE CALL" < <(timeout -k 5 1200 adb logcat -v raw VoiceNotesE2E:I '*:S'); adb emu gsm call 5550123; sleep 12; adb emu gsm cancel 5550123 ) &
    call=$!
  fi
  timeout -k 15 "${E2E_TEST_TIMEOUT:-2400}" adb shell am instrument -w -e class "$CODE.e2e.$t" "$RUNNER" > "$OUT/logs/$name.txt" 2>&1
  secs=$(( $(date +%s) - start ))
  kill $watch $live $call 2>/dev/null; wait $live 2>/dev/null
  [ -n "$call" ] && { pkill -f "logcat -v raw VoiceNotesE2E" || true; }
  timeout -k 5 120 adb logcat -d -b main,system,crash > "$OUT/logcat/$name.txt" 2>&1
  # A test that ran out of time: note where the app's main thread was.
  if [ "$secs" -ge "${E2E_TEST_TIMEOUT:-2400}" ]; then
    pid=$(timeout -k 5 20 adb shell pidof $PKG | tr -d '\r')
    [ -n "$pid" ] && timeout -k 5 20 adb shell "kill -3 $pid" && sleep 5
    # The emulator image allows root, which can read the thread dump.
    timeout -k 5 30 adb root; sleep 4; timeout -k 5 30 adb wait-for-device
    timeout -k 5 30 adb shell 'cat $(ls -t /data/anr/trace_* | head -1)' > "$OUT/logcat/$name-threads.txt" 2>&1
    echo "--- main thread when it ran out of time"; grep -A40 '^"main"' "$OUT/logcat/$name-threads.txt" | head -60
    timeout -k 5 120 adb logcat -d -b main,system,crash > "$OUT/logcat/$name.txt" 2>&1
  fi
  cat "$OUT/logs/$name.txt"
  if grep -qE "^OK \([0-9]+ tests?\)" "$OUT/logs/$name.txt"; then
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
