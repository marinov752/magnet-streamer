#!/usr/bin/env bash
# Generates small audiobook files with chapters for Mp4ChaptersTest.
set -euo pipefail
OUT=${1:-test-media}
mkdir -p "$OUT"
command -v ffmpeg > /dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq ffmpeg; }

cat > "$OUT/meta.txt" <<'META'
;FFMETADATA1
title=Test Book
artist=Test Author
[CHAPTER]
TIMEBASE=1/1000
START=0
END=5000
title=Intro
[CHAPTER]
TIMEBASE=1/1000
START=5000
END=12000
title=Chapter One
[CHAPTER]
TIMEBASE=1/1000
START=12000
END=20000
title=Глава две
META

gen() { ffmpeg -loglevel error -y -f lavfi -i sine=frequency=440:duration=20 -i "$OUT/meta.txt" \
          -map 0:a -map_metadata 1 -map_chapters 1 -c:a aac -b:a 48k "$@"; }
gen "$OUT/book.m4b"
gen -movflags +faststart "$OUT/book_faststart.m4b"
gen "$OUT/book.mp4"
ffmpeg -loglevel error -y -f lavfi -i sine=frequency=440:duration=5 -c:a aac -b:a 48k "$OUT/nochapters.m4a"
ls -la "$OUT"
