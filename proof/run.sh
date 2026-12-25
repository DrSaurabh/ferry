#!/usr/bin/env bash
# run.sh <web|files> <api>: inside android-emulator-runner. Results = lines with the logcat tag PROOF.
part=$1 api=$2; P=app.ferry.proof; F=android/ci/fixtures
s() { timeout 60 adb shell "$@" | tr -d '\r'; }
run() { echo "== $*"; timeout "$1" adb shell am instrument -w "${@:2}" $P.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r' | tail -25; }
dump() { echo "=== PROOF lines"; timeout 60 adb logcat -d -v raw -s PROOF:I | tr -d '\r' | grep '^P[0-9]'
  mkdir -p shots; timeout 90 adb pull /sdcard/Android/data/$P/files/shots shots >/dev/null 2>&1
  for f in $(find shots -name '*.png' | head -40); do echo "FERRY_PNG_BEGIN $(basename "$f")"; base64 -w 0 "$f"; echo; echo FERRY_PNG_END; done; }
trap dump EXIT
adb logcat -G 16M; adb logcat -c
s settings put global policy_control immersive.full=*; s settings put secure immersive_mode_confirmations confirmed
adb install -r apks/app-debug.apk; adb install -r apks/app-debug-androidTest.apk
if [ "$part" = web ]; then
  s wm size 1920x1080; s wm density 320; sleep 5; run 700 -e class $P.PagingTest -e layout tv
  s wm size 1080x2400; s wm density 420; sleep 5; run 700 -e class $P.PagingTest -e layout phone
  exit 0
fi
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
