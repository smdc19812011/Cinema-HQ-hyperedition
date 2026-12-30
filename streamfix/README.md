# Media-HQ (Cinema HQ v9.1 streamfix build)

An unofficial build of Cinema HQ v9.1, renamed **Media-HQ** in v6.9, that fixes the stalls when you rewind, fast-forward, turn on
captions or change audio language. v5 also adds **Media Queue** and **Continue Watching** to the
main menu, and v6 adds optional **frame generation** to play 24/25/30 fps video at 50/60 fps,
**match frame rate** to switch the TV to each video's frame rate, and an on-screen FPS display.
v6.5 adds **frame blending at 90 fps** and points the app's update check at this repository, and
v6.6 adds **playback focus** to leave more of the device to the video, and v6.7 adds **frame
blending at 120 fps** for TVs with a 120 Hz mode. v6.8 removes skins and makes the app's built-in
**Netflix-style interface** the only look, and v6.9 renames the app **Media-HQ** with a new
opening animation, icons and TV banner. v7.0 makes the screens closer to Netflix (white Play
buttons, smaller cards, red progress bar), v7.1 has a new cinematic opening, and v7.2 adds Trending, Most Popular and
New Releases rows to the Movies page. v7.5 removes the bandwidth-sharing SDKs, v7.6 ranks the Movies rows from several sources, and v7.7 adds rows to the TV Shows page. It's for personal use: it isn't from or endorsed by Inside4ndroid, and it's signed with
a different key from the official app.

**[`CinemaHQ-v9.1-streamfix.apk`](CinemaHQ-v9.1-streamfix.apk)** (v7.7, update version 914)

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

**Source list and provider search** (v3):

- Each source in the list gets a line showing whether its link works and whether it's fast
  enough for its quality:

  | Line | Meaning |
  |---|---|
  | ⚪ Checking… | test still running |
  | 🟢 Good · 320 ms · 18 Mbps | first byte within 2 s and at least 1.5× the speed the quality needs |
  | 🟡 OK | fast enough, with little to spare |
  | 🟠 Slow, may buffer | slower than the quality needs |
  | 🔴 Not working · reason | dead link, HTTP error, timeout, or the host returned a web page instead of video |
  | 🟢 Responding / 🟡 Slow to respond | embed or DASH links: only checks that the server answers |
  | ⚪ Torrent · not checked here | torrents aren't tested |

  The speed a quality needs is taken as 20 Mbps for 4K, 12 for 1440p, 8 for 1080p, 4 for 720p,
  2 for 480p and below, and 5 when unknown. For HLS the test follows the playlist to the
  highest-quality variant, uses its declared bitrate and times its first segment.
- The list sorts itself by that line (v4): 🟢 Good first, then 🟢 Responding, 🟡 OK, 🟡 Slow to
  respond, sources still being checked and torrents, 🟠 Slow, and 🔴 Not working last. Sources
  with the same rating keep the app's order. The list re-sorts each time a check finishes, so rows
  move while checks run. A row that moves keeps its identity, so the TV remote's focus stays on
  it.
- The test uses the player's own request settings (user agent, referer, cookies), reads up to
  1 MB per source (stopping after 4 s), and runs 4 at a time. To sort, every non-torrent source
  in the list gets checked, not only the ones on screen. Results are kept for 10 minutes. On a
  metered connection, a list of 30 sources costs up to about 30 MB.
- The speed is measured over one connection. The streaming engine plays large files over up to
  3, so a 🟠 file source can still play smoothly.
- Provider search ran only 4 providers at a time, and a provider that never answered held its
  slot for up to 2 minutes. Now 10 run at once and each gets 30 s; one that takes longer counts
  as finding nothing. Results from fast providers still appear as they arrive.

**Media Queue and Continue Watching** (v5):

- Two new main menu entries, right after Games:
  - **Media Queue** lists titles you saved to watch later. Movie and TV show pages get a
    **Queue** button next to Favourite; tap it again (it then reads **Queued**) to take the title
    off. Newest additions come first.
  - **Continue Watching** lists movies and episodes you've started but not finished (anything the
    player saved a position for, up to 95% watched), newest first, with only the latest episode
    of each show.
