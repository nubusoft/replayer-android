# Building, testing and releasing

What a build needs and its commands are in the [README](../README.md#building). What no device has proven yet, and which devices the app was tried
on, is in [differences.md](differences.md).

## MPV's FFmpeg

`native/ffmpeg` builds the FFmpeg that libmpv uses: with the filters that measure the sound and mix it down, a patch for SRT, and the Dolby Digital
and Dolby Digital Plus encoders that ExoPlayer's sound uses too (`player/SurroundConverter.kt`). Its output is outside git: run
`native/ffmpeg/build.sh` once per checkout (Docker, about half an hour on an ARM Mac) or copy `native/ffmpeg/out` from another one. The APK isn't built
with any other files (`SHA256SUMS`). With a new version of libmpv-android, check that the major versions of its FFmpeg's libraries are still the same.

## Testing

- `./gradlew :app:testDebugUnitTest :app:lintDebug` runs on the computer alone. Tests that need a server or a file from outside skip themselves
  without it; the comment on top of each says how to run it.
- Debug and perf builds are **Replayer dev**, beside a released Replayer and with data of its own.
- **Logs:** `adb logcat -s replayer.tracks replayer.dv replayer.display replayer.http replayer.sync replayer.handover`.
- **The catalog:** on a debug build, copy `files/nebula.sqlite` with `adb exec-out run-as com.nubusoft.replayer.dev cat …` and query it with `sqlite3`.
- **An emulator's picture** says little of a real device: its hardware decoding may be broken, and it usually has a 60 Hz mode alone.
- **An emulator's clock** goes back to an old date when it starts from a snapshot, and TLS then fails with "Chain validation failed". Start it cold, or run
  `adb shell cmd network_time_update_service force_refresh`. Never work around it by relaxing TLS.
- **Android 7 as a TV:** Google has no ARM image of Android TV older than 12. Create a device from
  `system-images;android-24;google_apis;arm64-v8a` (1920x1080, 320 dpi), start it with `-writable-system`, then `adb root`, `adb remount`, and push an XML
  to `/system/etc/permissions/` that declares the features `android.hardware.type.television` and `android.software.leanback`; restart the framework
  (`adb shell "stop; start"`). It starts in touch mode: the first key only leaves it.

## Releasing

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, and write the version in `CHANGELOG.md`.
2. The whole check passes: `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`, signed with the `TRVL_KEYSTORE*` properties (README).
   Android refuses an update signed with another key.
   Every build stops if a file of its APK holds a path of a person's home folder (`checkPaths` in `app/build.gradle.kts`).
3. `tools/release-sources.sh <empty folder>` downloads anew every source that `SOURCES.tsv` points to and checks each one's SHA-256. **Before a major
   release (X.0.0) it is required**; it is one command, so run it on any. The release isn't published while a line fails (The source, below).
4. The tag is `vX.Y.Z` and the APK's asset `replayer-X.Y.Z.apk`: installed apps look for exactly those. The release's notes are in both languages: after a line that is
   exactly `<!-- es -->` the Spanish ones, and after `<!-- en -->` the English ones. Apps show the part of their language as plain text, up to its
   `**Instalación**` or `**Installation**` (standard B816). Version 1.0.0 shows all of it up to the first `**Instalación**`: so Spanish goes first.
5. A release is four files: the APK, Replayer's own source, `SOURCES.tsv` and `SHA256SUMS`. Without the source, as below, it isn't published.
6. It is published on the project's Forgejo, below. The addresses are in `data/Releases.kt` and go into every APK: apps already installed go on asking
   there, but where a person has put another repository (standard B810), which trvl's address doesn't follow.

### Before publishing: the checks on an emulator

`tools/ui-run.py <serial> <steps file> <empty folder>` (with `adb` in the `PATH`) runs each of these on an Android TV emulator, with nobody in the loop.
Both take what is public and leave the emulator changed, so never on a device in use. An app can't see a draft: before publishing, put the draft's
files in a release of a public repository of your own, whose address goes in Settings → About → Releases repository of the older Replayer. trvl's address
doesn't follow that setting: its check always takes trvl's public release.

- `tools/checks/update.steps`: an older Replayer finds the latest release, says so when Android's question is refused, installs it without downloading it
  again and is then the latest. It needs an older one, signed with the production key and just installed (never opened), with no trvl beside it. To make one: in a throwaway worktree, lower `versionCode` and
  `versionName` in `app/build.gradle.kts`, `./gradlew :app:assembleRelease`, and install that APK. The change is never committed.
- `tools/checks/trvl-move.steps`: from an old trvl to Replayer with its data. It needs a trvl older than its last version, signed with the production key and
  with something of the person's in it, and the Replayer to publish with nothing in it.

The picture and the texts of every step (`NNN.png`, `NNN.txt`), `run.log` and the device's log of the whole run (`logcat.txt`) land in that folder. It
stops at the first step that fails and says which one.

### Publishing on Forgejo

Of version 15, the server's when this was written, read in its source and its API's description (`/api/swagger` where the server offers it).

1. The commit is in the repository, and the repository is public: to whoever hasn't signed in, a private one answers 404, which installed apps take as no
   news. Trying first in a private one is fine.
2. Make the release as a **draft** with the new tag `vX.Y.Z` on that commit, and its notes. Forgejo makes the tag when the release is published, not before.
3. Upload every asset, and `SHA256SUMS` last. The web page takes a few files at a time (`max_files` of `/api/v1/settings/attachment`); the API,
   `POST /api/v1/repos/<owner>/<repo>/releases/<id>/assets?name=<name>` with the file as the form's `attachment`, one a call. The APK is
   over 70 MB: a proxy before the server may allow less. The token for the API comes from the environment or a file and is never written in a command.
4. Compare the draft's list with `SHA256SUMS`: every file, by name and size.
5. Publish it, not as a pre-release. Installed apps see the latest release by date that is neither a draft nor a pre-release, so nothing older is
   published after it.
6. Without signing in: `/api/v1/repos/<owner>/<repo>/releases/latest` gives the tag, and the APK and `SHA256SUMS` download from
   `/<owner>/<repo>/releases/download/vX.Y.Z/<name>` and pass `sha256sum --check --ignore-missing SHA256SUMS`.

A published release's assets aren't changed, but for adding a source archive (below): an app that found it before keeps the checksum it read. A mistake is a new version.

### `SHA256SUMS`

Forgejo gives no checksum of an asset, so each release has this one, of every other asset. It is what `sha256sum *` (or `shasum -a 256 *`) writes in the
folder of the assets: for each file, 64 hexadecimal digits in lower case, two spaces (or a space and `*`), and the name with no folder. The app
takes the size from the release and the SHA-256 from here, both for its own update and for trvl, whose repository's releases have one too. With no such file, no line for the APK, more than one, or a line in another
form, it refuses the APK: silently on opening, with a message if the person asked. It guards against a damaged or half-made release; against a
forged one there is Android's check of the certificate, since whoever could change the APK there could change this file too.

### The source

GPL-3.0 (section 6d) lets the source be on another server than the APK, with clear directions beside the APK to find it; the LGPL-2.1 parts can be
taken under the GPL too (its section 3). So the release has:

- `replayer-X.Y.Z-source.tar.gz`: Replayer's own source at that tag (`git archive --prefix=replayer-X.Y.Z/`), which has the build of every native part it
  builds and its patches: `native/`.
- `SOURCES.tsv`, which is `tools/release-sources.tsv`: for each source archive of the other parts, its SHA-256, its name and the address it is downloaded
  from. The release's notes say so.

The list has the exact source archives of each LGPL or GPL part as built, at the versions and commits of `ui/Notices.kt`: libnfs and libsmb2 (the
archives that `app/build.gradle.kts` fetches), libmpv-android with its build scripts, mpv, FFmpeg 9.0.3 with Mbed TLS, dav1d and libxml2 (the archives
that `native/ffmpeg/Dockerfile` fetches; its patch, its scripts and the wrapper of its encoders, `ddp.c`, are in Replayer's own source), libplacebo
with its submodules, FriBidi (both), libass-android with libass-cmake, Jellyfin's decoder with its Media3 and FFmpeg 6.0, and desugar_jdk_libs. Also the
sources of the other parts of `libmpv.so` and `libass.so`: GPL-3.0 and LGPL-2.1 ask for all that rebuilds each file.

`tools/release-sources.sh` (about 615 MB) stops at the first line that fails:

- A part whose version changed: its new archive is downloaded, what is inside is compared with what was built, and its line is updated, in step with
  `ui/Notices.kt`.
- The same version with another checksum: GitHub and GitLab make an archive of a commit when it is asked for and may one day pack it differently. What is
  inside is compared before writing the new checksum.
- An address that no longer answers: it is corrected, or the archive is put in the release.

The archives aren't uploaded otherwise. Offering the source is still Replayer's duty for as long as the release is there: if an address stops answering
later, the archive is added to the release, or a new release corrects the address. So keep a copy of what was downloaded.

The repository that About names is public by then, as `licences_help` says.

## Moving from trvl

The trvl that people have hands nothing over, so Replayer first installs the last one over it (`trvl/LastTrvl.kt`, standard F150), which keeps its data.
It takes the asset `trvl-X.Y.Z.apk` of the latest release `vX.Y.Z` of trvl's own repository (`TRVL_REPO` in `data/Releases.kt`; how it is published is
in that repository's `docs/release.md`), and gives it to Android's installer only with the size and the
SHA-256 that the release publishes, trvl's package, Replayer's own certificate and a higher `versionCode` than the one installed. That release has to be
public before Replayer's first one, or whoever has trvl can't bring their data. Android asks the person. What was
downloaded and checked stays in the cache until trvl is updated, so trying again doesn't download it again. A
development build looks for `com.trvl.app.dev`, which no release has: there, install trvl's own debug build by hand.

The rules of the rest are the standard's F144 to F149. In detail, for trvl to match (`trvl/Handover.kt`; `FakeTrvl` in the tests is an example):

- trvl opens the action `com.replayer.app.action.IMPORT_FROM_TRVL` in Replayer's package, with nothing in it. Replayer never takes data from an intent.
- The packages are `com.trvl.app` and `com.replayer.app`, each with `.dev` in a development build. Both signed with the same certificate.
- The provider's authority is trvl's package and `.handover`. `openFile` gives `/manifest.json`, `/settings.json`, `/secrets.json`, `/library.json` and
  `/themes/<name>`; `query` of `/themes` lists the names, one to a row, in `_display_name`: `imported-<uuid>.tokens.json`, as they are stored.
- `settings.json`: each stored name with its value, a text, a number or a yes or no; and `x_language`, the language chosen for the app in Android 13 or
  later. Replayer puts it in place there; before, it has no such choice and follows the device.
- `secrets.json`: each stored name with its value opened, always a text (`usenet`, `network` and `catalogSettings` are JSON inside a text), but for
  `usenetLimit`, a number. One that is stored and can't be opened is `null`: that is how it gets named. One that isn't stored isn't there.
- `library.json`: the stored JSON itself, `{}` if there is none.
- 256 KiB at most for the manifest and each theme, 2 MiB for the settings and the secrets, 32 MiB for the library. A stream that is cut short is refused.

Replayer writes all of it, the secrets sealed, in one file (`handover.json`), which is the moment it is taken. It is put in place at the next start,
before anything reads the app's data, and done again if that was cut short.

When it shows that the data is in place, and each time it shows it again, Replayer calls the method `taken` of the provider, with nothing in it. trvl
checks the caller as for its files, and from then on only offers to open Replayer. A trvl that has no such method changes nothing here.
