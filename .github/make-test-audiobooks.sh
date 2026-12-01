#!/usr/bin/env bash
# Generates test audio for CI:
#   $1/                 files for Mp4ChaptersTest (unit tests)
#   $1/TestLibrary/     a small audiobook library that the emulator test streams from a local seeder
set -euo pipefail
OUT=${1:-test-media}
mkdir -p "$OUT"
command -v ffmpeg > /dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq ffmpeg; }

chapters() { # $1 = file, $2 = total ms, $3 = book title, then title=start(ms) pairs
  local f=$1 total=$2 book=$3; shift 3
  { echo ";FFMETADATA1"; echo "title=$book"; echo "artist=Test Author"
    local starts=() titles=()
    for kv in "$@"; do titles+=("${kv%%=*}"); starts+=("${kv##*=}"); done
    for i in "${!starts[@]}"; do
      local end=$total; [ $((i + 1)) -lt ${#starts[@]} ] && end=${starts[$((i + 1))]}
      printf '[CHAPTER]\nTIMEBASE=1/1000\nSTART=%s\nEND=%s\ntitle=%s\n' "${starts[$i]}" "$end" "${titles[$i]}"
    done; } > "$f"
}
q() { ffmpeg -loglevel error -y "$@"; }

# ---- unit-test files
chapters "$OUT/meta.txt" 20000 "Test Book" "Intro=0" "Chapter One=5000" "Глава две=12000"
q -f lavfi -i color=c=orange:s=320x320 -frames:v 1 "$OUT/cover.jpg"
gen() { q -f lavfi -i sine=frequency=440:duration=20 -i "$OUT/meta.txt" -i "$OUT/cover.jpg" \
          -map 0:a -map 2:v -map_metadata 1 -map_chapters 1 -c:a aac -b:a 48k -c:v copy \
          -disposition:v:0 attached_pic "$@"; }
gen "$OUT/book.m4b"
gen -movflags +faststart "$OUT/book_faststart.m4b"
gen "$OUT/book.mp4"
q -f lavfi -i sine=frequency=440:duration=5 -c:a aac -b:a 48k "$OUT/nochapters.m4a"

# ---- emulator test library: Category / Author / Title / "Author - Title.m4b" (+ cover.jpg)
LIB="$OUT/TestLibrary"
A="$LIB/Fiction/Test Author/Alpha Book"; B="$LIB/Fiction/Beta Author/Beta Book"; G="$LIB/Kids/Gamma Book"
mkdir -p "$A" "$B" "$G"
chapters "$OUT/alpha.txt" 180000 "Alpha Book" "Intro=0" "Chapter One=60000" "Chapter Two=120000"
q -f lavfi -i color=c=royalblue:s=600x600 -frames:v 1 "$A/cover.jpg"
q -f lavfi -i "sine=frequency=330:duration=180" -i "$OUT/alpha.txt"   -map 0:a -map_metadata 1 -map_chapters 1 -c:a aac -b:a 32k "$A/Test Author - Alpha Book.m4b"
q -f lavfi -i color=c=seagreen:s=400x400 -frames:v 1 "$OUT/beta.jpg"
q -f lavfi -i "sine=frequency=550:duration=60" -i "$OUT/beta.jpg" -map 0:a -map 1:v   -metadata title="Beta Book" -metadata artist="Beta Author" -c:a aac -b:a 32k -c:v copy   -disposition:v:0 attached_pic "$B/Beta Author - Beta Book.m4b"
q -f lavfi -i color=c=crimson:s=400x400 -frames:v 1 "$G/cover.jpg"
q -f lavfi -i "sine=frequency=440:duration=40" -c:a libmp3lame -b:a 32k "$G/part01.mp3"
q -f lavfi -i "sine=frequency=660:duration=40" -c:a libmp3lame -b:a 32k "$G/part02.mp3"
ls -laR "$OUT"
