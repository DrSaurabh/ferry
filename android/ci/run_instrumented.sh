#!/usr/bin/env bash
# Host side of an emulator suite (plan CP6, §5.2). Runs inside reactivecircus/android-emulator-runner.
#   run_instrumented.sh <phone|phone2|tv|api25|tv28|phone36|api29> [attempt]
# Starts ferry.py 2.0 from a temp copy of pc/ (--no-open --port --discovery-port off --inbox --outbox
# --data-dir) and waits for its FERRY_READY line (Ph1); installs the debug + androidTest APKs (no -g); runs the classes of
# suites/<suite>.txt in order; pulls screenshots, probe results, logcat. Exit 1 if anything failed.
#
# Env: FERRY_APKS (folder with the downloaded ferry-test-apks, default ./apks), FERRY_PYTHON (python3),
#      FERRY_BIG_VIDEO (TV outbox video, default ~/big-video/big.mp4), FERRY_RELEASE_APK (this run's release
#      Ferry.apk for the update step, default ./release-apk/Ferry.apk).
set -uo pipefail

suite=${1:?usage: run_instrumented.sh <phone|phone2|tv|api25|tv28|phone36|api29> [attempt]}
attempt=${2:-1}
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
CI=$ROOT/android/ci
OUT=$ROOT/ci-out/$suite-try$attempt
APKS=${FERRY_APKS:-$ROOT/apks}
PY=${FERRY_PYTHON:-python3}
TMP=${RUNNER_TEMP:-/tmp}/ferry-$suite-try$attempt
PKG=app.ferry
EXT=/sdcard/Android/data/$PKG/files
RESULTS=$OUT/results.txt
rm -rf "$OUT" "$TMP"
mkdir -p "$OUT" "$TMP"

