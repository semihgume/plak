# Plak

A personal music player for Android that streams from YouTube Music.

Plak is an early-stage hobby project. Everything that talks to YouTube Music (catalog requests, response
parsing, audio stream resolution) is written from scratch in this repository; no extractor library is used.

## Status

Version 0.1.0. What works today:

- Searching YouTube Music without an account: songs, albums, artists and playlists, with suggestions and
  recent searches
- Album, artist and playlist pages, and an Explore tab with recommendations, moods and genres, charts and
  new releases; albums and playlists can be saved to the local library as a copy
- Playing a song, with optional loudness normalization. Audio quality is set separately for Wi-Fi and
  mobile data: High (Opus, roughly 136-146 kbps) or Low (about 65 kbps). If the first playback method
  fails, a second one takes over; it serves AAC only. Downloads are always High.
- A play queue (play next, add, reorder, shuffle, repeat) that continues with similar songs by itself, a
  full-screen player, a mini player and a queue view; "start radio" from any song
- Background playback with a media notification and lock-screen controls; the queue survives a restart
- Playback controls in the player: sleep timer, playback speed (pitch is kept), skip silence and an
  equalizer with presets
- A home screen widget with cover, title and playback buttons
- Recovery on the road: unplayable songs are skipped, network failures are retried
- A local library without any account: liked songs, playlists, saved albums, followed artists, play
  history, and a JSON backup and restore; lists can be sorted and searched
- New releases of the artists you follow, and listening statistics (top songs, artists and albums over the
  last 7 days, 30 days or all time)
- Offline: played songs are cached on disk; songs, albums, playlists and liked songs can be downloaded and
  play without a network. Downloads continue while the app is closed and wait when storage is low.
- Sharing a song, album, artist or playlist, and opening YouTube Music links shared from other apps
- Android Auto: browse the library, downloads and recommendations, open albums, artists and playlists,
  search, like, previous/next
- A diagnostics screen with a one-tap self-test and a copyable report. The report contains no account
  data or search terms. It does include the phone's manufacturer and model, the Android and app
  versions, and the recent event log, which names the songs played by their video id.
- English and Turkish, following the phone or chosen in settings

There is no sign-in: Plak cannot use a YouTube account, its playlists or its recommendations.

## Building

There are no releases and no prebuilt APKs. To use Plak, build it yourself.

Requirements:

- JDK 17
- The Android SDK with platform 36. Gradle finds it through the `ANDROID_HOME` environment variable, or
  through an `sdk.dir=/path/to/Android/Sdk` line in a `local.properties` file in the project root (that
  file is not committed).
- A phone or emulator running Android 8.0 (API 26) or newer, with USB debugging for `adb`.

```
export JAVA_HOME=/path/to/jdk-17
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Android Auto only lists apps installed from the Play Store unless you allow others. To see Plak on the car
screen: in Android Auto settings, tap the version entry ten times to enable developer mode, then open the
developer settings (top-right menu) and turn on "Unknown sources".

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

Plak is free software: you can redistribute it and/or modify it under the terms of the GNU General Public
License as published by the Free Software Foundation, either version 3 of the License, or (at your option)
any later version. See [LICENSE](LICENSE).
