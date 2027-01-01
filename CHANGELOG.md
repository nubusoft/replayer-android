# Changelog

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
- Trakt, in Settings and on the phone page: linked with a code, what you watch is told to it, and watched marks, Continue watching and My List stay the same on all your devices.
  It is off until you link it, and for now only development builds have it: the released app isn't registered at Trakt yet.
- What is watched, left halfway or listed on another device comes in. A title of your Trakt list that no source has is in My List all the same.

### Changed
- While Trakt is linked, marking as not watched asks first, as Trakt also deletes the plays that other apps told it.

## [1.1.1] - 2027-01-01

### Added
- The first setup opens with a welcome page, before anything is asked. It and the previous Replayer's page have the logo on one half and the words on the other.

### Changed
- With a remote or keys, moving along the sections of Settings opens the one the focus rests on, without pressing OK.
- A section of Settings opens at its top, not where the one before it was left.

## [1.1.0] - 2027-01-01

The first one published by Nubusoft, on GitHub. It was tried on an Android TV emulator with Android 16 only.

### Added
- Moving everything from the previous Replayer (`com.replayer.app`), from its version 1.0.1 on: its settings, addons, accounts, servers, list, watched marks and
  themes. It is offered each time this one opens while it has nothing of yours, and never replaces what you have here.
  If the previous one is older, a button opens it to be updated. Uninstalling it is offered after the move and, from then on, in Settings → About.
- TMDB's logo and its notice, in Settings → About.

### Changed
- The app's id is `com.nubusoft.replayer`. To Android it is a new app, which is installed beside the previous one and doesn't update it.
- New versions are looked for at `github.com/nubusoft/replayer-android`.
- Exported themes carry the new id. Those exported before are read the same.
- A new version's notes are shown in the app's language.
- A new version that was downloaded and checked is used again if Android's question was refused, instead of downloading it again.

### Fixed
- An update that Android refuses, or that has no room, says so.
- The sentence before an install no longer asks to press Back at once, which cancelled it on Android 16.
- MPV no longer gives a film up on opening by mistake, which left it to ExoPlayer.
- When MPV stops answering before a film has started, ExoPlayer takes over instead of the film ending in an error.

### Removed
- Moving from trvl, and updating it to do so. The previous Replayer still takes its data.

## [1.0.0] - 2026-12-30

The first public release, for TVs, tablets and phones with Android 7.0 or later. What it does is in the [README](README.md#features).

### Added
- Addons, in one list: Nebula, Origin and those of Stremio's protocol, with the films and series in folders of your own servers, all in one catalog.
- Finding titles on TMDB that no addon lists ("More on TMDB" in Search), to ask your addons for their files. It takes a TMDB key.
- Series by episode: the seasons and their episodes first, then the files of the one you open. Under a title's synopsis, who made it and who is in it.
- Playing from AllDebrid and TorBox, from Usenet servers over TLS, and from SMB, NFS, SFTP, FTPS, FTP and WebDAV servers.
- Two engines, ExoPlayer and MPV (experimental), with HDR, Dolby Vision, and Dolby and DTS sent untouched where the output takes them.
- Getting a film's file ready before you press Play, and using again for a week the link that a service gave for it, once it is seen to work.
- A first setup of a few pages, which can be skipped and which Settings opens again, and setting everything up from a phone, in Spanish or English.
- Ten themes, among them Smoke, nearly grey, and your own from a design token file.
- Updates from the releases page, installed only when you ask. Another repository can take its place.
- Moving everything from trvl, the app Replayer replaces: its settings, accounts, servers, list, watched marks and themes. Replayer updates trvl one last time to
  do it, once you and Android say yes. It offers it each time it opens while it has nothing of yours, and never replaces what you have here.

### Security
- Keys, passwords, addons' addresses and kept links are sealed with the Android Keystore, and never logged.
- What an addon answers is checked and limited in size, and its links can't lead into your home network unless the addon itself is in it.
- What a file played on MPV names is never opened.
- The app's libraries carry no path of the computer that built them.
