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
- **Logs:** `adb logcat -s replayer.tracks replayer.dv replayer.display replayer.http replayer.sync`.
- **The catalog:** on a debug build, copy `files/nebula.sqlite` with `adb exec-out run-as com.replayer.app.dev cat …` and query it with `sqlite3`.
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
3. The tag is `vX.Y.Z` and the APK's asset `replayer-X.Y.Z.apk`: installed apps look for exactly those. They show the release's notes as plain text, up to
   `**Instalación**`.
4. The last trvl goes along in **every** release, as `trvl-X.Y.Z.apk` with `trvl-X.Y.Z-source.tar.gz`: the same two files as in the release before.
   Replayer looks for it only in the latest release, so one without it leaves whoever still has trvl with no way to bring their data.
5. The source goes beside the APK, below. Without it the release isn't published.

### Source beside the APK

LGPL-2.1 (section 6d), GPL-3.0 (section 6d) and the standard (B490) ask for it. These are assets of the same GitHub release:

- Replayer's own source at that tag (`git archive`), which has the build of every native part it builds: `native/`.
- trvl's own source at the commit its APK was built from: all that builds it, without its tests and working notes, which name what isn't ours to publish
  (`git archive --prefix=trvl-X.Y.Z/ <commit> -- . ':(exclude)app/src/test' ':(exclude)docs' ':(exclude)AGENTS.md' ':(exclude)CLAUDE.md'`). Its libraries
  are Replayer's, at the same versions, so what follows serves both.
- The exact source archives of each LGPL or GPL part as built, at the versions and commits of `ui/Notices.kt`: libnfs and libsmb2 (the
  archives that `app/build.gradle.kts` fetches), libmpv-android with its build scripts, mpv, FFmpeg 9.0.3 with Mbed TLS, dav1d and libxml2 (the archives
  that `native/ffmpeg/Dockerfile` fetches; its patch, its scripts and the wrapper of its encoders, `ddp.c`, are in Replayer's own source), libplacebo
  with its submodules, FriBidi (both), libass-android with libass-cmake, Jellyfin's decoder with its Media3 and FFmpeg 6.0, and desugar_jdk_libs.
- The sources of the other parts of `libmpv.so` and `libass.so`: GPL-3.0 and LGPL-2.1 ask for all that rebuilds each file.

`tools/release-sources.sh <folder>` fetches all but the first from the list `tools/release-sources.tsv` (SHA-256, name, address; about 615 MB) and checks each
one. Keep the list in step with `ui/Notices.kt`. GitHub and GitLab make an archive of a commit when it is asked for and may one day pack it differently:
then compare what is inside before writing the new checksum. The list and the checksums of everything go in the release as `SHA256SUMS` and `SOURCES.tsv`.

The repository that About names is public by then, as `licences_help` says.

## Moving from trvl

The trvl that people have hands nothing over, so Replayer first installs the last one over it (`trvl/LastTrvl.kt`, standard F150), which keeps its data.
It takes the asset `trvl-X.Y.Z.apk` of its own latest release, whatever the version, and gives it to Android's installer only with the size and the
SHA-256 that GitHub publishes, trvl's package, Replayer's own certificate and a higher `versionCode` than the one installed. Android asks the person. A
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