- Both use the Watch History screen layout, with its type filters, progress bars and the same
  tap-to-open behaviour. The title and empty-screen text change to match.
- The queue is separate from Favourites and is saved on the device only, per profile. It isn't
  synced to your account or Trakt, and it's lost if you uninstall or clear the app's data.
- **Remove** in Media Queue only takes the title off the queue. **Clear Queue** empties it.
- **Remove** in Continue Watching deletes that entry from your watch history, the same as removing
  it on the History screen. **Clear All** there deletes only the entries shown in Continue
  Watching, not your whole history.
- If you've rearranged the menu before, the two entries are added after Games in your saved order.
  Move them like any other entry.
- Continue Watching uses the resume positions the player already saves. Something played before
  this build was installed shows up only if the app saved a position for it.
- On the second movie page layout, where Favourite is a round heart, the Queue button keeps its
  own size, so that row may look slightly different.

**Frame generation** (v6):

- **Settings → Video → Frame generation** offers three choices:
  - **Off (use the TV's own motion smoothing)**, the default. Most TVs have their own smoothing
    (MEMC: Motion Plus, TruMotion, Motionflow and so on) in the TV's picture settings. An app can't
    see or control that setting, so this choice is always available.
  - **Frame blending** mixes the two nearest frames. It's cheap and smoother than plain 24 fps,
    but moving edges get a slight ghost.
  - **Motion interpolation (experimental)** works out how each part of the picture moved between
    two frames and draws the in-between frames along that path. It's the smoothest option, but
    fast or complex motion can smear, as with any frame interpolation.
- Opening the setting first checks what the device can do: it times each step on the GPU at 1080p
  and reads the highest refresh rate the screen supports. Choices the check advises against are
  dimmed, with the reason underneath (for example, the GPU is too slow or the screen can't run at
  50/60 Hz). You can still select one: a **Try anyway** prompt explains the risk first, since the
  check can be too cautious and frame generation falls back to normal playback anyway if it can't
  start or keep up. The result is saved, so the check runs again only after a system update.
- A change applies to the next video you play.
- **Light motion interpolation** (v6.4) for slower TVs: motion interpolation has a full and a
  light version, and picks one automatically. The device check times both. If only the light one
  fits, motion interpolation stays selectable and runs light ("in a lighter version that suits
  this TV"). If the full version starts falling behind during a video, it switches to light
  before giving up, and only turns off if light can't keep up either. The FPS box shows
  `working (light)` when it's in use.
- The light version does a smaller first search, skips the full-size fine-tuning pass, and draws
  each in-between frame from 3 texture reads per pixel instead of 8. On the software GPU used for
  testing it took about 42% of the full version's GPU time (motion search 40%, in-between frames
  56%, close to plain blending). Its motion is accurate to about 1 px instead of a fraction of a
  pixel, and it handles movement up to 64 px between frames.
- Updating re-runs the device check once, the next time you open the setting, so it can time the
  light version.
- Frame generation skips, and plays normally:
  - 4K and anything else larger than 1080p
  - HDR (HDR10, HLG) and DRM-protected video
  - video that's already 50 fps or faster
- If the GPU misses too many screen refreshes while playing (more than 15% of them), frame
  generation turns itself off for that video and shows a message. Playback carries on normally.
- While it's on, the player hands frames over up to 120 ms ahead of time instead of 50 ms, so the
  next real frame is always available to draw from. Sound stays in sync.
- Motion interpolation finds movement in three steps: a rough search on a 1/16-size picture,
  two passes at 1/4 size where each block can borrow its neighbours' results, and a final
  per-pixel pass at full size. A filter then removes stray vectors. Where the frames before and
  after don't agree (things appearing or disappearing), it falls back towards the nearer real
  frame.

**Frame blending at 90 fps** (v6.5) and **at 120 fps** (v6.7):

- Two choices under Frame generation, one for 90 Hz and one for 120 Hz screens. They work the
  same way; everything below about 90 Hz applies to 120 Hz too. 120 fps needs 120 Hz offered at
  the TV's current resolution (119.88 Hz counts), and a GPU that can blend 120 frames a second.
  60 fps video on a 120 Hz screen gets one blended frame between each pair, the smoothest case.
  Many Android TV boxes and TVs only offer 120 Hz at 1080p or not at all, so check the reason
  shown in the list if it's dimmed.

- A fourth choice under **Settings → Video → Frame generation**. While it's working on a video, the
  app asks the TV for its 90 Hz mode and blends frames up to 90 per second. When the video ends,
  or frame blending stops for it, the TV goes back to its previous refresh rate.
- 50/60 fps video is blended too: 60 fps on a 90 Hz screen otherwise shows frames for uneven
  lengths of time. Video above 60 fps, 4K, HDR and protected video play normally, as with the
  other modes.
- The device check dims it, with the reason, when the TV has no 90 Hz mode at its current
  resolution or the GPU can't blend 90 frames a second (for a 30 fps video). Most TVs only offer
  50/60 Hz, or 60/120 Hz, so expect it to be dimmed on many of them. **Try anyway** still works.
  Without a 90 Hz mode it blends at the screen's normal rate, the same as plain frame blending.
- It never changes the resolution. It doesn't need Match frame rate, and takes priority over it
  while it's working. If it isn't used for a video (4K, HDR, faster than 60 fps), Match frame
  rate works as usual when it's on.
- The FPS box shows `frame blending (90 fps)`, and its Display line shows `90 Hz` once the TV has
  switched.
- Updating re-runs the device check once, so it can look for a 90 Hz mode.

**Bandwidth-sharing SDKs removed** (v7.5). The official app carries SDKs that use your internet connection
to earn its developer money, and builds up to v7.4 kept them:

- **EarnFM** (`com.fleet`) was started every time the app opened and when the device booted, and its consent
  was recorded as "grant" without checking the popup's answer. No setting turned it off.
- **Hopmn** (`io.hopmonsdk`) started once you pressed the popup's only button, Okay. It also started a third
  one, **IMSDK** (`com.imsdk`).

`build/no_sharing.py` takes out their classes and server addresses, the native library `libhopmn.so`, their
background service and network receiver, the app's start-at-boot receiver (all it did was start them), the
special-use foreground permission, the "Help Keep Media-HQ Free" popup and Settings' Resource Sharing section.
The build stops if anything still refers to them. Builds up to v7.4 also left an hourly background job behind
for IMSDK, which survives an update; the app cancels it at launch (`Sharing.java`). Two small helper classes keep their old names
(`com.imsdk.m`, `com.fleet.b`) because the rest of the app calls them; all they do is raise errors.
Google's Firebase (messaging, analytics, crash reports) is a separate thing and is unchanged.

**Movies page scrolls as one page** (v7.4). v7.2 and v7.3 left the rows squeezed into one row's height
with empty space below, and the old "Movies" heading over "Trending Now". Both versions patched the page
frame used by skin layouts (`sb.x.e`), but since v6.8 no skin layout is installed, so the Movies page never
runs that code: it takes the other branch of `bc.a.e`, a plain column of banner, filters, heading and row.
Now that column scrolls (`Rows.moviesPage`), so the rows use the whole screen and the banner moves off the top as
you go down (focusing the banner's Play button glides back to the very top), and the column's own heading is left out once the rows have loaded (`Rows.moviesCaption`). The v7.2
and v7.3 frame hooks are removed.

**Rows on the TV Shows page** (v7.7). TV Shows had one row and empty space under it; now it scrolls and has
rows like Movies. Both pages share the same code (`Shelf.java` picks the titles, `Rows.java` draws them).

| Row | Ranked by |
| --- | --- |
| Trending Now | Trakt (being watched right now) blended with TMDB's trending this week |
| Most Popular | Trakt (most watched this week) and Cinemeta, blended |
| New Shows | Shows first aired in the last 90 days: those on the viewing charts first, then TMDB's most popular |
| Top 10 on Netflix | Netflix's own weekly file: worldwide, English and non-English together, by views, one place per show |
| Most Watched of All Time | Trakt |
| TV Shows | The page's own row (TMDB), which follows the filters |

- The rules are the same as for Movies: each show is in one row only, Netflix's list is kept whole, and the
  lists are saved for 6 hours.
- Also fixed: the star before the rating on a show's page was garbled ("â˜…"), a mistake in the original app.
- Apple's TV chart isn't used: it ranks season sales, so it's mostly old box sets on offer.
- Netflix's file has names but no years, so a show's id is taken from another chart that has the same name;
  otherwise it's matched by name, recent shows first. That's the likeliest place for a wrong match.

**Rows from several rankings** (v7.6). The Movies rows used to come from one source, TMDB's popularity
score, so they all showed nearly the same films. Now (`Charts.java`, `Shelf.java`):

| Row | Ranked by |
| --- | --- |
| Trending Now | Trakt (being watched right now) blended with TMDB's trending this week |
| Most Popular | Trakt (most watched this week), Cinemeta (Stremio's catalogue) and Apple's store chart, blended |
| New Releases | Films from the last 90 days: those on the viewing and store charts first, then TMDB's most popular (v7.7) |
| Top 10 on Netflix | Netflix's own weekly Top 10 file: worldwide, English and non-English films together, by views |
| Box Office | Trakt's US weekend box office |
| Movies | The page's own row (TMDB), which follows the Genre / Sort / Year filters |

- **Each film is shown once.** Netflix's Top 10 and Box Office keep their full, true order (a film can be on
  both); the other rows leave out anything in those two or in a row above, and anything not released yet. So the biggest cinema films are
  in Box Office rather than Trending Now. The Movies row also skips them until you set a filter.
- Blending: a film scores on every list it's on, more the higher it is, so films that several sources agree on
  come first.
- Chart entries are matched to TMDB (for artwork and details) by TMDB id, or by title and year. An entry
  that can't be matched is left out rather than guessed.
- A source that can't be reached is skipped; with none of them, the rows fall back to TMDB alone.
- The lists are saved for 6 hours, so the rows appear straight away on the next launch. New lists only
  replace the ones on screen while the page is scrolled to the top.
- The app now contacts Trakt (with the key it already had), Netflix, Apple and Cinemeta to download these
  charts. Nothing about you or what you watch is sent, though like any website they can see your IP
  address; for Apple the address includes your device's country, to get the local chart.

**Movies page rows** (v7.2): the Movies page had one row and a lot of empty space under it, so it got
rows above the page's own Movies row.

- The rows use the page's own row and card code, so cards look, focus and open the same; focusing one
  shows it in the banner like before.
- The rows load in the background through the app's own TMDB client. Until they arrive, or if TMDB
  can't be reached, the page looks as before (it retries after a minute).
- The banner's **Play** button is now white with black text too (it's a different button from the one
  v7.0 changed, `vd.g.b`).

**New opening animation** (v7.1): an original cinematic opener (not a copy of any service's
intro). On black, a thin red light line flares out from the centre and opens like a slit to reveal
MEDIA HQ, backlit in red; a red glow sweeps behind the letters, then the slit closes back to the
line, which flares and shrinks to a point. 3.5 s at 1080p60, about 0.85 MB.

**Closer to Netflix** (v7.0), from screenshots of the TV:

- The top bar's red brand now says **MEDIA HQ** (v6.9 missed it: it's drawn in code, `a.a`).
- The **Watch** button on movie, show and episode pages and the **Play** button on the billboard
  are white with black text; the other buttons stay dark grey. Labels marked this way are
  remembered, so the music player's Play button may turn white too.
