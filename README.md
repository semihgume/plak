# Plak

A personal music player for Android that streams from YouTube Music.

Plak is an early-stage hobby project. Everything that talks to YouTube Music (catalog requests, response
parsing, audio stream resolution) is written from scratch in this repository; no extractor library is used.

## Status

Version 0.1.0. What works today:

- Searching YouTube Music without an account: songs, albums, artists and playlists, with suggestions
- Album, artist and playlist pages, and an Explore tab with recommendations; albums and playlists can be
  saved to the local library as a copy
- Playing a song (Opus, roughly 136–146 kbps), with optional loudness normalization
- A play queue that continues with similar songs by itself, a full-screen player and a queue view
- Background playback with a media notification and lock-screen controls; the queue survives a restart
- Recovery on the road: unplayable songs are skipped, network failures are retried
- A local library without any account: liked songs, playlists, play history, JSON backup and restore;
  lists can be sorted and searched
- Offline: played songs are cached on disk; songs, playlists and liked songs can be downloaded and
  play without a network
- Android Auto: browse the library, downloads and recommendations, open albums, artists and playlists,
  search, like, previous/next
- A diagnostics screen with a one-tap self-test and a copyable report that contains no personal data
- English and Turkish, following the phone or chosen in settings

Not there yet: a fallback for when the single playback client identity stops working.

## Building

Requirements: JDK 17 and the Android SDK with platform 36.

```
export JAVA_HOME=/path/to/jdk-17
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Tests

```
./gradlew :innertube:test :app:testDebugUnitTest   # offline tests
./gradlew :innertube:test -Dplak.live=true         # also runs tests against the real YouTube API
```

The live tests are the first thing to run when playback stops working: YouTube changes its private API
without notice, and they show which step broke.

## Project layout

- `innertube/` — plain Kotlin library: search, parsing, stream resolution. No Android dependencies.
- `app/` — the Android app: Jetpack Compose UI, Media3 playback service, chunked audio data source.
- `tools/probe/` — small Python scripts for measuring how YouTube responds to different client identities.
- `tools/auto/dhu.sh` — starts the Android Auto Desktop Head Unit for testing the car screen on a PC.

## Disclaimer

Plak is not affiliated with, endorsed by, or connected to YouTube or Google. It uses a private API that
can change or stop working at any time, and using it may violate YouTube's Terms of Service. Use it at
your own risk.

## License

Plak is free software, licensed under the GNU General Public License, version 3. See [LICENSE](LICENSE).
