# Cinema HQ v9.1 — streamfix build

An unofficial build of Cinema HQ v9.1 that fixes the stalls when you rewind, fast-forward, turn on
captions or change audio language. It's for personal use: it isn't from or endorsed by
Inside4ndroid, and it's signed with a different key from the official app.

**[`CinemaHQ-v9.1-streamfix.apk`](CinemaHQ-v9.1-streamfix.apk)** (v2)

## Why playback stalled

- Turning on a downloaded subtitle rebuilt the whole stream and re-downloaded everything.
- Each tap of the subtitle-delay control did the same thing, and earlier taps weren't cancelled.
- The player kept no played-back data, so every rewind went back to the network.
- Seeks decoded forward to the exact frame, which takes seconds for 4K files on a TV box.
- For movie and TV links, a single failed request during any of the above ended playback.

## What this build changes

**New streaming engine** (`src/com/chq/fix/`), used for large movie and TV files:

- Downloads 2 MB pieces over up to 3 connections at once.
- **Buffers 20 minutes ahead of and behind the play position.** Once the video's length is known,
  the engine works out the bitrate and keeps that much video around the play position. Recent
  data stays in RAM (1/8 of the app's memory, 24–96 MB). The rest goes to one scratch file in
  the app's cache folder, so rewinds and forward seeks inside the window never touch the network.
- Disk use is capped at 60% of free space, always leaving 2 GB free. 20 minutes is about 1.2 GB
  for a 1080p web release and about 10 GB for a 4K remux, so on a nearly full device the window
  shrinks to fit (`adb logcat` shows the actual size). The file is emptied 30 s after playback
  ends.
- On a seek, downloads that are no longer needed are cancelled at once, so their connections
  serve the new position.
- If a connection stops sending data for 8 s, it's dropped and retried on a new one.
- Debrid hosts that cap connections (HTTP 403/429/503/509 on extra connections) get fewer
  connections instead of errors. A 403 on an expired redirect re-requests the original link.
- HLS/DASH, live TV, small files and servers without range support use the app's original code,
  unchanged.

**Patches to the app** (`build/apply_patches.py`):

- The seek bar follows your finger: drag it and the thumb tracks you, then one seek happens when
  you let go. (Before, it only reacted to taps.) A mouse wheel over the bar scrubs too. The TV
  remote's left/right already worked this way and is unchanged.
- Seeks land on the nearest earlier keyframe (fast) instead of the exact frame.
- The app's 1.5 GB disk cache for very large files is bypassed and its folder deleted. It slowed
  every read and is replaced by the engine's own buffer.
- Rapid subtitle-delay taps cause one reload instead of one per tap.
- Movie and TV streams get 6 automatic retries instead of 3.

**Not fixed:**

- An expired debrid link still ends playback.
- Turning on a downloaded subtitle still restarts the player, though it's quick now because the
  data comes from the buffer.
- The time label next to the bar still shows the play position, not the drag position.

## Test results

`test/EngineTest.java` runs the engine against `test/range_server.py`. All 15 tests pass with a
192 MB heap:

| Test | Result |
|---|---|
| 64 MB sequential read | byte-identical |
| 300 random seeks | 0 mismatches |
| Re-reading already played data (subtitle restart) | 0 network requests, ~4 ms |
| Flaky server (503s, dropped connections) | correct, no errors reach the player |
| Server without range support | falls back to the original code |
| Interrupted read during a seek | stops cleanly |
| Host throttled to 4 MB/s per connection | 11.9 MB/s vs 3.9 MB/s original |
| Far seek while prefetching | first data in ~110 ms |
| Host that stalls connections mid-transfer | recovers, no errors reach the player |
| Host capped at 2 connections | no errors reach the player (v1 failed with HTTP 403) |
| Far seek on the 2-connection host | ~130 ms, no retries (v1 needed 8) |
| 20-minute window | prefetched the full window; rewind into data evicted from RAM came from disk with 0 network requests |
| Memory cap | peak 24 MB of a 24 MB budget |

`test/Verify.java` type-checks every patched method in the built APK (converted with dex2jar),
a check like the one Android runs when it loads the app. All patched code passes.

The engine was tested on a desktop JVM, and the patched APK was decompiled and type-checked. It
hasn't been run on a device.

## Installing

- **Updating from the first streamfix build:** install over it. It's signed with the same key, so
  your settings stay.
- **Coming from the official app:**
  1. Uninstall it first. Android won't install a build signed with a different key over it, so
     local settings and history are lost unless synced via Trakt or debrid.
  2. Sideload `CinemaHQ-v9.1-streamfix.apk`.
  3. Official updates won't install over this build either; uninstall again to go back.

Push notifications may stop working because Firebase checks the app signature.

To watch the engine while playing something:

```bash
adb logcat -s CHQ-Parallel
```

It logs the buffer window size, host connection limits, stalls and retries.

## Rebuilding

`build/build.sh <official-release.apk> <keystore> <alias> <password>` rebuilds the APK from
the official one. The script header lists the tools it needs. Keep your keystore private: anyone
holding it can sign builds that install over yours.