PIDS=()
cleanup() {
  for p in "${PIDS[@]}"; do kill "$p" 2>/dev/null; done
  for d in "$TMP"/*/; do
    cp "$d"data/ferry-*.txt "$d"data/ferry-*.log "$OUT/" 2>/dev/null
    # 2.1 (CP110, CP134): the PC log and the shipped phone/TV logs live in data/logs/
    if [ -d "$d"data/logs ]; then mkdir -p "$OUT/logs-$(basename "$d")" && cp -r "$d"data/logs/. "$OUT/logs-$(basename "$d")/" 2>/dev/null; fi
  done
  true
}
trap cleanup EXIT

log() { echo "[$suite] $*"; echo "$*" >> "$RESULTS"; }
adbs() { adb shell "$@" | tr -d '\r'; }
# Stage 7: is the emulator still there? Run 44030175847: the phone emulator crashed after a class ("adb: device
# offline"), the next classes failed at once, then `adb logcat -d` waited for the device until the job's 45-minute
# limit cancelled it, so attempt 2 never ran. Now the suite stops at the first offline check and no adb call can wait
# for ever, so the job goes on to attempt 2 on a new emulator.
alive() { [ "$(timeout 15 adb get-state 2>/dev/null | tr -d '\r')" = device ]; }

# ---------- host PCs ----------
# start_pc NAME PORT [outbox seed files…]   (env APPDIR: the PC's --app-dir, Ph7 update test; env FLIP: the CI-only
# --test-flip-hash=<n>, Ph21c IntegrityTest; env FSROOT: the CI-only --fs-test-root <dir>, Ph25b PC-F — CI-only flags
# need FERRY_CI=1, CP237)
# Ph38 (CP321): all Ferrys here run on one machine, so each gets an id of its own; the same name = the same id, also
# when it is started again.
pc_test_id() { printf 'ferry-ci-%s' "$1" | sha256sum | cut -c1-16; }
start_pc() {
  local name=$1 port=$2; shift 2
  local d=$TMP/$name extra=()
  mkdir -p "$d/inbox" "$d/outbox"
  cp -r "$ROOT/pc" "$d/pc"
  rm -rf "$d/pc/tests"
  for f in "$@"; do cp "$f" "$d/outbox/"; done
  mkdir -p "$d/data"
  if [ -n "${APPDIR:-}" ]; then extra=(--app-dir "$APPDIR"); fi
  if [ -n "${FLIP:-}" ]; then extra+=(--test-flip-hash="$FLIP"); fi
  if [ -n "${FSROOT:-}" ]; then extra+=(--fs-test-root "$FSROOT"); fi
  extra+=(--test-id "$(pc_test_id "$name")")
  (cd "$d/pc" && FERRY_CI=1 exec "$PY" -u ferry.py --no-open --port "$port" --discovery-port off \
      --inbox "$d/inbox" --outbox "$d/outbox" --data-dir "$d/data" "${extra[@]}") > "$OUT/console-$name.txt" 2>&1 &
  PIDS+=($!)
  PC_PID[$name]=$!
  PC_PORT[$name]=$port
  wait_pc_ready "$name" "$port"
}
# Ph15 [PS20]: the PCs by name (stop_pc / start_pc_again keep the folders and the port).
declare -A PC_PID PC_PORT
wait_pc_ready() {
  local name=$1 port=$2
  for _ in $(seq 1 60); do
    if grep -q "^FERRY_READY port=$port " "$OUT/console-$name.txt" 2>/dev/null &&
       curl -sf "http://127.0.0.1:$port/api/v1/info" > /dev/null; then
      log "pc $name ready: $(grep -m1 '^FERRY_READY' "$OUT/console-$name.txt")"; return 0
    fi
    sleep 0.5
  done
  log "pc $name did not answer on :$port"; cat "$OUT/console-$name.txt"; return 1
}

# An --app-dir with the debug APK as "Ferry 9.9.9" (version_code 2000000000), so the app offers an update.
make_app_dir() {
  local a=$1
  mkdir -p "$a"
  cp "$APKS/app-debug.apk" "$a/Ferry.apk" &&
    "$PY" "$CI/make_apk_json.py" "$a/Ferry.apk" 2000000000 9.9.9 > "$a/Ferry.apk.json" || return 1
  log "app bundle $a: $(tr -d '\n ' < "$a/Ferry.apk.json")"
}
# PC-U (plan §4.14, phone): only the update bundle.
start_pc_update() { make_app_dir "$TMP/U-app" && APPDIR=$TMP/U-app start_pc U 18767; }
# Ph25b (CP217, CP238): PC-F serves a GENERATED explorer tree as its test drive "T" (phone + TV suites, arg pcF).
start_pc_fs() {
  "$PY" "$CI/make_fixtures.py" fs-tree "$TMP/F-tree" || return 1
  FSROOT=$TMP/F-tree start_pc F 18771
}
# PC-T (plan §4.14, TV, Ph8a): update bundle [PB20]; outbox big.mp4, small.mp4, 5 photos + broken.jpg,
# Test.apk (copy of the debug APK), notes.txt, old.avi (kind "video": Other files [A12]).
# start_pc_tv [PORT]: 18765 in the TV suite; the API 25 suite runs it next to PC-A on 18769 (Stage 7, audit O6).
start_pc_tv() {
  local s=$TMP/T-seed f port=${1:-18765}
  mkdir -p "$s"
  make_app_dir "$TMP/T-app" || return 1
  cp "$APKS/app-debug.apk" "$s/Test.apk" || return 1
  printf 'Ferry TV test notes\n' > "$s/notes.txt"
  head -c 200000 "$CI/fixtures/small.mp4" > "$s/old.avi"
  set -- "${FERRY_BIG_VIDEO:-$HOME/big-video/big.mp4}" "$CI/fixtures/small.mp4" "$s/Test.apk" "$s/notes.txt" "$s/old.avi"
  for f in photo1 photo2 photo3 photo4 photo5 broken; do set -- "$@" "$CI/fixtures/$f.jpg"; done
  APPDIR=$TMP/T-app start_pc T "$port" "$@"
}

# ---------- 2.3 Ph39 (CP313, plan §4.3): PC-P, the peer that plays a phone ----------
# The emulator reaches it at 10.0.2.2:18775 (args peerP and peerId); its files: make_fixtures.py phone-tree.
# Steps for suite files:
#   peer_start [flags]     start it, or start it again with these flags (--test-busy=2, --test-slow-hash=3, --test-note=partial …)
#   peer_close_after N     start it again; it "closes Ferry" after N uploads
#   peer_close_then_open N S  as above, and open again S s after the Nth; after the class: peer_opened
#   peer_browse            in the background, as soon as the device answers: the PC's client lists the device under test and
#                          fetches every file, with checksums
#   peer_send N            the same, sends N made-up files to it
#   peer_done              (host step after the class) waits for the one started last; an error fails the suite
#   check_peer_got N       PC-P has received N files, no half ones; empties its inbox
PEER_PORT=${PEER_PORT:-18775}
PEER_FORWARD=${PEER_FORWARD:-18966}      # adb forward to the device's own server, 8766
PEER_JOB=""
peer_start() {
  local d=$TMP/P
  if [ ! -d "$d/pc" ]; then
    mkdir -p "$d/inbox" "$d/outbox" "$d/data" && cp -r "$ROOT/pc" "$d/pc" && rm -rf "$d/pc/tests"
    "$PY" "$CI/make_fixtures.py" phone-tree "$d/tree" || return 1
  fi
  if [ -n "${PC_PID[P]:-}" ]; then stop_pc P; wait "${PC_PID[P]}" 2>/dev/null; fi
  (cd "$d/pc" && FERRY_CI=1 exec "$PY" -u ferry.py --no-open --port "$PEER_PORT" --discovery-port off --device-type phone \
      --test-id "$(pc_test_id P)" --fs-test-root "$d/tree" --inbox "$d/inbox" --outbox "$d/outbox" --data-dir "$d/data" \
      "$@") >> "$OUT/console-P.txt" 2>&1 &
  PIDS+=($!)
  PC_PID[P]=$!
  PC_PORT[P]=$PEER_PORT
  wait_pc_ready P "$PEER_PORT" && log "peer_start $*"
}
peer_close_after() { peer_start "--test-close-after=$1" || FAILED=1; }
# 2.3 Ph50: closed after N uploads, and S s later open again, while the test class goes on (Retry). `peer_opened` (after the
# class) takes the new process over.
peer_close_then_open() {
  peer_close_after "$1"
  rm -f "$TMP/P/opened.pid"
  (
    for _ in $(seq 1 600); do [ "$(ls "$TMP/P/inbox" | wc -l)" -ge "$1" ] && break; sleep 0.5; done
    sleep "${2:-30}"
    kill "${PC_PID[P]}" 2>/dev/null
    for _ in $(seq 1 100); do kill -0 "${PC_PID[P]}" 2>/dev/null || break; sleep 0.1; done
    PC_PID[P]=""
    peer_start && echo "${PC_PID[P]}" > "$TMP/P/opened.pid"
  ) &
}
peer_opened() {
  local pid
  pid=$(cat "$TMP/P/opened.pid" 2>/dev/null)
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then PC_PID[P]=$pid; PIDS+=("$pid"); log "peer_opened: OK"
  else log "peer_opened FAILED: PC-P wasn't opened again"; FAILED=1; peer_start; fi
}
peer_ci() { timeout 600 "$PY" "$ROOT/pc/tools/peer_ci.py" "$@"; }
# At the start of every suite: the client and PC-P understand each other on this host; the emulator's way is only logged.
peer_check() {
  local out to=127.0.0.1:$PEER_PORT
  if out=$(peer_ci browse "$to" --min 11 2>&1 && peer_ci send 2 "$to" 2>&1); then log "peer_check: $(echo "$out" | tr '\n' ';')"
  else log "peer_check FAILED: $out"; return 1; fi
  check_peer_got 2
  log "peer_check from the emulator: $(adbs "printf 'GET /api/v1/info HTTP/1.0\r\n\r\n' | nc -w 3 10.0.2.2 $PEER_PORT" 2>&1 | grep -o '"device_type": *"[a-z]*"' || echo "no answer (or no nc)")"
}
peer_run() {
  adb forward "tcp:$PEER_FORWARD" tcp:8766 > /dev/null 2>&1
  peer_ci "$@" "127.0.0.1:$PEER_FORWARD" --wait "${PEER_WAIT:-180}" > "$OUT/peer-job.txt" 2>&1 &
  PEER_JOB=$!
  log "peer $*: started"
}
peer_browse() { peer_run browse; }
peer_send() { peer_run send "$1"; }
peer_done() {
  local rc=0
  [ -n "$PEER_JOB" ] && wait "$PEER_JOB" || rc=$?
  PEER_JOB=""
  adb forward --remove "tcp:$PEER_FORWARD" > /dev/null 2>&1
  if [ "$rc" = 0 ]; then log "peer_done: $(tail -1 "$OUT/peer-job.txt")"
  else log "peer_done FAILED ($rc): $(tail -3 "$OUT/peer-job.txt" | tr '\n' ' ')"; FAILED=1; fi
}
check_peer_got() {
  local n half
  n=$(ls "$TMP/P/inbox" | wc -l)
  half=$(ls -A "$TMP/P/inbox" | grep -c '^\.ferry-')
  if [ "$n" = "$1" ] && [ "$half" = 0 ]; then log "check_peer_got $1: OK"
  else log "check_peer_got $1 FAILED: $n files, $half half ones"; FAILED=1; fi
  rm -rf "$TMP/P/inbox"/* 2>/dev/null
}

# ---------- 2.3 Ph52: PC-X and photos for the delete tests ----------
#   delete_pc          start PC-X (delete_pc.py: a real Ferry whose files the test can change), or start it again with an empty inbox
#   push_photos DIR N PREFIX   N small photos of the shell in Pictures/DIR, all of them in the gallery
delete_pc() {
  local d=$TMP/X
  if [ ! -d "$d/pc" ]; then mkdir -p "$d/inbox" "$d/outbox" "$d/data" && cp -r "$ROOT/pc" "$d/pc" && rm -rf "$d/pc/tests"; fi
  if [ -n "${PC_PID[X]:-}" ]; then stop_pc X; wait "${PC_PID[X]}" 2>/dev/null; fi
  rm -rf "$d/inbox"/*
  : > "$OUT/console-X.txt"
  (cd "$d/pc" && FERRY_CI=1 exec "$PY" -u "$CI/delete_pc.py" "$d/pc" --no-open --port 18776 --discovery-port off --test-id "$(pc_test_id X)" \
      --inbox "$d/inbox" --outbox "$d/outbox" --data-dir "$d/data") >> "$OUT/console-X.txt" 2>&1 &
  PIDS+=($!)
  PC_PID[X]=$!
  PC_PORT[X]=18776
  wait_pc_ready X 18776 || FAILED=1
}
push_photos() {
  local dir=/sdcard/Pictures/$1 n=0
  rm -rf "$TMP/photos-$1"
  "$PY" "$CI/make_many.py" "$TMP/photos-$1" "$2" "$3" || { FAILED=1; return; }
  adbs rm -rf "$dir" > /dev/null; adbs mkdir -p "$dir" > /dev/null
  adb push "$TMP/photos-$1/." "$dir/" > /dev/null 2>&1
  adbs content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1
  for _ in $(seq 1 60); do
    n=$(adbs "content query --uri content://media/external/images/media --projection _id --where \"relative_path='Pictures/$1/'\"" 2>&1 | grep -c 'Row:')
    [ "$n" -ge "$2" ] && break
    sleep 1
  done
  log "push_photos: $n of $2 in Pictures/$1"
}
revoke() { adb shell pm revoke "$PKG" "android.permission.$1" 2>&1 | tr -d '\r'; log "revoked $1"; }

# The emulator's Wi-Fi network must have a route before the app can reach 10.0.2.2 on it (Ph6: once, on a cold-boot
# retry, every class failed with "PC not found" and ENETUNREACH). Waits up to 45 s for a wlan0 route; if there is
# none, Wi-Fi is switched off and on once and waited for again. Only logs; the classes judge.
wait_wifi_route() {
  local r=""
  for _ in $(seq 1 45); do
    r=$(adbs ip route show table all 2>/dev/null | grep 'dev wlan0' | head -3)
    [ -n "$r" ] && { log "wifi route: $(echo "$r" | tr '\n' ';')"; return 0; }
    sleep 1
  done
  log "wifi route: none for wlan0 after 45 s; switching Wi-Fi off and on"
  adbs svc wifi disable > /dev/null 2>&1; sleep 2; adbs svc wifi enable > /dev/null 2>&1
  for _ in $(seq 1 30); do
    r=$(adbs ip route show table all 2>/dev/null | grep 'dev wlan0' | head -3)
    [ -n "$r" ] && { log "wifi route after toggle: $(echo "$r" | tr '\n' ';')"; return 0; }
    sleep 1
  done
  log "wifi route: still none ($(adbs ip -4 addr show wlan0 2>&1 | grep inet | tr -s ' '))"
}

# ---------- host steps usable in suite files ----------
# Ph7: an empty Download/Ferry (a retry attempt or an earlier run may have left files there).
clear_downloads() {
  adbs rm -rf /sdcard/Download/Ferry > /dev/null 2>&1
  adbs content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1
  log "clear_downloads: /sdcard/Download/Ferry removed, volume rescanned"
}
grant() {
  local err
  if err=$(adb shell pm grant "$PKG" "android.permission.$1" 2>&1 | tr -d '\r') && [ -z "$err" ]; then log "granted $1"
  else log "grant $1 refused: $(echo "$err" | grep -m1 -i exception)"; fi
}
# 2.3 Ph48: a PDF and a photo that belong to the shell in Download/ferry-ci, indexed (what others see of Downloads).
download_docs() {
  adbs mkdir -p /sdcard/Download/ferry-ci > /dev/null 2>&1
  push_media report.pdf /sdcard/Download/ferry-ci/other.pdf
  push_media photo1.jpg /sdcard/Download/ferry-ci/other.jpg
  scan_media /sdcard/Download/ferry-ci/other.jpg
}
# 2.3 Ph48: "All files access" (Android 11+): allow | default (= refused). Android ends Ferry when it is taken back.
all_files() { adbs appops set "$PKG" MANAGE_EXTERNAL_STORAGE "$1" > /dev/null 2>&1; log "all_files: $(adbs appops get "$PKG" MANAGE_EXTERNAL_STORAGE | tr '\n' ' ')"; }
# After DownloadsAccessTest, which leaves it allowed: Ferry runs and shows everything, then it is taken back. From that moment the
# PDF must be nowhere: Ferry is ended by Android, or answers without it; opened again it says what is missing.
all_files_withdrawn() {
  local url="http://127.0.0.1:$PEER_FORWARD/api/v1/fs" before="" now="" after="" pdf=""
  adb forward "tcp:$PEER_FORWARD" tcp:8766 > /dev/null 2>&1
  adbs am start -n "$PKG/.MainActivity" > /dev/null 2>&1
  for _ in $(seq 1 30); do before=$(curl -sf -m 3 "$url/list?root=downloads&p=ferry-ci") && break; sleep 1; done
  all_files default
  sleep 2
  now=$(curl -s -m 5 "$url/list?root=downloads&p=ferry-ci") || now="(Ferry was ended)"
  pdf=$(curl -s -m 5 -o /dev/null -w '%{http_code}' "$url/file?root=downloads&p=ferry-ci&p=other.pdf")
  adbs am start -n "$PKG/.MainActivity" > /dev/null 2>&1
  for _ in $(seq 1 30); do after=$(curl -sf -m 3 "$url/list?root=downloads&p=ferry-ci") && break; sleep 1; done
  adb forward --remove "tcp:$PEER_FORWARD" > /dev/null 2>&1
  if [[ $before == *other.pdf* && $now != *other.pdf* && $pdf != 200 && $after == *own_files_only* && $after == *other.jpg* && $after != *other.pdf* ]]; then
    log "all_files_withdrawn: OK (at once: $now, the PDF $pdf)"
  else log "all_files_withdrawn FAILED: before: $before; at once: $now, the PDF $pdf; opened again: $after"; FAILED=1; fi
}
# Ph8a (B72): what the user does in "Install unknown apps"; on API 30 it kills the app, so it runs between classes.
allow_installs() { adbs appops set "$PKG" REQUEST_INSTALL_PACKAGES allow > /dev/null 2>&1; log "allow_installs: $(adbs appops get "$PKG" REQUEST_INSTALL_PACKAGES)"; }
# Stage 7 (audit O6): the next class runs in the TV layout (debug UI override) against PC-T on 18769. Used by the
# API 25 suite, whose image is a phone image: Fire OS 6 is API 25, and it only ever runs the TV layout.
CLASS_ARGS=()
tv_mode() { CLASS_ARGS=(-e app.ferry.debug.UI tv -e pcA 10.0.2.2:18769); log "tv_mode: next class in the TV layout, PC-T on 18769"; }
# Ph14 (PS6): permissions for the share helper's GPS-photo mode (ShareOriginalTest).
grant_helper() {
  local err
  if err=$(adb shell pm grant "$PKG.sharehelper" "android.permission.$1" 2>&1 | tr -d '\r') && [ -z "$err" ]; then log "helper granted $1"
  else log "helper grant $1 refused: $(echo "$err" | grep -m1 -i exception)"; fi
}
push_media() { adb push "$CI/fixtures/$1" "$2" > /dev/null && log "pushed $1 -> $2"; }

# Media shown to Ferry must be created and indexed by the shell user, never by Ferry (plan §4.14).
# Tries, in order: (1) nothing, (2) content call scan_volume, (3) MEDIA_SCANNER_SCAN_FILE broadcast; the
# first that makes the row visible to the shell (with its owner) is recorded. Ph0b: on an emulator booted
# from the AVD snapshot, (1) showed the row to the shell but not to Ferry for > 30 s, so scan_volume
# (synchronous) is always run as well.
media_row() {
  # one string: the device shell must see the SQL quotes
  adbs "content query --uri content://media/external/images/media --projection _display_name:owner_package_name:is_pending --where \"_display_name='$(basename "$1")'\"" 2>&1 | grep -m1 'Row:'
}
scan_media() {
  local path=$1 row="" how=""
  for how in none scan_volume broadcast; do
    case $how in
      scan_volume) adbs content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1 ;;
      broadcast) adbs am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$path" > /dev/null 2>&1 ;;
    esac
    for _ in $(seq 1 20); do
      row=$(media_row "$path")
      [ -n "$row" ] && break 2
      sleep 0.5
    done
  done
  if [ -n "$row" ]; then log "scan_media: $path visible after mechanism '$how': $row"
  else log "scan_media: $path not visible to 'content query' after all three mechanisms"; fi
  if [ "$how" = none ]; then
    adbs content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1
    log "scan_media: then scan_volume: $(media_row "$path")"
  fi
}

# A big shell-owned photo (plan §4.14 class 6): a real JPEG with MB megabytes of padding after its end
# (still a valid image for the media scanner), created by the shell user on the device.
make_big_jpeg() {
  local path=$1 mb=$2
  adb push "$CI/fixtures/photo1.jpg" "$path" > /dev/null &&
    adbs "dd if=/dev/zero bs=1048576 count=$mb >> $path" > /dev/null 2>&1
  log "make_big_jpeg: $path $(adbs ls -l "$path" | awk '{print $5}') bytes"
}

# Ph6 picker test: six shell-owned photos in two albums (DCIM/AlbumA, Pictures/AlbumB), dated now so they are the
# newest in Recent; one scan_volume after all pushes (it rescans the whole volume).
push_pick_photos() {
  local f
  for f in "DCIM/AlbumA/PICK_A1.jpg photo1.jpg" "DCIM/AlbumA/PICK_A2.jpg photo2.jpg" "DCIM/AlbumA/PICK_A3.jpg photo3.jpg" \
           "Pictures/AlbumB/PICK_B1.jpg photo4.jpg" "Pictures/AlbumB/PICK_B2.jpg photo5.jpg" "Pictures/AlbumB/PICK_B3.jpg photo1.jpg"; do
    set -- $f
    adbs mkdir -p "/sdcard/$(dirname "$1")" > /dev/null
    push_media "$2" "/sdcard/$1"
    adbs touch "/sdcard/$1" > /dev/null
  done
  scan_media /sdcard/Pictures/AlbumB/PICK_B3.jpg
}

# Ph9 cast loopback test: a 60 s video in Movies/ and three photos in Pictures/Cast, made by the shell and touched
# (newest in the picker), one scan_volume; the video row is logged (media_row only looks at images).
push_cast_media() {
  local f
  adbs mkdir -p /sdcard/Movies /sdcard/Pictures/Cast > /dev/null
  for f in "Movies/CAST_60s.mp4 cast.mp4" "Pictures/Cast/CAST_1.jpg photo2.jpg" "Pictures/Cast/CAST_2.jpg photo3.jpg" \
           "Pictures/Cast/CAST_3.jpg photo4.jpg"; do
    set -- $f
    push_media "$2" "/sdcard/$1"
    adbs touch "/sdcard/$1" > /dev/null
  done
  scan_media /sdcard/Pictures/Cast/CAST_3.jpg
  log "push_cast_media: video row: $(adbs "content query --uri content://media/external/video/media --projection _display_name:owner_package_name:is_pending --where \"_display_name='CAST_60s.mp4'\"" 2>&1 | grep -m1 'Row:')"
}

# Ph29c (design §5.4, plan R25 [PS207]): the overlay permission ("Display over other apps") as the user would set it
# on Fire OS 8; deny = the default for an app without it.
appops_overlay() { adbs appops set "$PKG" SYSTEM_ALERT_WINDOW "$1" > /dev/null 2>&1; log "appops_overlay: $(adbs appops get "$PKG" SYSTEM_ALERT_WINDOW)"; }

# ---------- host checks after classes (Ph5a, verify_inbox.py) ----------
# Ph29c (R25, M201, design §5.4; plan R25 [PS207]): bring Ferry to the front, driven from the host (instrumentation
# may hold background-start privileges). Ferry is started with `am start`, sent to the background with HOME, and
# after the 10 s background-start grace a `front` is POSTed through `adb forward`; the answer must match the resumed
# activity in `dumpsys activity activities`. $1 = ok (must come to the front) or any (ok + in front, or blocked + not
# in front: the honest fallback is the phone's remote message).
front_check() {
  local want=${1:-ok} url=http://127.0.0.1:18866/api/v1 st="" res act front=no got=none
  adb forward tcp:18866 tcp:8766 > /dev/null 2>&1
  adbs am start -W -n "$PKG/.MainActivity" > /dev/null 2>&1
  for _ in $(seq 1 30); do
    st=$(curl -s -m 3 "$url/state" 2>/dev/null)
    echo "$st" | grep -q '"foreground":true' && break
    sleep 1
  done
  log "front_check: in front: $(echo "$st" | grep -o '"foreground":[a-z]*')"
  adbs input keyevent KEYCODE_HOME
  sleep 12
  st=$(curl -s -m 3 "$url/state" 2>/dev/null)
  log "front_check: after HOME: $(echo "$st" | grep -o '"foreground":[a-z]*' || echo "no answer")"
  res=$(curl -s -m 10 -H 'Content-Type: application/json' -d '{"action":"front","id":1}' "$url/control" 2>/dev/null)
  sleep 1
  act=$(adbs dumpsys activity activities | grep -E 'mResumedActivity|ResumedActivity:' | sort -u)
  echo "$act" | grep -q "$PKG/" && front=yes
  case $res in *'"applied"'*) got=ok ;; *blocked*) got=blocked ;; esac
  log "front_check: answer=$got ($res) ferry_in_front=$front api=$SDK want=$want resumed: $(echo "$act" | tr -s ' ' | tr '\n' ';')"
  if { [ "$got" = ok ] && [ "$front" = yes ]; } || { [ "$want" = any ] && [ "$got" = blocked ] && [ "$front" = no ]; }; then
    log "front_check: PASS (front=$got)"
  else
    log "front_check: FAIL"; FAILED=1
  fi
  adb forward --remove tcp:18866 > /dev/null 2>&1
  adb shell am force-stop "$PKG"
}

verify() {
  local out
  if out=$(PYTHONPATH="$ROOT/pc" "$PY" "$CI/verify_inbox.py" "$@" 2>&1); then log "verify_inbox: $out"
  else log "verify_inbox FAILED: $out"; FAILED=1; fi
}
date_modified() {
  adbs "content query --uri content://media/external/images/media --projection date_modified --where \"_display_name='$1'\"" |
    sed -n 's/.*date_modified=\([0-9]*\).*/\1/p' | head -1
}
# B1 negative control: PC-B's copy (sent without location) must not be the GPS original.
check_negative() { verify redacted --inbox "$TMP/B/inbox" --name "$GPS_NAME" --fixture "$CI/fixtures/gps.jpg" --label PC-B; }
# P2: PC-A's copy is the original (bytes, GPS, date); then the PC saw "saved" and the Send-anyway "skipped".
check_original() {
  sleep 1 # the PC writes its request log on a background thread
  verify identical --inbox "$TMP/A/inbox" --name "$GPS_NAME" --fixture "$CI/fixtures/gps.jpg" --mtime-s "$(date_modified "$GPS_NAME")" --label PC-A
  verify uploads --log "$TMP/A/data/logs/ferry-log.txt" --name "$GPS_NAME" --expect saved,skipped --label PC-A
  # 2.1 (Ph12, L5): the PC's readable line read the photo's GPS itself; Ph14: the phone's headers (taken, original)
  verify readable-line --log "$TMP/A/data/logs/ferry-log.txt" --name "$GPS_NAME" --expect "GPS yes (phone: yes),taken 2025,(phone: yes) · original" --label PC-A
}
# Ph14 (B2, PS6): the helper's FileProvider share was resolved to the MediaStore row and the ORIGINAL reached PC-A.
check_share_resolved() {
  sleep 1
  verify identical --inbox "$TMP/A/inbox" --name "$SHARE_ORIG_NAME" --fixture "$CI/fixtures/gps.jpg" --mtime-s "$(date_modified "$SHARE_ORIG_NAME")" --label PC-A
  verify readable-line --log "$TMP/A/data/logs/ferry-log.txt" --name "$SHARE_ORIG_NAME" --expect "GPS yes (phone: yes),taken 2025,(phone: yes) · original" --label PC-A
}
# 2.2 Ph24b (B11, design §6.1): the photo shared as content://media/external_primary/file/<id> reached PC-A as the
# original with its GPS (bytes identical to the fixture, so the EXIF GPS is equal) and the PC read "GPS yes".
check_share_gps() {
  sleep 1
  verify identical --inbox "$TMP/A/inbox" --name "$SHARE_FILE_NAME" --fixture "$CI/fixtures/gps.jpg" --mtime-s "$(date_modified "$SHARE_FILE_NAME")" --label PC-A
  verify readable-line --log "$TMP/A/data/logs/ferry-log.txt" --name "$SHARE_FILE_NAME" --expect "GPS yes (phone: yes),taken 2025,(phone: yes) · original" --label PC-A
}
# Stage 7 (audit O1): the photo shared with "Allow" reached PC-U as the original.
check_share_original() {
  sleep 1
  verify identical --inbox "$TMP/U/inbox" --name "$SHARE_GPS_NAME" --fixture "$CI/fixtures/gps.jpg" --mtime-s "$(date_modified "$SHARE_GPS_NAME")" --label PC-U
}
# 2.1 (Ph11a, used from Ph11b): PC NAME holds a shipped device log with these events (comma list), e.g.
#   check_device_log A send.done     check_device_log T device_name
check_device_log() { sleep 2; verify device-log --logs "$TMP/$1/data/logs" --expect "$2" --label "PC-$1"; }
check_no_partials() { sleep 2; verify no-partials --inbox "$TMP/$1/inbox" --label "PC-$1"; }
# Ph21c (S2): nothing of a twice-damaged send was kept (no file, no temp file) in PC NAME's inbox.
check_inbox_empty() {
  sleep 1
  local left
  left=$(ls -A "$TMP/$1/inbox" 2>/dev/null)
  if [ -z "$left" ]; then log "check_inbox_empty $1: OK"
  else log "check_inbox_empty $1 FAILED: $(echo "$left" | tr '\n' ' ')"; FAILED=1; fi
}
# Ph5b: the three files the share helper sent (android/sharehelper ShareActivity.FILES) arrived byte-identical.
check_share() {
  sleep 1
  verify pattern --inbox "$TMP/A/inbox" --name ferry-share-big.bin --index 1 --size $((30 * 1048576)) --label PC-A
  verify pattern --inbox "$TMP/A/inbox" --name ferry-share-notes.txt --index 2 --size 20000 --label PC-A
  verify pattern --inbox "$TMP/A/inbox" --name ferry-share-small.bin --index 3 --size 300000 --label PC-A
}
# Ph6: PC-A received exactly the three picked photos (names as on the phone).
check_picker() { sleep 1; verify names --inbox "$TMP/A/inbox" --prefix PICK_ --expect PICK_A1.jpg,PICK_A2.jpg,PICK_B1.jpg --label PC-A; }
# Ph5b: the screen-off upload has the size of the phone's file.
check_screen_off() {
  local n=SCREENOFF_280MB.jpg size
  size=$(adbs stat -c %s "/sdcard/DCIM/Camera/$n")
  verify size --inbox "$TMP/A/inbox" --name "$n" --size "$size" --label PC-A
}