- Only one **Queue** button on the movie page: v5 also put one after the watched toggle.
- Landscape cards are **156 x 88 dp** instead of 220 x 124, so about six fit across a row instead
  of four. Card Size in Settings still scales them.
- The player's progress bar is **red** while playing; it used to be red only while selected and
  dark grey otherwise.
- A glitch-style opening animation (replaced in v7.1).
- Not done yet: a darker fade behind the detail page text, and a red scrubber dot.

**Renamed to Media-HQ** (v6.9):

- The launcher, the TV home screen, the app's title bar and every message that said "CinemaHQ" or
  "Cinema HQ" now say **Media-HQ**, in all of the app's languages (282 strings).
- New opening animation (replaced again in v7.0).
- New launcher icons (MHQ), Android TV banner and splash logo in the old logo's style (heavy
  MEDIA, thin HQ) with the C-flix red, including the Christmas versions and the notification icon.
- What stays: the `cinemahq.app` account site (sign-in, Cloud Sync) is the real address, so
  messages that mention it still say cinemahq.app. The package name stays `com.app.mlounge` so
  this installs over earlier builds and keeps your settings, and internal names (download folder
  `Downloads/CinemaHQ`, database, player user agent) stay so downloads, history and sources keep
  working. The APK file keeps its name, because earlier builds look for that file when updating.
