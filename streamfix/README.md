# Cinema HQ v9.1 — streamfix build

An unofficial build of Cinema HQ v9.1 that fixes the stalls when you rewind, fast-forward, turn on
captions or change audio language. It's for personal use: it isn't from or endorsed by
Inside4ndroid, and it's signed with a different key from the official app.

**[`CinemaHQ-v9.1-streamfix.apk`](CinemaHQ-v9.1-streamfix.apk)**

## Why playback stalled

- Turning on a downloaded subtitle rebuilt the whole stream and re-downloaded everything.
- Each tap of the subtitle-delay control did the same thing, and earlier taps weren't cancelled.
- The player kept no played-back data, so every rewind went back to the network.
- Seeks decoded forward to the exact frame, which takes seconds for 4K files on a TV box.
- For movie and TV links, a single failed request during any of the above ended playback.

## What this build changes

**New streaming engine** (`src/com/chq/fix/`), used for large movie and TV files:

- Downloads 2 MB pieces over 3 connections at once and reads ahead of playback.
- Keeps recent and upcoming video in a memory cache capped at 1/8 of the app's memory
  (24–96 MB). Rewinds, nearby seeks and the subtitle-triggered restart are served from memory.
- Retries dropped connections and server errors on its own, resuming where it stopped.
- Backs off when a host limits connections: HTTP 429 drops to one connection, HTTP 503 drops
  one and ramps back up. If an expired redirect returns 403, it re-requests the original link.
- HLS/DASH, live TV, small files and servers without range support use the app's original code,
  unchanged.

**Small patches to the app** (`build/apply_patches.py`):

- Seeks land on the nearest earlier keyframe (fast) instead of the exact frame.
- Rapid subtitle-delay taps cause one reload instead of one per tap.
- Movie and TV streams get 6 automatic retries instead of 3.

**Not fixed:** an expired debrid link still ends playback, and turning on a downloaded subtitle
still restarts the player (it's quick now because the data comes from memory).

## Test results

`test/EngineTest.java` runs the engine against `test/range_server.py`. All 10 tests pass:

| Test | Result |
|---|---|
| 64 MB sequential read | byte-identical |
| 300 random seeks | 0 mismatches |
| Re-reading already played data (subtitle restart) | 0 network requests, ~2 ms |
| Flaky server (503s, dropped connections) | correct, no errors reach the player |
| Server without range support | falls back to the original code |
| Interrupted read during a seek | stops cleanly |
| Host throttled to 4 MB/s per connection | 11.8 MB/s vs 3.9 MB/s original |
| Memory cap with a 192 MB heap | peak 24 MB of a 24 MB budget |

The engine was tested on a desktop JVM. The patched APK was decompiled and checked, but hasn't
been run on a device.

## Installing

1. Uninstall the official Cinema HQ first. Android won't install a build signed with a
   different key over it, so local settings and history are lost unless synced via Trakt or debrid.
2. Sideload `CinemaHQ-v9.1-streamfix.apk`.
3. Official updates won't install over this build either; uninstall again to go back.

Push notifications may stop working because Firebase checks the app signature.

To watch the engine while playing something:

```bash
adb logcat -s CHQ-Parallel
```

## Rebuilding

`build/build.sh <official-release.apk> <keystore> <alias> <password>` rebuilds the APK from
the official one. The script header lists the tools it needs. Keep your keystore private: anyone
holding it can sign builds that install over yours.