# ---------- Ph15 staged wait-for-PC job (plan §4.4, CP132/CP144) ----------
# Suite fields are split on "|": no pipes in the steps themselves, pipelines live in these functions [PS20].
stop_pc() {
  local name=$1 pid=${PC_PID[$1]:-}
  [ -n "$pid" ] && kill "$pid" 2>/dev/null
  for _ in $(seq 1 20); do curl -sf "http://127.0.0.1:${PC_PORT[$name]}/api/v1/info" > /dev/null 2>&1 || break; sleep 0.5; done
  log "stop_pc $name (pid ${pid:-?})"
}
# Same port and folders, no copying; appends to console-NAME.txt; idempotent when it already answers.
start_pc_again() {
  local name=$1 port=${PC_PORT[$1]} d=$TMP/$1
  if curl -sf "http://127.0.0.1:$port/api/v1/info" > /dev/null 2>&1; then log "start_pc_again $name: already running"; return 0; fi
  (cd "$d/pc" && FERRY_CI=1 exec "$PY" -u ferry.py --no-open --port "$port" --discovery-port off \
      --inbox "$d/inbox" --outbox "$d/outbox" --data-dir "$d/data" --test-id "$(pc_test_id "$name")") >> "$OUT/console-$name.txt" 2>&1 &
  PIDS+=($!)
  PC_PID[$name]=$!
  wait_pc_ready "$name" "$port" && log "start_pc_again $name"
}
clear_inbox() { rm -rf "$TMP/$1/inbox"/* 2>/dev/null; log "clear_inbox $1: $(ls "$TMP/$1/inbox" | wc -l) left"; }
kill_app() {
  adbs input keyevent HOME > /dev/null 2>&1
  sleep 2
  adbs am kill "$PKG" > /dev/null 2>&1
  log "kill_app: pidof=$(adbs pidof "$PKG")"
}
# CP113: best-effort JobScheduler run (only logged), then the debug broadcast that cold-starts the app (primary).
run_resume_job() {
  local ids id
  ids=$(adbs dumpsys jobscheduler 2>/dev/null | grep -E "JOB #.*$PKG" | sed -E 's/.*\/([0-9]+): .*/\1/' | sort -u | head -5)
  for id in $ids; do log "run_resume_job: jobscheduler run -f $id: $(adbs cmd jobscheduler run -f "$PKG" "$id" 2>&1 | head -1)"; done
  log "run_resume_job: $(adbs am broadcast -f 32 -n "$PKG/.debug.ResumeWorkReceiver" -a app.ferry.debug.RUN_RESUME_WORK 2>&1 | tail -1)"
}
# PC NAME got the 3 helper files byte-identical + the photo, no .part; then the app's queue file is gone.
check_waiting_sent() {
  local inbox=$TMP/$1/inbox ok=0
  for _ in $(seq 1 60); do
    if [ -f "$inbox/ferry-share-big.bin" ] && [ -f "$inbox/ferry-share-notes.txt" ] && [ -f "$inbox/ferry-share-small.bin" ] &&
       [ -f "$inbox/$GPS_NAME" ]; then ok=1; break; fi
    sleep 1
  done
  [ "$ok" = 1 ] || { log "check_waiting_sent $1: files missing: $(ls "$inbox" | tr '\n' ' ')"; FAILED=1; }
  check_share
  verify no-partials --inbox "$inbox" --label "PC-$1"
  verify size --inbox "$inbox" --name "$GPS_NAME" --size "$(stat -c %s "$CI/fixtures/gps.jpg")" --label "PC-$1"
  for _ in $(seq 1 60); do
    adbs run-as "$PKG" ls files/ > "$TMP/app-files.txt" 2>&1
    grep -q "send-queue.*\.json" "$TMP/app-files.txt" || { log "check_waiting_sent $1: queue file gone"; return 0; }
    sleep 1
  done
  log "check_waiting_sent $1: FAIL queue file still there"; FAILED=1
}
# The "<PC> is back — tap to send" notification with the CI PC's name (retry <= 30 s) [PS2].
check_tap_notification() {
  local pc line
  pc=$(curl -sf "http://127.0.0.1:${PC_PORT[A]}/api/v1/info" | "$PY" -c 'import json,sys; print(json.load(sys.stdin)["name"])')
  for _ in $(seq 1 30); do
    line=$(adbs dumpsys notification --noredact | grep -m1 "is back — tap to send")
    [ -n "$line" ] && break
    sleep 1
  done
  if [ -n "$line" ] && echo "$line" | grep -qF "$pc"; then log "check_tap_notification: OK ($(echo "$line" | sed 's/^ *//' | cut -c1-160))"
  else log "check_tap_notification: FAIL (pc '$pc', line '${line:-none}')"; FAILED=1; fi
}