- The artwork is drawn by `brand/make_brand.py` (fonts: Anton and Oswald, SIL Open Font License)
  into `brand/res/`; `build/apply_patches.py` copies it over the matching files in the APK and
  rewrites the string table with `build/arsc_strings.py`.

**Netflix-style interface, skins removed** (v6.8):

- The app always uses its built-in **C-flix** layout, which the app itself describes as a
  "Netflix-style look - top navigation, billboard hero and wide landscape rows". Its colours are
  near-black (`#141414` background, `#181818` cards), white and grey text, a red accent
  (`#E50914`) and a green highlight. It's the app's own design: it has no Netflix name or logo.
- Skins are gone: whatever skin was chosen before, and any installed skin, is ignored. Settings
  no longer shows Skin, Skin manifest URL, Install / refresh skins or Update skins at startup;
  Language, Card Size, Text Size and Interface Layout stay. Installed skins aren't listed or
  re-downloaded at start-up any more (their files stay on the device, unused).
- C-flix was already one of the app's built-in skins, so every screen has a C-flix version. This
  build doesn't redesign any screen; it locks the app to that one.

**Playback focus** (v6.6):

- **Settings → Video → Playback focus** is on by default. It holds back the app's other work while a
  video plays, so frame generation (and the video itself) get more of the device.
