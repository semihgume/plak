# Plak

A personal music player for Android that streams from YouTube Music.

Plak is an early-stage hobby project. Everything that talks to YouTube Music (catalog requests, response
parsing, audio stream resolution) is written from scratch in this repository; no extractor library is used.

## Status

Version 0.1.0. What works today:

- Searching YouTube Music for songs, without an account
- Playing a song (Opus, roughly 136–146 kbps)
- Background playback with a media notification and lock-screen controls

Not there yet: play queue, radio, a full-screen player, a local library, downloads, album and artist pages.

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

## Disclaimer

Plak is not affiliated with, endorsed by, or connected to YouTube or Google. It uses a private API that
can change or stop working at any time, and using it may violate YouTube's Terms of Service. Use it at
your own risk.

## License

Plak is free software, licensed under the GNU General Public License, version 3. See [LICENSE](LICENSE).