# ---------- one test class ----------
# Pass rule (plan §4.14 [PA16]): INSTRUMENTATION_CODE: -1 and an "OK (" line, and none of the failure marks.
# pull_files SUBDIR DEST: copy the app's SUBDIR (screenshots, probe) to DEST/SUBDIR [CP16].
# STORE=external: `adb pull` from the external files dir. STORE=internal (images where the shell may not
# read Android/data, e.g. API 30 TV): `run-as` + tar from filesDir (debug APK).
pull_files() {
  local sub=$1 dest=$2 err
  if [ "$STORE" = external ]; then
    err=$(adb pull "$EXT/$sub" "$dest/" 2>&1) && { echo "adb pull $EXT/$sub"; return 0; }
    echo "  (adb pull $EXT/$sub: $err)" >&2; return 1
  fi
  adb exec-out run-as "$PKG" tar -cf - -C files "$sub" | tar -xf - -C "$dest" && [ -e "$dest/$sub" ] &&
    { echo "adb exec-out run-as $PKG tar -cf - -C files $sub"; return 0; }
  return 1
}
# Ph13 (CP142, B135): SetupFlowTest needs a fresh install. The APK is reinstalled (uninstall + install, no -g): that
# resets runtime permissions, app-ops and the battery exemption, which `pm clear` does not promise. The app's files
# (screenshots, probe results of the classes so far) are saved first; the probe results are merged at the end.
fresh_install() {
  pull_files screenshots "$OUT" > /dev/null && log "fresh_install: screenshots so far saved"
  mkdir -p "$TMP/pre-fresh" && pull_files probe "$TMP/pre-fresh" > /dev/null && log "fresh_install: probe results so far saved"
  adb uninstall "$PKG" > /dev/null 2>&1
  adb shell rm -rf "/sdcard/Android/data/$PKG" > /dev/null 2>&1
  if adb install -r "$APKS/app-debug.apk" > /dev/null 2>&1; then log "fresh_install: app reinstalled (no permissions)"
  else log "fresh_install: reinstall FAILED"; FAILED=1; fi
}
# Battery-optimisation allow-list (setup step 3; Ph15's staged job uses "on").
idle_whitelist() {
  case $1 in on) adbs dumpsys deviceidle whitelist "+$PKG" > /dev/null 2>&1 ;; *) adbs dumpsys deviceidle whitelist "-$PKG" > /dev/null 2>&1 ;; esac
  log "idle_whitelist $1"
}
# Ph37 (CP314; Ph21d CP209, CP247): the 2.2.371 → 2.3 update job, the `after` step of the no-op class HostUpdateStep,
# the LAST suite line (phone and TV). Saves the screenshots/probe files so far (like fresh_install), starts PC-N (a PC of
# its own with a generated drive T, so its inbox and log hold only this job), then update_from_22.py removes the debug
# app, installs 2.2.371 (pinned SHA, from snapshot/dist-2.2.371), uses it and installs this run's release Ferry.apk over
# it. Nothing may follow: the debug app is gone afterwards.
update_from_22() {
  local mode=phone name="" limit=1200
  [ "$suite" = tv ] && mode=tv
  pull_files screenshots "$OUT" > /dev/null && log "update_from_22: screenshots so far saved"
  mkdir -p "$TMP/pre-update" && pull_files probe "$TMP/pre-update" > /dev/null && log "update_from_22: probe results so far saved"
  UPDATED=1
  "$PY" "$CI/make_fixtures.py" update-tree "$TMP/N-tree" && FSROOT=$TMP/N-tree start_pc N 18774 ||
    { log "update_from_22 ($mode): FAIL (PC-N did not start)"; FAILED=1; return; }
  name=$(curl -sf "http://127.0.0.1:18774/api/v1/info" | "$PY" -c 'import json,sys; print(json.load(sys.stdin)["name"])')
  if (cd "$ROOT" && timeout "$limit" "$PY" "$CI/update_from_22.py" --mode "$mode" --new-apk "${FERRY_RELEASE_APK:-$ROOT/release-apk/Ferry.apk}" \
        --out "$OUT" --pc-addr 10.0.2.2:18774 --pc-name "$name" --pc-dir "$TMP/N" --pc-tree "$TMP/N-tree" --pc-pid "${PC_PID[N]}") > "$OUT/update_from_22.txt" 2>&1; then
    log "update_from_22 ($mode): PASS"
  else
    log "update_from_22 ($mode): FAIL"; FAILED=1
  fi
  cat "$OUT/update_from_22.txt" >> "$RESULTS"
  cat "$OUT/update_from_22.txt"
}
judge() {
  grep -q 'INSTRUMENTATION_CODE: -1' "$1" && grep -q '^OK (' "$1" &&
    ! grep -qE 'FAILURES!!!|INSTRUMENTATION_STATUS_CODE: -2|INSTRUMENTATION_FAILED|Process crashed' "$1"
}

