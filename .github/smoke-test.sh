#!/usr/bin/env bash
# Runs inside an Android emulator on CI: install the APK, open a magnet, play a file,
# and check that the app fetched the file list, plays the stream, and didn't crash.
set -u
OUT=smoke
mkdir -p "$OUT"
PKG=com.magnetstreamer
APK=app/build/outputs/apk/release/app-release.apk
# Sintel (Creative Commons film) — has an HTTP web seed, so it downloads reliably on CI.
MAGNET='magnet:?xt=urn:btih:08ada5a7a6183aae1e09d831df6748d566095a10&dn=Sintel&tr=udp%3A%2F%2Fexplodie.org%3A6969&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce&ws=https%3A%2F%2Fwebtorrent.io%2Ftorrents%2F'
TARGET=Sintel.mp4

fail() { echo "SMOKE TEST FAILED: $*"; adb logcat -d > "$OUT/logcat.txt"; adb exec-out screencap -p > "$OUT/failure.png"; exit 1; }

dump_ui() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | sed 's/<node/\n<node/g'
}

adb install -r -g "$APK" || fail "install"
adb logcat -c
adb shell am start -W -a android.intent.action.VIEW -d "'$MAGNET'" $PKG || fail "launch"

echo "Waiting for the file list..."
found=""
for i in $(seq 1 60); do
  sleep 3
  line=$(dump_ui | grep "$TARGET" | head -1)
  if [ -n "$line" ]; then found="$line"; break; fi
  if ! adb shell pidof $PKG > /dev/null; then fail "app process died while fetching metadata"; fi
done
adb exec-out screencap -p > "$OUT/1-file-list.png"
[ -n "$found" ] || fail "file list never appeared"
echo "File list OK"

# Tap the file row (centre of its bounds) to start streaming.
b=$(echo "$found" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | head -1 | grep -o '[0-9]*')
set -- $b
x=$(( ($1 + $3) / 2 )); y=$(( ($2 + $4) / 2 ))
echo "Tapping $TARGET at $x,$y"
adb shell input tap $x $y

echo "Waiting for playback..."
playing=""
for i in $(seq 1 40); do
  sleep 3
  if adb shell dumpsys media_session | grep -q "state=PLAYING\|state=3"; then playing=yes; break; fi
  if ! adb shell pidof $PKG > /dev/null; then fail "app process died after tapping play"; fi
done
sleep 10
adb exec-out screencap -p > "$OUT/2-playing.png"
adb shell dumpsys media_session > "$OUT/media_session.txt"
adb logcat -d > "$OUT/logcat.txt"

if grep -q "FATAL EXCEPTION" "$OUT/logcat.txt"; then
  grep -A 30 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -60
  fail "crash in logcat"
fi
grep -iE "ExoPlaybackException|Playback error" "$OUT/logcat.txt" | head -20
[ -n "$playing" ] || fail "player never reached PLAYING state"

# Seek far ahead to exercise range requests + piece deadlines.
adb shell input keyevent KEYCODE_MEDIA_FAST_FORWARD
adb shell input keyevent KEYCODE_MEDIA_FAST_FORWARD
sleep 15
adb exec-out screencap -p > "$OUT/3-after-seek.png"

# Background playback: press Home, check the session is still playing.
adb shell input keyevent KEYCODE_HOME
sleep 10
adb shell dumpsys media_session > "$OUT/media_session_background.txt"
adb logcat -d > "$OUT/logcat.txt"
grep -q "FATAL EXCEPTION" "$OUT/logcat.txt" && fail "crash after seek/background"
grep -q "state=PLAYING\|state=3" "$OUT/media_session_background.txt" || echo "WARNING: not playing after going to background"

echo "SMOKE TEST PASSED"
