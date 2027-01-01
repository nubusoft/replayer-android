<p align="center">
  <img src="docs/logo.svg" width="96" alt="">
</p>

<h1 align="center">Replayer for Android</h1>

<p align="center">
  Films and series on your <b>TV, tablet and phone</b>, from one native Android app.
</p>

<p align="center">
  <a href="https://github.com/nubusoft/replayer-android/releases">Download</a> ·
  <a href="#getting-started">Getting started</a> ·
  <a href="#features">Features</a> ·
  <a href="#building">Building</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-7.0%2B-6D5DF6" alt="Android 7.0 or later">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-6D5DF6" alt="Kotlin, Jetpack Compose">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0--or--later-6D5DF6" alt="License: GPL-3.0-or-later"></a>
</p>

> [!IMPORTANT]
> Replayer ships **no catalog, addon, provider, key or server address**. A fresh install is empty until you add
> your own. Catalogs belong to third parties unrelated to Replayer: only watch what you have the right to.

Built with the help of AI coding assistants, directed, reviewed and tested by its author on real devices.

## Getting started

You need Android 7.0 or later, and something to watch:

- an **addon** with a catalog, and what plays its files: a debrid account (AllDebrid or TorBox) for Nebula's, a Usenet server for Origin's releases, and
  nothing else for those that an addon of Stremio's protocol gives as an https link; or
- a **server of your own** (SMB, NFS, SFTP, FTPS, FTP or WebDAV). It needs no addon.