FAILED=0
run_class() {
  local cls=$1 before=$2 after=$3
  local raw=$OUT/am-${cls##*.}.txt
  adb shell am force-stop "$PKG"
  # Ph7 B67: a cold-booted image once showed "System UI isn't responding" over every class; close system dialogs.
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null 2>&1
  if [ -n "$before" ]; then eval "$before"; fi
  log "=== $cls"
  timeout 900 adb shell am instrument -w -r -e class "$cls" "${INST_ARGS[@]}" "${CLASS_ARGS[@]}" \
    "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' > "$raw" 2>&1
  if judge "$raw"; then log "PASS $cls"
  else
    log "FAIL $cls"; FAILED=1
    grep -E -A45 'INSTRUMENTATION_STATUS: stack=|Process crashed' "$raw" | grep -vE 'at android\.view\.(View|ViewGroup)\.' | head -70
    grep -qE 'INSTRUMENTATION_CODE|Process crashed' "$raw" || log "broke off in: $(grep 'INSTRUMENTATION_STATUS: test=' "$raw" | tail -1)"
  fi
  CLASS_ARGS=()
  if [ -n "$after" ]; then eval "$after"; fi
}

# ---------- main ----------
adb wait-for-device
SDK=$(adbs getprop ro.build.version.sdk)
{
  echo "suite=$suite attempt=$attempt"
  echo "sdk=$SDK"
  echo "characteristics=$(adbs getprop ro.build.characteristics)"
  echo "abi=$(adbs getprop ro.product.cpu.abi)"
  echo "leanback: $(adbs pm list features | grep -i leanback | tr '\n' ' ')"
  echo "network agents:"; adbs dumpsys connectivity | grep -i -m5 NetworkAgentInfo
} | tee "$OUT/device.txt"
cat "$OUT/device.txt" >> "$RESULTS"

case $suite in
  tv) { start_pc_tv && start_pc E 18768 && start_pc_fs &&   # PC-E: empty outbox (Ph10 tour: empty TV home); PC-F explorer tree
        start_pc D 18770 "$CI/fixtures/portrait.mp4" "$CI/fixtures/report.pdf" "$CI/fixtures/three-pages.pdf" \
          "$CI/fixtures/notes-long.txt" "$CI/fixtures/broken.pdf" "$CI/fixtures/frame-counter.mp4"; } || exit 1 ;;   # PC-D (Ph17a/b, CP135; Ph29a frame-counter.mp4): the new TV fixtures

  phone|phone2|phone36|api29) { start_pc A 18765 &&
           start_pc B 18766 "$CI/fixtures/report.pdf" "$CI/fixtures/small.mp4" "$CI/fixtures/photo1.jpg" &&
           start_pc_update && start_pc_fs &&
           FLIP=1 start_pc I1 18772 && FLIP=2 start_pc I2 18773; } || exit 1 ;;   # Ph21c: PC-I1/PC-I2 flip 1/2 trailers
  *)  { start_pc A 18765 "$CI/fixtures/report.pdf" && start_pc_tv 18769 && start_pc_fs; } || exit 1 ;;   # PC-T: TV layout on API 25 (O6); tv28 the same PCs; Ph30: PC-F (EpubReaderTest)