- While any video plays, source health checks wait. Each check downloads a 1 MB sample of its
  link, 4 at a time, so starting a video before the Sources list finished checking used to leave
  them downloading alongside the video. Checks still queued run once the video stops.
- While frame generation is working:
  - its thread runs at display priority, so Android wakes it in time for each screen refresh.
    Most missed refreshes come from the thread starting late, not from the GPU being too slow.
  - the far part of the 20-minute buffer downloads over one connection instead of three. The
    near buffer just ahead of the play position (8 to 32 MB, depending on memory) keeps all
    three, so seeking and recovering from a slow link are unchanged. One connection is still
    much faster than the video plays, so the far buffer still fills, just more slowly.
- Switch it off if anything misbehaves; everything then works as in v6.5.
- Frame generation runs on the GPU, while downloading and the app's own screens mostly use the
  CPU. So playback focus doesn't make the GPU any faster: what it changes is how promptly frame
  generation gets its turn. To see whether it helps on your TV, turn on Show FPS and compare
  the **Missed refreshes** line with it on and off.
- Things on the TV itself also help: close other apps, set Developer options → Background
  process limit to "At most 1 process", and turn the TV's own motion smoothing off while using
  the app's frame generation.

**Updates from this repository** (v6.5):

- The app's built-in update check now reads [`version.json`](version.json) from this repository's
  `main` branch, instead of cinemahq.app. When it offers an update, the download is the
  `CinemaHQ-v9.1-streamfix.apk` in this folder on `main`, instead of the official APK (which
  wouldn't install over this build anyway, since it's signed with a different key).
- `version.json` holds `Version`, a whole number in the app's scheme (major × 100 + minor, so 902
  shows as v9.2), and `Changelog`, the text shown in the update prompt. The app offers the update
  when `Version` is higher than its own.
- This build is 914 (v6.5 was 902 ... v7.6 913, so all of them offer it as an update). Builds before v6.5 still check cinemahq.app; install one of these by hand once.
- To publish an update:
  1. Raise `INSTALLED` in `src/com/chq/fix/Update.java` (to 915, say) and rebuild.
  2. Set `Version` in `version.json` to the same number and write the changelog.
  3. Commit the new APK and `version.json` together and push to `main`.

  A test checks that the two numbers match, so a build can't keep offering itself as an update.
  GitHub caches raw files for up to 5 minutes, so the prompt and the new APK can take that long to
  appear.

**Match frame rate** (v6.3):

- **Settings → Video → Match frame rate** (off by default) switches the TV's refresh rate to suit
  each video while it plays, then switches back when the video ends. This is what other players
  call auto frame rate (AFR). It removes the judder you get showing 24 fps films on a 60 Hz screen.