1. Download the APK from [Releases](https://github.com/nubusoft/replayer-android/releases) and install it. The same file works
   on TVs, tablets and phones.
2. For an addon, press **Add addon** and choose its kind. On a TV, *Configure from phone* does it all from a QR code, with no typing on the remote.
   - *Nebula* takes the HTTPS address of a Kodi addon's site, or of its ZIP. Replayer only reads the catalog's location from
     it and never installs or runs the addon.
   - *Origin* takes an address and an API key.
   - *Stremio protocol* takes the address of the addon's `manifest.json`, already configured: https only. It is a secret, as it can hold your keys, so it is kept
     encrypted and never shown again. An addon is run by a third party, who sees what you open. Its links are played as they are, never through
     your debrid account; torrents and web pages aren't played.
3. In **Settings → Content providers**, enter your debrid key or your Usenet servers.
4. For a server of your own, open the **Network** tab and add it.
5. Optional: a **TMDB** API key, for title logos, for the details of Origin's and the addons' titles, to find titles that no addon lists, and to put folders of your own servers in the catalog.

The catalog updates as the app opens, if a day has passed since the last time, and, optionally, once a day in the background (Wi-Fi only,
battery not low).

Replayer also looks for new versions of itself on its releases page each time it opens, and installs one only when you press Update.
Settings → About turns that off. The app closes while it installs. On Android 7 to 9 it opens again by itself; later versions don't allow it, so open it
again yourself.

## Features

### Browse
- Home with Continue watching, Popular, Recent and New rows that go on as you move along them, and series with new seasons.
- On a TV, a title you stop on in Continue watching plays behind Home for 30 seconds. It can be turned off.
- Films, Series, My List, Network, Search and Random, with sagas and filters, also by sound: TrueHD Atmos, DD+ Atmos, DTS:X, TrueHD, DTS-HD.
- Title pages with artwork, who made it and who is in it, and logos in the order of languages you choose. A series goes by season and episode, then the files of the one you open.
- With a TMDB key, Search also finds titles that no addon lists, and asks your addons for their files.
- As many addons of Stremio's protocol as you want, in your order: their titles join the rest, and they are asked for the files of what you open.
- Every file of a title with its quality, HDR, size and languages, with filters. Files your device can't play are marked.
- Long press a card (long OK on a remote) to mark it as watched, add it to My List, play a random episode of a series
  or take it out of Continue watching.

- Trakt, if you link it: what you watch, where you left off and My List are the same on all your devices. Development builds only for now.

### Watch
- From a debrid service, or straight from your own Usenet servers over TLS, with backup servers.
- From your own SMB, NFS, SFTP, FTPS, FTP or WebDAV (Nextcloud among others) server: browse its folders and play video and music, with the subtitles beside them.
  Keep your favourite folders at hand, or add folders to the catalog: their films and series are recognised and get their details from TMDB.
- Your favourite combinations of audio and subtitles, in order: say, Japanese titles in Japanese with subtitles, the rest
  dubbed without them. Spanish from Spain and from Latin America are told apart when the file does.
- The file is got ready while you are on its page, so that Play starts sooner. What is kept for that has a limit you choose, from 512 MB to 4 GB.
- Resume where you stopped, next-episode card, and audio and subtitle choices remembered per title.
- Speed 0.25–4×, subtitle delay and style editor, volume boost up to 150 %, and Fit / Zoom / Cinema / Stretch.
- Styled ASS/SSA subtitles with the file's own fonts, positions and effects, or in your own style.
- Remote, touch, headset buttons and Google TV's now-playing card all control the player.
- An info panel with the real stream details: codecs, what was converted and why, audio route, decoder, the speed the
  file needs and the one you get.

### Picture and sound
- HDR and Dolby Vision. Profile 7 files are converted to 8.1 on devices that only decode 8.1, and play in HDR10 where
  there is no Dolby Vision.
- On ExoPlayer, Dolby, Atmos and DTS go untouched to a TV or receiver that supports them, and are decoded otherwise.
- Where only stereo gets through decoded, as by an optical cable, ExoPlayer sends surround as Dolby Digital Plus or Dolby Digital 5.1.
- For a TV's own speakers, headphones or a phone, Replayer mixes surround down to stereo itself, at full level, so that voices aren't left quiet.
- If a device's own audio decoder gives no sound, Replayer switches to its own (FFmpeg). You can also force it, for everything or for one title.
- On TVs, the screen can match the video. Both options are off by default, and the screen goes black for 1–2 s at each
  switch:
  - Refresh rate, so 24 fps films don't judder.
  - Resolution, so videos of 1080p or less go out at 1080p and your TV upscales them.
- Two engines, which back each other up if a file won't start:

| | ExoPlayer (default) | MPV (experimental) |
|---|---|---|
| Android | 7.0 or later | 8.0 or later |
| HDR and Dolby Vision | Yes | No: these files always play on ExoPlayer |
| Dolby and DTS sent untouched | Yes | No: always decoded |
| 4K at 60 fps | If the device decodes it | Can stutter: it draws every frame on the GPU |
| Best for | Everyday use | Formats the device can't decode itself |

### Every screen
- A side rail on TVs and tablets, a bottom bar on phones.
- A first setup of a few pages for the look, the addons and what is got ready ahead. It can be skipped, and Settings → About opens it again.
- On a TV, every setting can be changed from your phone.
- The size of the text, the sound that plays as the app opens on a TV (or none), and whether the interface is a TV's or a touch one.
- A Check button for every service, so a wrong key shows when you enter it and not when a film fails.
- Ten themes, from OLED black to light or a green terminal. Some also move the menu or change the size of the posters. Export one, change it on
  a computer and import it back: they are standard [design token files](docs/themes.md).
- Spanish and English, with a per-app language setting on Android 13 or later.

## Privacy and security

- HTTPS for every service, and TLS for Usenet. Plain HTTP is allowed only for the video stream itself, because some hosts serve it that way.
- Your own servers are reached by the protocol you choose. SFTP, FTPS and WebDAV are encrypted, and Replayer asks before it trusts a server whose identity it
  can't check. SMB is encrypted where the server requires it. NFS and FTP aren't, and the app says so of FTP.
- Keys are sealed with the Android Keystore and never logged.
- The phone configuration page runs over HTTPS with a one-time key carried in the QR code. Its passwords are write-only.
- Trakt hears nothing until you link it. Then it is told which film or episode you watch, how far you got and what you mark or list; never a file, an address or a source.
  Replayer uses Trakt but is not endorsed or certified by Trakt.
- Nebula's catalog updates are signed, verified and applied only when complete.
- Data moves here only from the previous Replayer (`com.replayer.app`, from its version 1.0.1 on), and only if it is signed with the same key. Its keys are sealed again before they are written.
- An app update is installed only if it matches the SHA-256 published with it, and Android checks its signature.

## Building

Requirements: JDK 21 and the Android SDK (`local.properties` points at it; that file is git-ignored). The Rust JNI
libraries (`native/dovi`, Dolby Vision; `native/mpvstream`, MPV's stream protocol) and the C ones (`native/nfs` and
`native/smb`, which download the source of libnfs and libsmb2 once and check its SHA-256) are built from source on every build, so you also need the NDK the build pins
(`ndkVersion` in `app/build.gradle.kts`, via `sdkmanager "ndk;<version>"`), Rust (`rustup`), the targets
`rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android`, and
`cargo install cargo-ndk --locked`.

The FFmpeg that goes with MPV is built once per checkout, with Docker (about 5 GB and half an hour), and checked against `native/ffmpeg/SHA256SUMS`.
Without it the APK isn't built:

```sh
native/ffmpeg/build.sh
```

```sh
./gradlew :app:assembleDebug                      # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest :app:lintDebug   # unit tests (JVM, offline) and lint
```

A release build is signed with the keystore given by the Gradle properties `TRVL_KEYSTORE`, `TRVL_KEYSTORE_PASSWORD`
and `TRVL_KEY_ALIAS`. Without them the release stays unsigned.
`-Preplayer.perf=true` builds a release-speed APK signed with the debug key, for testing on your own devices only.

Debug and perf builds are another app, **Replayer dev** (`com.nubusoft.replayer.dev`), with its own data: they sit beside a released
Replayer (`com.nubusoft.replayer`) and never touch what it has stored. The icon and TV banner of both carry a band that says DEV (`app/src/dev/`).

The Baseline Profile (`:baselineprofile`) is generated on a TV and a phone (Android 13+, emulators will do) in one run, with the
catalog already synced in Replayer dev on both:

```sh
ANDROID_SERIAL=<tv>,<phone> ./gradlew :app:generateBaselineProfile -Preplayer.perf=true
```

## How it works

```
app/src/main/java/com/nubusoft/replayer/
  net/       the only HTTP code path: https only, size caps, timeouts
  nebula/    Nebula catalog: boot config, signed manifests, encrypted boxes, SQLite, sync, resolver
  origin/    Origin catalog: a Newznab-style API
  addon/     addons of Stremio's protocol: their list, titles and files
  catalog/   the one catalog the screens see, from all of them
  debrid/    debrid services: link unlocking
  usenet/    Usenet playback: NNTP over TLS, NZB, yEnc
  network/   the user's own servers: SMB, NFS, SFTP, FTPS, FTP, WebDAV
  data/      library (resume points, watched, My List), preferences, TMDB images and logos, app updates
  player/    ExoPlayer and MPV engines, controls, audio route, info panel
  trakt/     linking Trakt, telling it what plays, and the two-way sync
  handover/  the move from the previous Replayer
  remote/    phone configuration page (HTTPS, QR)
  ui/        screens and the design system
  work/      daily background catalog sync (WorkManager)
```

- **Catalog sync** (Nebula): manifests must carry a valid Ed25519 signature; data is AES-CTR plus HMAC, and every object is
  checked against its hash. Each sync builds a new database file and swaps it in with an atomic rename, so the live
  catalog is never written and an interrupted sync leaves the previous one intact.
- **Playback**: both engines read through an in-process Media3 data source with parallel range requests; no local proxy
  and no open port. Usenet files go through one more source of the same kind. Expired links are re-resolved silently, at most twice, at the same position. MPV gets there through
  a `replayer://` stream protocol registered with libmpv by `native/mpvstream`.

Both apps follow one shared standard. Rule numbers in the code and docs, such as `B642` or `F61`, are in [replayer-standard](https://github.com/nubusoft/replayer-standard), at the version the `STANDARD` file names.

Further design notes: [docs/ui.md](docs/ui.md) (UI standard: navigation, layout, focus, player),
[docs/usenet.md](docs/usenet.md), [docs/preloading.md](docs/preloading.md) (what is got ready and kept), [docs/remote-config.md](docs/remote-config.md),
[docs/themes.md](docs/themes.md) (theme files),
[docs/dolby-vision.md](docs/dolby-vision.md), [docs/release.md](docs/release.md) (testing and releasing) and [docs/differences.md](docs/differences.md) (what Android doesn't allow, and what no device has proven yet).

## License

Copyright the Replayer authors.

Replayer is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as
published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version
(SPDX: `GPL-3.0-or-later`). See [LICENSE](LICENSE).

The APK bundles third-party libraries under their own licences; the full list, with authors, sources and the text of each licence, is in the
app under Settings → About (`ui/Notices.kt`, `app/src/main/assets/licences`).

<details>
<summary>Native libraries and their licences</summary>

- MPV engine: [libmpv-android](https://github.com/jarnedemeulemeester/libmpv-android) (mpv, libass, libplacebo and others), GPL-3.0-or-later, with
  Replayer's own build of [FFmpeg](https://ffmpeg.org) 9.0.3 (GPL parts included): `native/ffmpeg`.
- Styled subtitles on ExoPlayer: [libass-android](https://github.com/peerless2012/libass-android) 0.5.1 (MIT), whose
  `libass.so` bundles [libass](https://github.com/libass/libass) (ISC), [FreeType](https://freetype.org) (FreeType
  License; "Portions of this software are copyright © The FreeType Project (www.freetype.org). All rights reserved."),
  [HarfBuzz](https://github.com/harfbuzz/harfbuzz) (MIT), [Fontconfig](https://www.freedesktop.org/wiki/Software/fontconfig/)
  and [Expat](https://libexpat.github.io) (MIT), [libunibreak](https://github.com/adah1972/libunibreak) (zlib) and
  [GNU FriBidi](https://github.com/fribidi/fribidi) (LGPL-2.1-or-later, statically linked into that `libass.so`; its
  source and the scripts to rebuild and replace the library are at
  [libass-cmake](https://github.com/peerless2012/libass-cmake)). libc++ (Apache-2.0 with LLVM exception).
- Dolby Vision conversion: `native/dovi`, built from source, wraps [libdovi](https://github.com/quietvoid/dovi_tool)
  (`dolby_vision`, MIT); its Rust dependencies (`native/dovi/Cargo.lock`) are MIT and/or Apache-2.0 (memchr also
  Unlicense, tinyvec also Zlib).
- MPV stream protocol: `native/mpvstream`, built from source; its only runtime dependency is `jni-sys` (MIT/Apache-2.0).
- NFS: [libnfs](https://github.com/sahlberg/libnfs/tree/libnfs-8.1.0) 8.1.0 (LGPL-2.1-or-later; its protocol files
  BSD-2-Clause), unmodified and in a `libnfs.so` of its own, which another build of it can replace; `native/nfs` has how it is
  built and Replayer's wrapper.
- SMB: [libsmb2](https://github.com/sahlberg/libsmb2/tree/libsmb2-7.0.0) 7.0.0 (LGPL-2.1-or-later; it has the RSA Data Security,
  Inc. MD4 Message-Digest Algorithm), unmodified and in a `libsmb2.so` of its own in the same way; `native/smb`.
- DTS decoding: Jellyfin's Media3 FFmpeg decoder, GPL-3.0.

</details>
