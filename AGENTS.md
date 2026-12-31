# Replayer (Android: phones, tablets, Google TV)

Kotlin + Jetpack Compose (Media3 comes with the player). Package `com.nubusoft.replayer`, shown as **Replayer**. One APK for
TV and phone, adaptive UI. Everything is native: no WebView.
**License: GPL-3.0-or-later** (`LICENSE`), required by the MPV engine's libmpv build (FFmpeg with GPL parts). Every
bundled library, also one inside another, is listed with its authors, licence and source in `ui/Notices.kt` (Settings → About), its licence's
text in `assets/licences`: a new dependency is added there too, and a new version looked at again. Code from other apps is never copied.

## Toolchain
- macOS host: Android SDK at `~/Library/Android/sdk` (`local.properties`, git-ignored), JDK 21.
- Versions in `gradle/libs.versions.toml`: latest stable (no alpha/beta/rc) that is **at least two weeks old**,
  checked against the registries, with the check date in the file's header. Lint's "newer version available"
  warnings for releases younger than that are expected.
- Debug builds only on devices unless asked for release.
- **Minimum Android 7.0 (API 24)**, for old TV boxes. Guard newer APIs with `SDK_INT` (lint's NewApi must stay clean);
  `java.time`/`java.nio.file` come from core library desugaring. libmpv needs API 26 (manifest `overrideLibrary`), so
  nothing may touch MPV unless `mpvAvailable`: Settings and the phone page hide the engine choice, there is no
  fallback engine, and a video the device can't decode ends in an error instead of sound without picture.
- Trust anchors: the system's plus Let's Encrypt's ISRG Root X1 (`res/raw/isrg_root_x1.pem`, SHA-256 `96:BC:EC:06…08:C6`),
  which Android only trusts from 7.1.1. TLS verification is never relaxed for old devices.
- C only for NFS and SMB: `native/nfs` with libnfs 8.1.0, as no maintained Java or Rust library speaks NFS, and `native/smb` with libsmb2 7.0.0,
  chosen for both apps after measuring. Each is LGPL-2.1, unpatched and an `.so` of its own so that it can be replaced, beside the
  wrapper (`libreplayer_nfs.so`, `libreplayer_smb.so`). The `ndkNfs` and `ndkSmb` tasks fetch the sources, pinned by commit and SHA-256 in
  `app/build.gradle.kts`, and run `ndk-build`. Neither library is for several threads: only `client.c` calls it, with its lock. The tests with a
  real server (replayer-standard's `testservers`) run on the Mac: `REPLAYER_NFS_TEST=<host>:<NFS port>:<mount port> native/nfs/mac.sh` and
  `REPLAYER_SMB_TEST=<host>:<port> native/smb/mac.sh`. What a server does wrong (silent, without end, folders too large) is
  LiveFaultsTest, whose comment says how.
- Rust only if a core piece genuinely needs it. So far two: `native/dovi`, the JNI binding to libdovi (crate
  `dolby_vision`, MIT) for Dolby Vision profile 7 → 8.1 (`docs/dolby-vision.md`), and `native/mpvstream`, MPV's
  `replayer://` stream protocol (Player section). Gradle builds both from source on every
  build (`cargoNdk`/`cargoNdkMpvStream` tasks, `cargo ndk … --locked`, Cargo.lock committed, skipped when unchanged),
  so building the app needs: the NDK pinned by `ndkVersion` in `app/build.gradle.kts`, `cargo`/`rustup`, the targets `aarch64-linux-android`,
  `armv7-linux-androideabi`, `x86_64-linux-android`, and `cargo-ndk`. No prebuilt `.so` is committed. 32-bit x86 has
  neither library: there the conversion is off and MPV can't start.
- MPV's FFmpeg is Replayer's own build, outside git: once per checkout run `native/ffmpeg/build.sh` (Docker, about half an hour) or copy
  `native/ffmpeg/out` from another checkout. Without it the APK doesn't build.

## Commands
- Build: `./gradlew :app:assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`
- Check: `./gradlew :app:testDebugUnitTest :app:lintDebug`
- Performance build for your own devices: `./gradlew :app:assembleRelease -Preplayer.perf=true` → `app/build/outputs/apk/release/app-release.apk`.
  Release speed (R8, not debuggable, Baseline Profile) but signed with the debug key and carrying the debug build's test values
  from `local.properties`, so `adb install -r` over a debug build keeps the data and playback works. Never distribute it;
  without `-Preplayer.perf=true` the release build stays unsigned and unconfigured.
- Baseline Profile: `ANDROID_SERIAL=<TV emulator>,<phone emulator> ./gradlew :app:generateBaselineProfile -Preplayer.perf=true`
  (about 40 min; both in one run, as it writes only what that run walked: a TV's code runs on no phone). The
  `:baselineprofile` module's `BaselineProfileGenerator` runs on the connected device (Android 13+ emulator or
  phone, catalog already synced, so launch the app once first) against a non-debuggable `nonMinifiedRelease`
  build used only by the generator, and writes `app/src/release/generated/baselineProfiles/` (committed). The nav
  bar is icon-only, so on a phone the generator taps tabs by screen fraction, and on a TV it counts presses of the remote:
  re-check them if the layout changes. Packages
  `androidx.profileinstaller`, so release builds compile the profile on install. Never install those builds on a device in use.
  When it ends it uninstalls Replayer dev from both, data and all.
- Tests are JVM unit tests, offline (Robolectric fetches its Android image from Maven once). `ScreensTest` draws the real screens: `docs/ui.md` (Design system). The catalog tests run on real SQLite (`sqlite-bundled-jvm` ships host natives).

## Layout (`app/src/main/java/com/nubusoft/replayer/`)
- `net/Http.kt`: **the only HTTP code path** (`httpRequest`/`httpGet`): https only, size caps, timeouts, cancellation by
  thread interrupt, no CR/LF in headers. A request that carries a key says so (`keyed`): it is only
  redirected within its host. Plain http only with `allowHttp`, which only the video player sets.
- `nebula/`: the Nebula catalog. `Boot` (where it lives), `NbxCrypto` (signatures and boxes), `CatalogArchive`
  (safe tar reader), `Transport`/`HttpsTransport`, `Fetcher` (mirrors, cache), `CatalogDb` (SQLite), `NebulaSync`,
  `NebulaResolver` (`nebula://` → playable URL).
- `origin/`: the optional Origin catalog (Newznab-style API, the user's own address and key). `catalog/Combined.kt`:
  `CatalogRepository`, the one catalog the UI sees, merging Nebula (`NebulaReader`), Origin and the addons by type and TMDB id.
- `addon/`: the addons of Stremio's protocol (standard F160 to F172, B940 to B961): `docs/ui.md` (Addons). An addon's address and links can hold keys: never in a log or an error, never
  to a debrid service, and nothing of a file that it says isn't ready is opened before Play (B812).
- `themes/`: themes as design token files (DTCG 2025.10), exported and imported: `docs/themes.md`. The names in the file are never renamed.
- `handover/`: takes over the data of the previous Replayer, `com.replayer.app` (standard F144 to F150): `docs/release.md` (Moving from the previous Replayer).
- `usenet/`: plays plain videos straight from the user's Usenet servers (NNTP over TLS, NZB, yEnc). Rules, limits and
  memory budget of both: `docs/usenet.md`. Their `local.properties` seeds reach debug and perf builds.
- `network/`: the user's own servers (Network tab and folders in the catalog, standard F130 to F142). `ServerFiles` is all that the rest of the app knows of a protocol, and
  `Protocol` the registry: one file each (`Ftp.kt` and `Ftps.kt` share `FtpFiles`; `Nfs.kt` and `Smb.kt`, `NativeFiles.kt`). `Connections` shares and closes them, `AheadRead` reads ahead in pieces,
  `NetworkDataSource` reads from them for both engines. No host, user, password or path in a log or an error.

## Nebula catalog (NBX)
The app reads a catalog that the person configures. **Nothing is built in**: no catalog location, provider, key or address ships in the
app, and a fresh install shows "no catalog yet" until the person imports a configuration from Settings or the phone page
(`ConfigImporter`, one code path for both). Requests identify as Replayer. The saved configuration is used for startup, manual and
background syncs. The format, its checks (signature, fingerprint, sizes) and the steps of a sync are in `nebula/` and its tests, which
are the reference: read them before changing anything there.

Rules:
- **The live database is never written.** Each sync builds `nebula.sqlite.tmp` (fresh, or a copy for an incremental
  update) and swaps it in with an atomic rename; journal/fsync are off only on that scratch file.
- **Archive (first big sync, ≥5 objects):** GitLab's `.tar.gz` is streamed to disk and only regular entries named
  exactly `<top>/o/<[A-Za-z0-9_-]{1,128}>` are written: a check of the beginning alone would allow path traversal.
- Size caps on every download and on inflated boxes; https only; table/column names from the catalog pass `quote()`.
- The User-Agent is Replayer's own.
- Errors are `NebulaException(NebulaError)`; the UI maps each `NebulaError` to a localised message.

### Background sync
`work/CatalogWork`: WorkManager periodic job `catalog-sync` (24 h, unique, KEEP, so re-asserting it at every start is
idempotent; Wi-Fi/unmetered + battery not low, charging not required). Setting: Settings → Addons → background
update (`UserPrefs.backgroundSync`, default on; off cancels the job). The worker runs the app's own
`CatalogStore.refresh()`, which returns the sync already running if there is one, so the app opening and the worker
never run two syncs; it first waits for the launch-time `ReplayerApp.startup`. With Nebula switched off it asks nothing: its catalog stays
on disk, shows at once when switched on again and is then synced. Failure or a thrown error means
`Result.retry()` (WorkManager backoff); nothing is logged beyond the phase timings. The live database is only ever
replaced by atomic rename, so a killed worker leaves the previous catalog.

### TV home screen
`work/HomeRows.kt` publishes Continue watching (system row) and recommendations (Replayer's row) through `TvContract`
(Android 8+, TVs only) when the activity stops and after a background sync. Google TV's home hides both; rules and
limits: `docs/ui.md` (TV home screen). `MainActivity` is `singleTop` so a card reaches the open app; its intent is
untrusted input (`HomeRows.requested`).

## Updates (`data/AppUpdate.kt`, `ui/UpdateDialog.kt`)
Asks github.com/nubusoft/replayer-android, or the repository in `update_source` (B810), for the latest release each time the app comes to the front (`UserPrefs.updateCheck`,
default on; also Settings → About → Check now). A newer version is offered in a dialog, never over the player; "Not now"
silences that version. Update streams the APK into a `PackageInstaller` session and commits only if its size and the
SHA-256 in the release's `SHA256SUMS` match; Android enforces the signature, so it is off in debug and perf builds (`BuildConfig.SELF_UPDATE`). Installing closes
the app: it opens again by itself on Android 7 to 9 (`Reopener`), and from 10 the dialog says to open it by hand.
**Every release must keep the tag `vX.Y.Z` and the asset `replayer-X.Y.Z.apk`**, or installed apps won't see it; the app's source and the list of its parts' sources beside
it (docs/release.md) don't disturb them. Notes are shown
as plain text up to `**Instalación**`.

## Unexpected closings (`data/CrashLog.kt`, `ui/ClosingDialog.kt`)
The next time Replayer opens after closing by itself, a dialog says why, once, with a Copy button; before the update dialog,
never over the player. Sources: Android's record (`ApplicationExitInfo`, 11+, outlives an update; a native crash's
tombstone is read by `NativeCrash`) and the app's own note of each uncaught error. Closings by the user and in the
background don't count. On the device only. Everything passes `redact` (no addresses or keys), and network and file errors keep no message.
Release builds are not obfuscated, so the details read as they are.

## Nebula resolver
`nebula://<id>` → `GET <base>/api/v1/public/resolve/<id>` (no system proxy) → `{url, filename}` or `{error|status}`.
The address and the optional HMAC secret come from the Nebula provider the user adds, **empty by default**. The identity
(User-Agent, client and version headers) is Replayer's own, worked out from the running version (`Playback.resolverConfig`), never
stored or editable. Never hardcode another client's identity, or a secret.
- Signature when a secret is set: `X-Nebula-Ts` (epoch seconds), `X-Nebula-Sig` = hex(HMAC-SHA256(secret, "<ts>:<id>")).
- The id must be `[A-Za-z0-9._~-]` (it goes into the path). Errors: `ResolveError` (404 not available, 429 rate
  limited, 401/403 rejected…) plus the server's own message for the UI.
- The resolved URL may be http: only the player accepts it.
- Settings → Addons is one list and one "Add addon" form, which asks the kind first (Nebula: address; Origin: address and key;
  Stremio's protocol: the address of its manifest). Neither the resolver's address nor its secret has a field of its own.

## Player
- Starts from Replayer for LG's player (PlayScreen, controls, info panel, tracks, subtitle style, resume points), with an
  in-process Media3 `DataSource` (parallel Range requests, RAM window), another over NNTP for Usenet releases and another over the user's own servers. No local proxy, no open port.
- Plain http allowed for video only. Android cannot allow cleartext per unknown host, so the platform allows it
  app-wide and `net/Http.kt` refuses it everywhere except the player.
- HDR/Dolby Vision always plays on ExoPlayer whatever engine is chosen (MPV tone-maps): catalog `Source.hdr` first,
  else MPV's decoded `video-params/gamma` (`pq`/`hlg`) hands over; MPV stays the start-failure fallback. Rule in
  `player/EngineChoice.kt`, details in `docs/ui.md`.
- **Got ready before Play** (`data/Preparer.kt`, `player/Ahead.kt`, `data/KeptStore.kt`, `player/KeptDataSource.kt`): the link or NZB, the
  header and 15 s from where it starts, on disk, only where the user rests inside a title. Rules: `docs/preloading.md`.
- Read-ahead (`player/ReadAhead.kt`): the 96 MB range window plus the engine's own buffer (~138 MB on ExoPlayer) only fit where
  Android allows the app 448 MB or more; below that both scale with the heap and stay under half of it (a 192 MB heap
  ran out 15 s into a film). A chunk that finds no memory is a read error, never a crash.
- Expired link (403/404/410/429/5xx from the CDN): up to 2 silent re-resolves at the same position, then an error
  with Retry.
- Extras: speed 0.25–4×, subtitle delay ±30 s, picture Fit/Zoom/Cinema/Stretch (`player/VideoFit.kt`, one mode list
  for both engines), volume boost 100/125/150 % (decoded audio only; Android's LoudnessEnhancer on both
  engines, on MPV over an audio session the app makes; `player/VolumeBoost.kt`, rule in `docs/ui.md`).
- Styled ASS/SSA on ExoPlayer: libass inside Media3 (`player/StyledSubtitles.kt`, peerless2012's `ass-media`, MIT;
  bundles an LGPL FriBidi inside its own `libass.so`, see README); on MPV, mpv's own libass. One setting for both,
  `assFileStyle` (default on: the file's styling; off: the user's style). Rules and mapping: `docs/ui.md` (Player).
- MediaSession (`player/PlayerSession.kt`, media3-session): published while the player is on screen, around whichever
  engine's `Player` is active (recreated on engine fallback). No service, nothing plays in the background.
- Dolby Vision profile 7 (`player/DolbyVision*.kt`, `Dovi.kt`, `docs/dolby-vision.md`): untouched where decoder and
  display take it, else 8.1, else its HDR10 base. An extractor wrapper, so ExoPlayer only; MPV is unaffected. Setting `UserPrefs.dolbyVisionConvert`.
- **MKVs cut short** (`player/MissingIndex.kt`): their index would be past the end of the file, and Media3 plays nothing before reading it. Another wrapper:
  it goes without and finds each place by the clusters' own times. For the player, the preview, the header reader and getting ready; MPV does so itself.
  It also tells that a file is cut short (F125, `FileFacts.cut`), an MP4 too, and playing one to where it stops is an error of its own (`PlaybackEngine.cutShort`), never the
  film's end; what MPV ends early is asked of the file's header (`isCut`).
- Screen refresh rate ("24p", `player/FrameRate.kt`, `FrameRateProbe.kt`): TV-only setting `UserPrefs.matchFrameRate`,
  off by default; switches with `preferredDisplayModeId` before any engine exists and restores when the player closes.
  Rules: `docs/ui.md` (Player). Media3 doesn't report MKV's frame rate, so the probe reads DefaultDuration itself.
- Audio decoding (`UserPrefs.audioDecoding`, ExoPlayer only): `auto` (Dolby, Atmos and DTS go untouched where the output takes them, the
  rest decoded), `device` or `software`. MPV always decodes. Rules: `docs/ui.md`.
- Design system: Replayer for LG's, copied into `ui/`. All UI rules (navigation, layout, fade bars, prefetch, focus): `docs/ui.md`.
- Audio route (`player/DeviceAudio.kt`): every decision is asked of the hardware it runs on (its direct
  support, `AudioTrack.isDirectPlaybackSupported`), never assumed per device. `player/DeviceAnswers.kt` holds what it last said of
  sound, screen and Dolby Vision (standard B640): asked when the app opens and when the system says the output changed, never before a
  film, so Media3's sink is given `KnownOutputProvider` instead of its own, which asks each time. A
  surround track the device can't bitstream is decoded: by Android, or in the app by FFmpeg (Jellyfin's prebuilt
  `media3-ffmpeg-decoder`) for DTS. Among same-language tracks a bitstreamable one is preferred (E-AC-3 JOC first).
  A device decoder that gives only silence is replaced by FFmpeg (`player/AudioDecoding.kt`, rules in `docs/ui.md`).
- **Diagnose formats from the stream, never from an error message.** Playback logs every track's Format
  (`adb logcat -s replayer.tracks`) and the first bytes of each encoded frame reaching the output (`replayer.audio`); the
  info panel shows the same. Read those before naming a codec. A released app's log
  never holds a title, file or track name, search, address or key (standard F5): `BuildConfig.DEBUG` guards names,
  `player/PlainLog.kt` strips Media3's errors and `proguard-rules.pro` ass-media's log. MKV reports every DTS flavour as `audio/vnd.dts`: only
  the frame header tells core (`7ffe8001`) from DTS-HD (an ExSS `64582025` after the core). A "burst too large" error, for one, comes from
  full-rate DTS core too.
- Info panel: label/value table in the app's language (Video, Audio, File and network, Device); shows the host only,
  never the full URL (debrid URLs may carry tokens).
- **Two engines**: ExoPlayer is the default, MPV is labelled experimental. Setting
  `UserPrefs.playerEngine` (Settings → Playback and the phone page). Boundary: `player/Engine.kt`. Both engines are a
  Media3 `Player` (MPV through `MpvPlayer`, a `SimpleBasePlayer` over libmpv), so controls, next-episode card and the
  MediaSession only see `Player`; `PlaybackEngine` adds what differs (load a link, failure kinds, video view,
  info panel). A start failure that isn't the link (`fallbackEngine`) retries once on the other engine.
  A switch (that, or an HDR handover) rebuilds `EnginePlayer`: anything the viewer sets while playing must live in
  `ViewerState`, the library or the preferences, or it is lost.
- MPV (`dev.jdtech.mpv:libmpv`, mpv + FFmpeg + libass): reads through the **same** parallel-range `DataSource` as
  ExoPlayer (`videoHttpFactory`), not FFmpeg's HTTP. `native/mpvstream` (Rust JNI shim) registers a `replayer://`
  protocol with libmpv's `mpv_stream_cb_add_ro` (looked up by dlsym in the AAR's `libmpv.so`), whose
  open/read/seek/size/close/cancel callbacks call `player/MpvStream.kt`; mpv opens `replayer://<n>`, an opaque number,
  so the URL never reaches mpv. The `mpv_handle*` is the first word of `MPVLib.nativeInstance` (private, read by
  reflection; verified by disassembly for libmpv-android 1.1.0 on every ABI: **re-check when bumping it**). No
  protocol → MpvPlayer fails to start (fail closed). Threads: mpv's demuxer thread blocks in read; cancel (stop, new
  file) closes the source under it, and connecting runs on its own thread so cancel and `MpvStream.release` (called
  before `mpv.destroy()`, which blocks the main thread until mpv's threads end) never wait for a slow server; native threads are attached on first use and detached at exit. A seek reopens
  lazily at the new offset. **Never call mpv from the main thread** (creation aside): every call waits for its core, which can hang in a device's
  decoder; writes, surface and destroy go through `player/MpvCore.kt`, which also notices a core that stopped answering. mpv's RAM cache: 64 MB ahead, 32 MB behind (less on small heaps, below). No scripts, config files or youtube-dl hook.
  libmpv-android copies mpv's own log to logcat (errors only in a release: it holds titles); it can't
  carry the URL, which mpv never has. Every open/read failure is reported as a network error, so the re-resolve
  rule applies (a failed read is flagged; a stream ending more than 30 s before its duration also counts).
  Audio is always decoded: with `audio-spdif` this libmpv (1.1.0, mpv 0.42) shows one frame and waits for audio for
  ever, whatever the codec or options; try again when bumping it. No Dolby Vision or HDR passthrough on MPV (`vo=gpu` tone-maps).
- On MPV only ASS/SSA and picture subtitles are drawn by mpv itself, ASS/SSA through libass (`mpvSubtitleProperties`); plain ones are drawn by the app from
  the same `SubtitleStyle`, as on ExoPlayer; the rule is in `docs/ui.md` → Player.
- Language: ES/EN, automatic, overridable in Settings through Android's per-app language (13+). TMDB and the resolver are asked in the app's
  (`askedLanguage`: `es-ES` or `en-US`), never the device's.
- Images: Coil with OkHttp, kept on disk by `KeptStore` (`data/Pictures.kt`, `docs/preloading.md`), only for TMDB CDN URLs built by `TmdbImages`; WebDAV uses OkHttp too (`network/WebDav.kt`: the platform's client has no PROPFIND); everything else uses `net/Http.kt`.

## Security (same as Replayer for LG)
- Secrets (debrid keys, TMDB key, resolver address and secret, Origin key, addons' addresses, Usenet and network servers with their passwords, kept file links and addons' lists of files) sealed with an Android Keystore AES-GCM key; never logged.
- Test values in `local.properties` (`trvl.*`) reach debug and perf builds, all of them, and a release none (`testValues` in `app/build.gradle.kts`), through BuildConfig. Each is sealed
  into the Keystore once on first launch, the same path as a key typed in Settings, so Settings shows what is used and
  Remove sticks. Never a read-time fallback. Those APKs carry the keys in plain text: never share them.
  `trvl.catalog.zip` (the Kodi addon's site or ZIP URL) works the same way: imported once on first launch when no catalog is set.
- Configure from phone over HTTPS (self-signed cert made in memory per opening, one-time key in the QR's `#fragment`),
  passwords write-only. Rules: `docs/remote-config.md`.
  **Every Settings field must also be settable from the phone page** (`remote/`): a TV never needs the remote's
  keyboard. A new setting is added to both. The API validates the whole request before saving any of it.
- Untrusted input: https only, size caps, validated before use.

## Working agreement for this project
**This app and Replayer for webOS (replayer-webos) stay in step and neither leads**: a behaviour, text or saved format they share changes in the
shared standard first, then in both.

**Ask the maintainer, every time, when something would look or behave differently on a TV, a phone or a tablet**, or exist on only some of them.
Don't assume that what suits the TV suits the others, nor leave them out in silence.

What no device has proven yet is in `docs/differences.md`.