- It picks a refresh rate that's a whole multiple of the video's frame rate, at the TV's current
  resolution:

  | Video | Display |
  |---|---|
  | 23.976 fps (most films and series) | 23.976 Hz, or 24 Hz if the TV has no 23.976 Hz mode |
  | 24 fps | 24 Hz |
  | 25 / 50 fps (PAL TV) | 50 Hz |
  | 29.97 / 59.94 fps | 59.94 Hz |
  | 30 / 60 fps | 60 Hz (usually no switch) |

  If nothing fits (for example, a TV that only offers 50 and 60 Hz playing a film), or the video
  doesn't state its frame rate, the display is left alone.
- Most TVs go dark for a second or two when the refresh rate changes. That's the TV re-syncing.
- It never changes the resolution.
- It's skipped while frame generation is working on a video, because frame generation needs the
  display at 50/60 Hz. When frame generation isn't used (4K, HDR, 50/60 fps video, or it switched
  itself off), it matches the frame rate as normal. So 4K HDR films still get 23.976 Hz with both
  on.
- The TV decides whether to honour the request. Most Android TV devices do; a few ignore it or
  only switch when "Match content frame rate" is turned on in the TV's own display settings. With
  Show FPS on, the box's **Display** line shows the refresh rate in use.

**Show FPS** (v6.1):

- **Settings → Video → Show FPS**, under Frame generation, turns on a small box in the top-left
  corner while a video plays. It's off by default; select the row to switch it on or off.
- The box updates once a second and shows:
  - the frame rate reaching the screen. When frame generation is working, it shows both rates,
    for example `60 fps (video 24 fps)`.
  - frame generation's status for this video: off, starting, working, not needed at this frame
    rate, not used (with the reason, for example HDR video or already 60 fps), or stopped because
    the GPU couldn't keep up.
  - the display's refresh rate (handy for checking Match frame rate).
  - while frame generation is working, **Missed refreshes**: the share of screen refreshes in the
    last second that got no new frame (v6.6). A few percent is normal; frame generation turns
    itself off above 15%.
  - dropped frames, if any.
- The frame rates are counted, not taken from the file: video fps is how many frames the decoder
  delivered in the last second, and the screen rate is how many frames frame generation drew.
  Paused video shows 0 fps.
- The box sits 24 dp in from the edges to stay clear of TV overscan, and it never takes the
  remote's focus.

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

`test/HealthTest.java` runs the source check and the provider time limit against the same test
server. All 15 tests pass:

| Test | Result |
|---|---|
| Fast direct file, 1080p | 🟢 Good |
| 2 Mbps host, 1080p file | 🟠 Slow, may buffer |
| 2 Mbps host, 480p file | 🟡 OK |
| Dead link | 🔴 Not working · HTTP 404 |
| File host returns a web page | 🔴 Not working · web page, not video |
| HLS master playlist → 6 Mbps variant → segment | 🟢 Good |
| Nothing listening | 🔴 Not working · connection refused |
| Embed page | 🟢 Responding |
| Sorting 6 real check results | Good, Good, OK, torrent, Slow, dead link; equal ratings in the app's order |
| Item keys after sorting | each row keeps its original key, none repeated |
| List that wasn't sorted | app's own keys used |
| List of one source | passed through unchanged |
| Provider that answers at once | result passed through |
| Provider that never answers | cut off with no results at the limit |
| Provider that pauses, then answers in time | result passed through |

`test/RowsTest.java` checks the Movies page rows off the device: running the TMDB client's calls (direct,
waiting, failing), the three rows and their TMDB filters, skipping repeated titles, what happens when TMDB
is unreachable, the banner Play colours and the glide back to the top. All 10 tests pass. The layout itself
was checked by running the app in an Android 11 emulator with made-up film data, at 1000x900 dp and at TV
size (960x540 dp) with remote keys. Compose's own state classes won't run off
the device, so the test swaps in plain stand-ins; run it with the build's fixed app jar and
`-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote`.

`test/MenuTest.java` checks the Media Queue and Continue Watching logic. All 27 tests pass:

| Test | Result |
|---|---|
| Saved menu order with Games | new entries added right after Games |
| Saved order that already has them, empty order, order without Games, order with only one | left alone, left alone, added at the end, missing one added |
| Menu and screen texts | right text in each mode; History keeps its own |
| In-progress filter on 9 sample entries, in the app's own id and key formats | started movies (including one opened for a few seconds), latest episode of a show, anime episode; finished, marked unwatched, live TV, older episode and deleted entries left out |
| Resume-position keys | built the same way as the History screen's progress bars (`movie:ID`, `tv:ID:SEASON:EPISODE`, `anime:ID`) |
| Queue add, per-profile lists, remove by tapping again | correct |
| Queue after a restart | reloaded with title, poster, rating and overview; tabs and line breaks in text don't break the file |
| Route tagging | screen opened from each new entry gets its mode; plain History is untouched |
| Remove and Clear All on the queue screen | change only the queue |

`test/FrameGenTest.java` checks frame generation's timing and device decisions, match frame rate's
display mode choice, 90 and 120 fps blending, playback focus, the fixed interface, the FPS display and the update addresses. All 93 tests pass:

| Test | Result |
|---|---|
| Picking the two real frames around each screen refresh | right frames and position, including before the first and after the last |
| Measuring the frame rate | 24/25/30 fps get in-between frames, 50/60 fps don't; one late frame doesn't change the result |
| Which videos skip it | HDR10, HLG, 4K, 60 fps and protected video skip; 1080p SDR 24 fps, portrait 1080×1920 and unknown formats go through |
| GPU falling behind | turns off at 1 in 5 refreshes missed; not judged on the first second |
| Device check with light timings | fast GPU: full motion; mid-range: light motion; lower: blending only, and Try anyway starts light; driver that only takes the light shaders: light motion; `working (light)` counts as working |
| Device check → dimmed choices | slow GPU or 30 Hz screen: neither; no high-precision shaders or rejected shaders: blending only |
| Defaults | off; player's normal 50 ms hand-over when nothing runs |
| 24 fps on 60 Hz, 30 on 60, 25 on 50, with 120 ms hand-over | next real frame in hand for 100% of refreshes, timing always moving forward |
| Same with the old 50 ms hand-over | only 28% of refreshes |
| FPS display text | working: `60 fps (video 24 fps)`; off; skipped video shows the reason and the video's own rate; dropped frames only when there are some |
| Match frame rate, on a TV with 60/50/24/23.976/59.94/30/25 Hz modes | 23.976 fps → 23.976 Hz, 24 → 24 Hz, 25 → 50 Hz (not 25), 29.97 → 59.94 Hz; 30 and 60 fps stay at 60 Hz |
| Match frame rate, fewer modes | 23.976 fps uses 24 Hz if there's no 23.976 Hz; left alone on a 50/60 Hz-only TV, at an unknown frame rate, or if a fit would need another resolution |
| Frame blending at 90 fps | at 90 Hz, 24/30/50/60 fps get in-between frames, 90/120 fps don't; other modes unchanged; 60 fps video goes through, 90 fps, HDR and 4K don't |
| 90 Hz display mode | 90 Hz at the current resolution (exact 90 Hz preferred over 89.91); none on a 60/120 Hz TV |
| Device check for 90 fps blending | offered on a fast GPU with a 90 Hz mode; dimmed with "no 90 Hz mode" without one; dimmed as too slow when 60 blended frames a second fit but 90 don't |
| Frame blending at 120 fps | 24/30/50/60 fps get in-between frames, 120 fps doesn't; 60 fps video goes through, 120 fps, HDR and 4K don't |
| 120 Hz display mode | 120 Hz at the current resolution, exact 120 preferred over 119.88, 119.88 used when it's the only one; none on a 60/100 Hz TV; a 120 Hz TV has no 90 Hz mode |
| Device check for 120 fps blending | offered on a fast GPU with a 120 Hz mode (90 dimmed there); dimmed as too slow when 120 blended frames a second don't fit but 90 do; dimmed with "no 120 Hz mode" without one |
| Netflix touches | Watch/Play white with black text, other buttons unchanged; C-flix landscape cards 156x88, other sizes unchanged |
| Fixed interface | any saved skin (none, classic, Arctic, a custom one) becomes C-flix; installed skins never loaded or listed |
| Playback focus | on by default; far buffer uses 1 connection only while generating frames with focus on; frame generation thread at display priority (−8) with focus on; source checks run when no video plays |
| Missed refreshes | percentage of the last second's refreshes; shown only while frame generation works |
| Update check | version.json and the APK come from this repository; version.json's Version equals this build's (912), above the official 901 |
| FPS display status | follows the current video only; keeps the skip reason when the player gets its surface back; clears when the player lets go of the surface; off by default |

