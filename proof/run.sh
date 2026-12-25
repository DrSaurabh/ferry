#!/usr/bin/env bash
# run.sh <web|files> <api>: inside android-emulator-runner. Results = lines with the logcat tag PROOF.
part=$1 api=$2; P=app.ferry.proof; F=android/ci/fixtures
s() { timeout 60 adb shell "$@" | tr -d '\r'; }
run() { echo "== $*"; timeout "$1" adb shell am instrument -w "${@:2}" $P.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tail -25; }
dump() { echo "=== PROOF lines"; timeout 60 adb logcat -d -v raw -s PROOF:I | tr -d '\r' | grep '^P[0-9]'
  mkdir -p shots/in; for n in $(s run-as $P ls files/shots 2>/dev/null); do timeout 20 adb exec-out run-as $P cat files/shots/$n > shots/in/$n; done; timeout 90 adb pull /sdcard/Android/data/$P/files/shots shots 2>&1 | tail -1
  for f in $(find shots -name '*.png' | head -40); do echo "FERRY_PNG_BEGIN $(basename "$f")"; base64 -w 0 "$f"; echo; echo FERRY_PNG_END; done; }
trap dump EXIT
timeout 20 adb shell settings put global hide_error_dialogs 1; adb logcat -G 16M; adb logcat -c
s settings put global policy_control immersive.full=*; s settings put secure immersive_mode_confirmations confirmed
adb install -r apks/app-debug.apk; adb install -r apks/app-debug-androidTest.apk
if [ "$part" = dens ]; then
  run 400 -e class $P.PagingTest#t11_last -e layout phone
  [ "$api" = 34 ] && for d in 394 408 420 500 612; do s wm density $d; sleep 4; run 120 -e class $P.PagingTest#t7_density -e layout dens; done; exit 0
fi
if [ "$part" != files ]; then
  s wm size; s wm density; run 900 -e class $P.PagingTest -e layout $part; exit 0
fi
s "mount | grep -E \"sdcard|emulated\"" | head -3
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE; do [ "$api" -lt 29 ] && s pm grant $P android.permission.$p; done
run 300 -e class $P.FilesTest#date
echo "--- after the rescan, seen by the shell"; s "ls -l /sdcard/Pictures/Proof /sdcard/Movies/Proof /sdcard/Download/Proof"
s mkdir -p /sdcard/Download/sub; adb push $F/report.pdf /sdcard/Download/other.pdf; adb push $F/report.pdf /sdcard/Download/sub/deep.pdf
adb push $F/report.pdf /sdcard/Download/other.epub; adb push $F/notes-long.txt /sdcard/Download/other.txt; adb push $F/gps.jpg /sdcard/Download/gps.jpg
for p in READ_EXTERNAL_STORAGE READ_MEDIA_IMAGES READ_MEDIA_VIDEO ACCESS_MEDIA_LOCATION; do s pm grant $P android.permission.$p 2>/dev/null; done
if [ "$api" -ge 30 ]; then
  python3 proof/make_many.py many/Many 2500; adb push many/Many /sdcard/Pictures/ | tail -1
  s content call --uri content://media --method scan_volume --arg external_primary; sleep 15
  run 900 -e class $P.FilesTest#trash
fi
run 60 -e class $P.FilesTest#downloads -e mode refused
if [ "$api" -ge 30 ]; then s appops set $P MANAGE_EXTERNAL_STORAGE allow; sleep 2; run 60 -e class $P.FilesTest#downloads -e mode granted; fi
exit 0