esac

{ peer_start && peer_check; } || exit 1        # Ph39: PC-P runs in every suite

GPS_NAME=IMG_20250101_120000.jpg
SHARE_GPS_NAME=IMG_20250102_130000.jpg
SHARE_ORIG_NAME=IMG_20250103_140000.jpg
SHARE_FILE_NAME=IMG_20250104_150000.jpg
GPS_SHA=$(sha256sum "$CI/fixtures/gps.jpg" | cut -d' ' -f1)
# Where the app keeps screenshots/probe files [CP16]: the shell can't read Android/data on API 30 TV (Ph0b).
# tv28 (Ph21d, CP208): API 28 still lets the shell read Android/data, like API 25.
case $suite in tv) STORE=internal ;; *) STORE=external ;; esac
INST_ARGS=(-e pcA 10.0.2.2:18765 -e pcB 10.0.2.2:18766 -e pcU 10.0.2.2:18767 -e pcE 10.0.2.2:18768 -e pcD 10.0.2.2:18770 -e pcF 10.0.2.2:18771 -e pcI1 10.0.2.2:18772 -e pcI2 10.0.2.2:18773 -e pcX 10.0.2.2:18776 -e peerP "10.0.2.2:$PEER_PORT" -e peerId "$(pc_test_id P)" -e suite "$suite" -e store "$STORE" -e gpsName "$GPS_NAME" -e shareGpsName "$SHARE_GPS_NAME" -e shareOrigName "$SHARE_ORIG_NAME" -e shareFileName "$SHARE_FILE_NAME" -e gpsSha "$GPS_SHA" -e bigName BIG_300MB.jpg -e screenOffName SCREENOFF_280MB.jpg)
# API 25 image: its only network is reported as cellular, so the app uses the debug NET=any override [PR2].
if [ "$suite" = api25 ]; then INST_ARGS+=(-e app.ferry.debug.NET any); fi

