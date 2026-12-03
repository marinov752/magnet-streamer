#!/usr/bin/env bash
# End-to-end test inside an Android emulator, against a local seeder (see seed.py):
#   library grid → book page (chapters from the M4B) → play → chapter skip → offline download
#   → background playback → restart with the seeder gone (library + downloaded book work offline).
set -u
OUT=smoke
mkdir -p "$OUT"
PKG=com.magnetstreamer
APK=app/build/outputs/apk/release/app-release.apk
MAGNET=$(cat "$1")
SEEDER_PID=${2:-}

save_logs() { adb logcat -d > "$OUT/logcat.txt"; adb shell dumpsys media_session > "$OUT/media_session.txt"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
fail() { echo "SMOKE TEST FAILED: $*"; save_logs; shot failure; dump_ui > "$OUT/failure-ui.xml"; exit 1; }
alive() { adb shell pidof $PKG > /dev/null; }
dump_ui() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | sed 's/<node/\n<node/g'
}
# Waits up to $2 seconds for a node whose text or content-desc contains $1; prints the node.
wait_for() {
  local node=""
  for i in $(seq 1 $(( $2 / 2 ))); do
    node=$(dump_ui | grep -E "(text|content-desc)=\"[^\"]*$1" | head -1)
    [ -n "$node" ] && { echo "$node"; return 0; }
    alive || return 1
    sleep 2
  done
  return 1
}
tap_node() {
  local b; b=$(echo "$1" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | head -1 | grep -o '[0-9]*')
  set -- $b
  adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}
tap() { local n; n=$(wait_for "$1" "${2:-30}") || fail "'$1' not found"; tap_node "$n"; sleep 1; }
# Like tap, but scrolls the screen down until the text shows up.
tap_scrolling() {
  local n=""
  for i in 1 2 3 4 5 6 7 8; do
    n=$(wait_for "$1" 2) && { tap_node "$n"; sleep 1; return 0; }
    adb shell input swipe 160 520 160 200 300; sleep 1
  done
  fail "'$1' not found (scrolled)"
}
# Pop-up menus are separate windows that uiautomator dump doesn't include, so this opens the
# menu button whose label contains $1 and taps item number $2 (from 0) by its position:
# Material 3 menus open just below the button, with 8dp padding and 48dp-tall items.
tap_menu() {
  local item=$2 n b density
  n=$(wait_for "$1" 30) || fail "'$1' not found"
  tap_node "$n"; sleep 2
  b=$(echo "$n" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | head -1 | grep -o '[0-9]*')
  density=$(adb shell wm density | grep -o '[0-9]*' | tail -1)
  set -- $b
  adb shell input tap $(( ($1 + $3) / 2 )) $(( $4 + (32 + 48 * item) * density / 160 ))
  sleep 1
}
# Waits up to $2 seconds for $1, scrolling down a bit each time: lists only lay out what is
# on screen, and the small emulator screen cuts book pages off.
find_scrolling() {
  local end=$(( SECONDS + $2 ))
  while [ $SECONDS -lt $end ]; do
    wait_for "$1" 2 > /dev/null && return 0
    adb shell input swipe 160 480 160 330 300; sleep 1
  done
  return 1
}
scroll_top() { for i in 1 2 3 4 5; do adb shell input swipe 160 200 160 560 150; done; sleep 1; }
# Waits up to $2 seconds for a node whose whole text is exactly $1.
wait_exact() {
  for i in $(seq 1 $(( $2 / 2 ))); do
    dump_ui | grep -q "text=\"$1\"" && return 0
    sleep 1
  done
  return 1
}
app_state() {
  adb shell dumpsys media_session | awk -v p="package=$PKG" 'index($0,p){f=1} f && /state=PlaybackState/{print; exit}'
}
wait_playing() {
  for i in $(seq 1 30); do app_state | grep -q PLAYING && return 0; alive || fail "app died"; sleep 2; done
  fail "not playing: $(app_state)"
}
last_position() { adb logcat -d -s MagnetStreamer:I | grep -o 'position=[0-9]*' | tail -1 | cut -d= -f2; }
check_errors() {
  adb logcat -d > "$OUT/logcat.txt"
  # Only our own crashes count (other apps on the emulator image crash now and then).
  if grep -A 1 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "Process: $PKG,"; then
    grep -A 30 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -A 29 "Process: $PKG," | head -60; fail "crash ($1)"
  fi
  if grep -q "ExoPlayerImplInternal: Playback error" "$OUT/logcat.txt"; then
    grep -A 14 "Playback error" "$OUT/logcat.txt" | head -40; fail "playback error ($1)"
  fi
}

