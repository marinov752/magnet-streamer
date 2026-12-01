# Magnet Streamer

An Android app that opens a magnet link, shows the files inside it, and streams
audio and video while it downloads. You don't have to wait for the whole torrent.
It's built with audiobooks in mind.

## Install

1. Open the **[Releases](../../releases/latest)** page on your phone.
2. Download `MagnetStreamer-v1.0.X.apk`.
3. Open it. If Android asks, allow installing apps from your browser.

Every push to `main` builds a new APK with GitHub Actions and publishes it as a release.

## Features

- Paste a magnet link or a bare info-hash, or tap a `magnet:` link in a browser and pick the app.
- Shows the file list as soon as peers send the metadata, sorted naturally (Chapter 2 comes before Chapter 10).
- Streams while downloading. Only the files you play get downloaded, in order, and the pieces just
  ahead of the playback position are fetched first. Seeking works.
- Built-in player (ExoPlayer) for MP3, M4A/M4B, AAC, FLAC, OGG/Opus, MP4, MKV and WebM, with playback speed control.
- Background playback with lock-screen and notification controls.
- Chapters play one after another: tapping an audio file queues every audio file in the torrent.
- Remembers where you stopped in each torrent and offers to resume.
- **Open in other app** (VLC, MX Player…) for formats the built-in player can't handle.
- Recent list, per-torrent delete, and **Clear all** for downloaded data.

## How it works

| Part | What it does |
|---|---|
| `TorrentEngine` | A [libtorrent4j](https://github.com/aldenml/libtorrent4j) session. It adds magnets with all files set to "don't download", plus public trackers so hash-only links find peers faster. |
| `StreamServer` | A small HTTP server on `127.0.0.1` with Range support. A read waits until its piece is downloaded and puts deadlines on the pieces right after it. |
| `PlaybackService` | Media3 `MediaSessionService` running ExoPlayer, for background playback. |
| `MainActivity` / `Screens` | The Jetpack Compose UI. |

Downloaded data is stored in the app's own storage
(`Android/data/com.magnetstreamer/files/torrents`) and is removed when you uninstall the app.

## Building locally

Open the folder in Android Studio, or run `gradle assembleRelease` with JDK 17 and the Android SDK installed.

Only stream content you have the right to download.