`test/shader_test.py` runs the shipped shaders on Mesa's software OpenGL ES 2 with test frames
of known motion (write the shaders out first with `test/DumpShaders.java`). All 26 checks pass,
13 for each version:

| Test | Result |
|---|---|
| Whole picture moving (12, −6), (−30, 20), (3.5, 1.25) and (0, 0) px | motion found within 1.5 px for 100% of blocks |
| In-between frame at the halfway point against the true one | 58.9, 58.9, 49.3 dB (frame blending: 12.9, 11.0, 28.6 dB) |
| In-between frame at 30% of the way | 56.8, 58.9, 50.6 dB |
| Still picture | identical to frame blending (no invented motion) |
| Object moving over a still background | 27.0 dB vs 21.5 dB for frame blending |
| Light version: same moving pictures | motion within 1.5 px for 100% of blocks; halfway frames 48.0, 48.5, 47.2 dB; still picture identical to blending |
| Light version: object over a still background | 25.2 dB vs 21.5 dB for frame blending |

`test/Verify.java` type-checks every patched method in the built APK (converted with dex2jar),
a check like the one Android runs when it loads the app. All patched code passes. The only
failures are 5 methods the patches don't touch, which fail the same way in the official APK
(dex2jar loses some type information when it converts them).

The engine, the menu logic, frame generation's timing, match frame rate's and 90/120 fps blending's
mode choice, and the update addresses were tested on a desktop JVM, the shaders on a software GPU, and the patched APK was decompiled and
type-checked. It hasn't been run on a device. The menu entries, the Queue button, the Frame
generation setting, Match frame rate, the 90/120 Hz switch, the C-flix interface and the missing skin rows, the new name, icons and opening animation, the white Watch/Play buttons, smaller cards and red progress bar, the update prompt from this repository and the FPS box haven't been seen on screen yet, and frame
generation's speed on a real TV GPU is unknown. The device check is there to grey out what a TV
can't keep up with, and frame generation turns itself off if the GPU falls behind.

`test/brand_test.py <official resources.arsc>` checks the rename: which strings change, which
addresses stay, and that the string-table rewriter rewrites strings of any length and gives back the
official table byte for byte when nothing changes. All 8 checks pass. The built APK's resources were
also decoded again with apktool (no errors; app name Media-HQ; new video, icons and notification
icon inside).

## Installing

- **Updating from an earlier streamfix build:** install over it. It's signed with the same key, so
  your settings stay.
- **Coming from the official app:**
  1. Uninstall it first. Android won't install a build signed with a different key over it, so
     local settings and history are lost unless synced via Trakt or debrid.
  2. Sideload `CinemaHQ-v9.1-streamfix.apk`.
  3. Official updates won't install over this build either; uninstall again to go back.

Push notifications may stop working because Firebase checks the app signature.

To watch the engine while playing something:

```bash
adb logcat -s CHQ-Parallel CHQ-Health CHQ-Providers CHQ-Menu CHQ-FrameGen
```

`CHQ-Parallel` logs the buffer window size, host connection limits, stalls and retries.
`CHQ-Health` logs each source check, and `CHQ-Providers` logs how long each provider took and
which ones were cut off. `CHQ-Menu` logs problems adding the menu entries or saving the queue.
`CHQ-FrameGen` logs the device check timings, whether each video gets in-between frames, and why
frame generation skipped or stopped, and each display switch Match frame rate or 90/120 fps blending makes. It also logs if
the FPS box can't find the screen to draw on.

## Rebuilding

`build/build.sh <official-release.apk> <keystore> <alias> <password>` rebuilds the APK from
the official one. The script header lists the tools it needs. Keep your keystore private: anyone
holding it can sign builds that install over yours.