echo "Magnet: $MAGNET"
adb install -r -g "$APK" || fail "install"
adb logcat -c
adb shell am start -W -a android.intent.action.VIEW -d "'$MAGNET'" $PKG || fail "launch"

echo "1. Library grid"
wait_for "Alpha Book" 120 > /dev/null || fail "library never showed its books"
wait_for "Gamma Book" 10 > /dev/null || fail "folder book (Gamma) missing"
wait_for "Test Author" 5 > /dev/null || fail "author from 'Author - Title' file name missing"
# The emulator's network is metered (3G): allow covers on mobile data in Settings.
tap_menu "Menu" 2   # Settings & storage
wait_for "Stream cache" 10 > /dev/null || fail "settings screen: no stream cache row"
wait_for "Covers" 5 > /dev/null || fail "settings screen: no covers row"
tap_scrolling "Download on Wi-Fi only"   # the emulator's network counts as mobile data
tap_scrolling "Load covers on mobile data"
shot 0-settings
adb shell input keyevent KEYCODE_BACK
sleep 12
shot 1-library
check_errors "library"

echo "1b. Categories from folders"
tap "Kids"
sleep 2
dump_ui | grep -q 'Gamma Book' || fail "Kids category should show Gamma Book"
dump_ui | grep -q 'Alpha Book' && fail "Kids category should not show Alpha Book"
shot 1b-category
tap "All categories"
sleep 1

echo "2. Book page with chapters read from the M4B"
tap "Alpha Book"
wait_for "3 chapters" 60 > /dev/null || fail "chapters never read"
find_scrolling "Chapter One" 20 || fail "chapter list not shown"
shot 2-book

echo "2b. Status + a custom list"
scroll_top
tap "Want to read"
tap "+ Add to list"
field=$(dump_ui | grep 'class="android.widget.EditText"' | head -1)
[ -n "$field" ] || fail "no text field in the lists dialog"
tap_node "$field"; sleep 1
adb shell input text "Favorites"
tap "Create"
tap "Done"
wait_for "Favorites" 5 > /dev/null || fail "book not shown on the new list"
shot 2b-lists

echo "3. Play"
tap "Play"
wait_playing
sleep 20
shot 3-player
check_errors "playing"
pos=$(last_position); echo "position: ${pos:-none}"
[ "${pos:-0}" -gt 10000 ] || fail "playback not advancing (${pos:-none})"

echo "4. Next chapter"
tap "Next" 10
sleep 8
pos2=$(last_position); echo "after next chapter: ${pos2:-none}"
[ "${pos2:-0}" -ge 60000 ] || fail "chapter skip did not jump to chapter 2 (${pos2:-none})"
check_errors "chapter skip"
tap "Bookmark" 10
tap "Save" 10

echo "5. Download for offline"
adb shell input swipe 160 200 160 620 250; sleep 2  # pull the player down -> book page
find_scrolling "Bookmarks" 20 || fail "bookmark not shown on the book page"
scroll_top
tap "Download"
wait_for "Downloaded" 90 > /dev/null || fail "download never completed"
shot 4-downloaded