# Ph37 (B443): a cold-booted API 29 image dropped the first install ("Broken pipe"): its package service was still starting.
# Only the very first install waits and tries again; what the classes judge stays as it is.
install_first() {
  for _ in 1 2 3; do
    adb install -r "$1" && return 0
    log "install of $(basename "$1") failed, once more in 15 s"; sleep 15
  done
  return 1
}
adb uninstall "$PKG" > /dev/null 2>&1
adb uninstall "$PKG.test" > /dev/null 2>&1
# A retry reinstalls under a new UID: files the first attempt left in Android/data would be EACCES (Ph5a B49).
adb shell rm -rf "/sdcard/Android/data/$PKG" > /dev/null 2>&1
install_first "$APKS/app-debug.apk" || exit 1
install_first "$APKS/app-debug-androidTest.apk" || exit 1
# Phone: the share helper app (another UID) for ShareToFerryTest [CP21].
if [ "$suite" = phone ]; then
  adb uninstall "$PKG.sharehelper" > /dev/null 2>&1
  adb install -r "$APKS/sharehelper-debug.apk" || exit 1
fi
if [ "$SDK" -ge 33 ]; then grant POST_NOTIFICATIONS; fi
case $suite in phone|phone2|phone36|api29) wait_wifi_route ;; esac
# Ph7 B67: no ANR/crash dialogs of other apps (System UI on a cold boot) on top of the screen under test.
adbs settings put global hide_error_dialogs 1 > /dev/null 2>&1
log "hide_error_dialogs=$(adbs settings get global hide_error_dialogs)"
adb logcat -c

