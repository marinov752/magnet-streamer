#!/usr/bin/env bash
# Runs inside an Android emulator on CI: install the APK, open a magnet, play a file, seek,
# go to background, and fail on any crash, playback error, or playback that stops advancing.
set -u
OUT=smoke
mkdir -p "$OUT"
PKG=com.magnetstreamer
APK=app/build/outputs/apk/release/app-release.apk
# Sintel (Creative Commons film) — has an HTTP web seed, so it downloads reliably on CI.
MAGNET='magnet:?xt=urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10&dn=Sintel&tr=udp%3A%2F%2Fexplodie.org%3A6969&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce&ws=https%3A%2F%2Fwebtorrent.io%2Ftorrents%2F'
TARGET=Sintel.mp4

save_logs() { adb logcat -d > "$OUT/logcat.txt"; adb shell dumpsys media_session > "$OUT/media_session.txt"; }
fail() { echo "SMOKE TEST FAILED: $*"; save_logs; adb exec-out screencap -p > "$OUT/failure.png"; exit 1; }
alive() { adb shell pidof $PKG > /dev/null; }
dump_ui() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | sed 's/<node/\n<node/g'
}
# Playback state of *our* media session (other system sessions are ignored).
app_state() {
  adb shell dumpsys media_session | awk -v p="package=$PKG" 'index($0,p){f=1} f && /state=PlaybackState/{print; exit}'
}
last_position() {
  adb logcat -d -s MagnetStreamer:I | grep -o 'position=[0-9]*' | tail -1 | cut -d= -f2
}
check_errors() {
  adb logcat -d > "$OUT/logcat.txt"
  if grep -q "FATAL EXCEPTION" "$OUT/logcat.txt"; then
    grep -A 30 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -60; fail "crash ($1)"
  fi
  if grep -q "ExoPlayerImplInternal: Playback error" "$OUT/logcat.txt"; then
    grep -A 12 "Playback error" "$OUT/logcat.txt" | head -30; fail "playback error ($1)"
  fi
}

adb install -r -g "$APK" || fail "install"
adb logcat -c
adb shell am start -W -a android.intent.action.VIEW -d "'$MAGNET'" $PKG || fail "launch"

echo "Waiting for the file list..."
found=""
for i in $(seq 1 60); do
  sleep 3
  found=$(dump_ui | grep "$TARGET" | head -1)
  [ -n "$found" ] && break
  alive || fail "app died while fetching metadata"
done
adb exec-out screencap -p > "$OUT/1-file-list.png"
[ -n "$found" ] || fail "file list never appeared"
echo "File list OK"

b=$(echo "$found" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | head -1 | grep -o '[0-9]*')
set -- $b
adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))

echo "Waiting for playback to start..."
for i in $(seq 1 40); do
  sleep 3
  app_state | grep -q "PLAYING" && break
  alive || fail "app died after tapping play"
done
app_state | grep -q "PLAYING" || fail "never started playing: $(app_state)"
echo "Playback started"

echo "Playing for 60 s..."
sleep 60
adb exec-out screencap -p > "$OUT/2-playing.png"
check_errors "first minute"
pos=$(last_position); echo "position after 1 min: ${pos:-none} ms"
[ "${pos:-0}" -gt 40000 ] || fail "playback did not advance (position=${pos:-none})"

echo "Seeking forward ~2.5 min (fresh range requests + piece deadlines)..."
for i in $(seq 1 10); do adb shell input keyevent KEYCODE_MEDIA_FAST_FORWARD; sleep 0.3; done
sleep 30
adb exec-out screencap -p > "$OUT/3-after-seek.png"
check_errors "after seek"
pos2=$(last_position); echo "position after seek: ${pos2:-none} ms"
[ "${pos2:-0}" -gt $(( ${pos:-0} + 100000 )) ] || fail "seek did not move forward / stalled (position=${pos2:-none})"

echo "Background playback..."
adb shell input keyevent KEYCODE_HOME
sleep 20
check_errors "background"
app_state | grep -q "PLAYING" || fail "stopped playing in background: $(app_state)"
pos3=$(last_position); echo "position in background: ${pos3:-none} ms"
[ "${pos3:-0}" -gt "${pos2:-0}" ] || fail "playback did not advance in background"

save_logs
echo "SMOKE TEST PASSED"