echo "5b. Shelves"
adb shell input keyevent KEYCODE_BACK; sleep 2      # book page -> library
wait_for "All ·" 10 > /dev/null || fail "shelf chips missing"
tap "Listening ·"
sleep 2
# Measure the shelf row now: picking a shelf hides "Continue listening" and moves the row up.
chip=$(wait_for "Listening ·" 10) || fail "Listening shelf chip missing"
set -- $(echo "$chip" | grep -o 'bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | head -1 | grep -o '[0-9]*')
CHIP_Y=$(( ($2 + $4) / 2 ))
dump_ui | grep -q 'Alpha Book' || fail "playing a book should put it on Listening"
shot 5b-listening
node=""
for i in 1 2 3 4 5 6; do   # the shelf row scrolls sideways; swipe until the list chip shows
  node=$(wait_for "Favorites ·" 2) && break
  adb shell input swipe 280 $CHIP_Y 40 $CHIP_Y 300; sleep 1
done
[ -n "$node" ] || fail "Favorites shelf chip not found"
tap_node "$node"; sleep 2
dump_ui | grep -q 'Alpha Book' || fail "Favorites list should show Alpha Book"
dump_ui | grep -q 'Gamma Book' && fail "Favorites list should not show Gamma Book"
shot 5b-favorites

echo "5c. Downloads + stats screens"
tap_menu "Menu" 0   # Downloads
wait_for "Downloaded ·" 15 > /dev/null || fail "Downloads screen doesn't list the downloaded book"
shot 5c-downloads
adb shell input keyevent KEYCODE_BACK; sleep 2
tap_menu "Menu" 1   # Listening stats
wait_for "Last 7 days" 15 > /dev/null || fail "stats screen missing"
shot 5d-stats
adb shell input keyevent KEYCODE_BACK; sleep 2
tap_menu "Sort" 1   # Author
wait_for "Alpha Book" 10 > /dev/null || fail "books missing after sorting"

echo "5d. Remove from Continue listening, then undo"
tap "All ·"
wait_exact "Continue listening" 10 || fail "no Continue listening row"
tap_menu "Book options" 0   # Remove from Continue listening
undo=$(wait_for "Undo" 5) || fail "no undo after removing from Continue listening"
shot 5d-removed
dump_ui | grep -q 'text="Continue listening"' && fail "book still in Continue listening"
tap_node "$undo"; sleep 1   # the undo bar stays 10 s
wait_exact "Continue listening" 10 || fail "undo did not bring the book back"

echo "5e. Mini player: swipe up opens the player, pull down closes it"
# start on the title, above the bottom ~32dp where Android takes swipes up as "go home"
adb shell input swipe 160 588 160 250 200; sleep 2
wait_for "Now playing" 10 > /dev/null || fail "swiping up the mini player did not open the player"
shot 5e-player
adb shell input swipe 160 200 160 620 250; sleep 2
wait_exact "Continue listening" 10 || fail "pulling the player down did not close it"

echo "5f. Default library"
tap_menu "Menu" 3   # Libraries
wait_for "Your libraries" 10 > /dev/null || fail "libraries screen missing"
tap "Make default library"
wait_for "Opens at launch" 5 > /dev/null || fail "library not marked as default"
shot 5f-default
tap "TestLibrary"
wait_for "Alpha Book" 15 > /dev/null || fail "library did not reopen from the list"

echo "6. Background playback"
adb shell input keyevent KEYCODE_HOME
sleep 15
check_errors "background"
app_state | grep -q PLAYING || fail "stopped in background: $(app_state)"

echo "7. Restart with the seeder gone: library + downloaded book must work offline"
[ -n "$SEEDER_PID" ] && kill "$SEEDER_PID" 2>/dev/null
adb shell am force-stop $PKG
sleep 2
adb logcat -c
start=$SECONDS
adb shell am start -W -n $PKG/.MainActivity || fail "relaunch"
wait_for "Alpha Book" 20 > /dev/null || {
  adb logcat -d -s MagnetStreamer | tail -20
  fail "library did not reopen from saved state"
}
echo "library shown $(( SECONDS - start )) s after launch"
[ $(( SECONDS - start )) -le 12 ] || fail "library took too long to show at launch"
shot 5-reopened-offline
tap "Alpha Book" # the "Continue listening" card plays directly; a grid tile opens the book page
sleep 3
if node=$(wait_for "Resume" 4); then tap_node "$node"; fi
wait_playing
sleep 10
check_errors "offline playback"
pos3=$(last_position); echo "offline position: ${pos3:-none}"
[ "${pos3:-0}" -gt 60000 ] || fail "offline resume did not continue where it stopped (${pos3:-none})"
shot 6-offline-playing

save_logs
echo "SMOKE TEST PASSED"