trim() { local s=$1; s=${s#"${s%%[![:space:]]*}"}; s=${s%"${s##*[![:space:]]}"}; printf '%s' "$s"; }
# B440: a suite without that class runs in full, so it can never pass with nothing run.
if [ -n "${FERRY_ONLY:-}" ] && ! grep -q "\.$FERRY_ONLY |" "$CI/suites/$suite.txt"; then FERRY_ONLY=""; fi
# Suite file: one line per class, "Class | host steps before | host check after" (# comments) [PA10].
# Read on fd 3: adb reads stdin and would swallow the rest of the file.
while IFS='|' read -r cls before after <&3; do
  cls=$(trim "$cls")
  case $cls in ''|\#*) continue ;; esac
  # B440: `[only:<class>]` in a branch commit's message (android.yml, never on main): only that class, said loudly.
  if [ -n "${FERRY_ONLY:-}" ] && [ "${cls##*.}" != "$FERRY_ONLY" ]; then SKIPPED=$((${SKIPPED:-0} + 1)); continue; fi
  run_class "$cls" "$(trim "$before")" "$(trim "$after")"
  if ! alive; then
    log "emulator offline after $cls: suite stopped (the next attempt starts a new emulator)"
    FAILED=1; OFFLINE=1; break
  fi
done 3< "$CI/suites/$suite.txt"

# ---------- collect ----------
if [ "${OFFLINE:-0}" = 1 ]; then
  log "screenshots, probe files and logcat not collected: the emulator is offline"
elif [ "${UPDATED:-0}" = 1 ]; then
  # Ph21d: the debug app is gone after the update step; its files were saved before it.
  log "screenshots: saved before the update step ($(find "$OUT/screenshots" -name '*.png' | wc -l) png)"
elif how=$(pull_files screenshots "$OUT"); then
  log "screenshots: $how OK ($(find "$OUT/screenshots" -name '*.png' | wc -l) png)"
else
  log "screenshots: every pull way FAILED"
  FAILED=1
fi
if [ "${OFFLINE:-0}" != 1 ]; then
  if [ "${UPDATED:-0}" = 1 ]; then
    cp "$TMP/pre-update/probe/results.txt" "$OUT/probe-results.txt" 2>/dev/null
  elif how=$(pull_files probe "$OUT"); then cp "$OUT/probe/results.txt" "$OUT/probe-results.txt" 2>/dev/null; fi
  # fresh_install (Ph13): the probe results written before the reinstall come first.
  if [ -f "$TMP/pre-fresh/probe/results.txt" ]; then
    cat "$TMP/pre-fresh/probe/results.txt" "$OUT/probe-results.txt" > "$OUT/probe-merged.txt" 2>/dev/null &&
      mv "$OUT/probe-merged.txt" "$OUT/probe-results.txt"
  fi
  timeout 120 adb logcat -d > "$OUT/logcat.txt" 2>&1 || true
fi
echo "----- app log lines (tag Ferry) in logcat ($suite) -----"
grep -E ' (I|W|E) Ferry *:' "$OUT/logcat.txt" | tail -80
echo "----- app crashes in logcat ($suite) -----"
grep -A40 'FATAL EXCEPTION' "$OUT/logcat.txt" | grep -E 'AndroidRuntime' | head -120
echo "----- FERRY_PROBE lines in logcat ($suite) -----"
grep 'FERRY_PROBE' "$OUT/logcat.txt" | sed 's/^.*FERRY_PROBE[^:]*: //'
# Artifacts can't be downloaded into the agent workspace (proxy), so screenshots also go into the job
# log as base64 between markers; android/ci/shots_from_log.py turns a saved job log back into PNGs.
find "$OUT" -name '*.png' | sort | while read -r png; do
  echo "FERRY_PNG_BEGIN ${png#$OUT/}"; base64 -w 0 "$png"; echo; echo "FERRY_PNG_END"
done

# 2.1 (CP134 [PS9]): every PC's logs folder (its ferry-log.txt and the phone/TV app-log.txt it received) goes
# into the job log too, gzip + base64 between "FERRY_LOG_BEGIN <PC>/logs/<path>" and "FERRY_LOG_END";
# `shots_from_log.py --logs JOB.log OUTDIR` turns them back into files.
print_logs() {
  local d name f
  for d in "$TMP"/*/; do
    name=$(basename "$d")
    [ -d "$d"data/logs ] || continue
    find "$d"data/logs -type f -name '*.txt' | sort | while read -r f; do
      echo "FERRY_LOG_BEGIN $name/logs/${f#"$d"data/logs/}"; gzip -c "$f" | base64 -w 0; echo; echo "FERRY_LOG_END"
    done
  done
}
print_logs

# 2.1 Ph19 (CP134 [PS9, PO4]): the log review report (tools/review_logs.py, G1–G12 + facts) over every PC's logs
# folder of this suite, printed into the job log. It never fails the suite.
echo "----- review_logs report ($suite) -----"
set -- "$TMP"/*/data/logs
if [ -e "$1" ] && [ -f "$ROOT/tools/review_logs.py" ]; then
  timeout 120 python3 "$ROOT/tools/review_logs.py" "$@" 2>&1 || echo "review_logs.py failed (exit $?)"
else
  echo "no PC logs folders (or no tools/review_logs.py)"
fi
echo "----- end of review_logs report ($suite) -----"

echo "----- probe results ($suite) -----"
cat "$OUT/probe-results.txt" 2>/dev/null
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  { echo "### $suite (attempt $attempt)"; echo '```'; cat "$RESULTS" "$OUT/probe-results.txt" 2>/dev/null; echo '```'; } >> "$GITHUB_STEP_SUMMARY"
fi
[ -n "${FERRY_ONLY:-}" ] && log "NOT A FULL SUITE: only $FERRY_ONLY ran, ${SKIPPED:-0} lines skipped"
[ "$FAILED" = 0 ] && log "suite $suite: PASS" || log "suite $suite: FAIL"
exit "$FAILED"
