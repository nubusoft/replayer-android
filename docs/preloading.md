# What is got ready ahead, and what is kept

The rules are the shared standard's (B800–B809), the same in Replayer for LG. A new one goes there first.

## What asks for something
- **Browsing asks for nothing.** Home (Continue watching included), Movies, Series, My List, search and Random ask for no link and no NZB.
  The one exception is the preview behind a TV's Home, one link for each card rested on, with a setting of its own (`docs/ui.md`).
- **On a title's page, half a second resting** on Play, or on a file of the list, gets that file ready. A random episode is drawn when it is pressed.
- **Touch screens have no focus:** Play's file is got ready when its page has been open for half a second. On a metered
  connection, only the link or the NZB; no video.
- **The next episode**, in the last two minutes of the one playing. Nothing else while the player is open.
- **When a film is closed**, from where it was left, to go on at once.
- One at a time and the newest wins (`data/Preparer.kt`; on a TV the page asks for nothing under the open list of files).
  Failures are silent, except on the file's row: Play asks again and explains them.
- Settings → Playback → "Leer antes los archivos de addons" (`UserPrefs.addonAhead`, on by default; also on the phone page) turned off leaves out addons' files
  (B811). Those that the addon says aren't ready are always left out (B812).
- Settings → Playback → "Preparar por adelantado" (`UserPrefs.prepare`, on by default; also on the phone page) turns all of it off.

## What is got ready (`player/Ahead.kt`)
1. The link (`Playback.resolveCached`, kept as below) or the NZB. Play waits for one on its way instead of asking twice.
2. What the header says of its tracks (`FileFactsStore`), once ever, kept by a hash of the file's address, which can be a private link (F120).
3. The header, the index and 15 seconds from where it will start (`player/Stretch.kt`, which reads the file with Media3's own
   extractors), 128 MB at most and never more than a quarter of the room. A release with several videos stops at the NZB.

## How it is kept
- `data/KeptStore.kt`: artwork, NZBs and parts of films in the app's cache folder, one limit for all (512 MB, 1, 2 or 4 GB; 1 GB by
  default; written by hand, any size from 64 MB, and then none of the four shows as chosen) and never above 80 % of what would be free without them. What was used longest ago goes first, whatever its kind. Names are
  hashes: a key may be an address.
- Artwork (`data/Pictures.kt`): Coil asks the store before the network, and its own disk cache is off. That one has a size fixed when it is
  built and a list of its own, so it could only have had a share of the limit: a poster in use would go while an old film stayed, and a
  new limit would mean building it again. A picture is kept by its address for good; TMDB gives one that changes another address.
- **Links** (`data/KeptLinks.kt`, B809, F143): what a provider gave for a file is used again for 7 days, by every play, getting ready and preview, so
  the provider and the debrid service aren't asked each time. In the preferences file `links`, sealed with the Keystore as keys are, by the file's
  hash, 2000 at most; never logged, on the phone page nor in a backup (the app has none). One not used for 10 minutes is asked for its first
  byte before it is handed out (`linkOpens`, 5 s at most; only a 200 or a 206 will do, and an addon's has to be as long as the addon says), which covers every reader at once, the 24p probe included: a dead one is forgotten and another is asked for. One that
  dies in between is replaced by the player, outside the 2 tries of B610. They go when their provider or service is removed or its key changes, and when the parts of films, or all of the storage, are emptied.
  A link signed as S3 or Google Cloud Storage do, or with an `expires` in seconds since 1970, says when it ends, and is used until a minute before (`expiryOf`, standard F176).
- `player/KeptDataSource.kt`: whole blocks of 512 KB. ExoPlayer, MPV, the header reader and the 24p probe all read through it: a kept
  block comes from the disk, and the server is only opened at the first one missing. A file whose length changed, or that has nothing
  where the kept index points (HTTP 416: the new one is shorter), loses its parts, and the player and the preview open it once more from its start.
- MPV may start a little before the kept seconds; then it asks the server, as it would without them.
- Pressing Play with the start of the file on the disk opens the player at once, and its link is asked for meanwhile (`ResolvedLink.late`): what isn't
  on the disk waits for it. If it turns out dead, playing stops with the error, and Retry goes on from there. A Usenet
  release does the same (its parts are kept beside its NZB): the first read past them waits for its first article (`UsenetStream.awaitStart`),
  which is what says how big its parts are.
- Settings → Storage (and the phone page) shows what each kind takes, empties it, and changes the limit. It is measured off the main thread. A
  lower limit takes away only what no longer fits, the oldest first, and a tenth more so as not to do it again at the next write.
- Emptying breaks nothing: pictures on screen are in memory, a file being read stays whole for its reader, and a film whose parts
  are gone goes on from its server.
- The catalog doesn't count (B807), nor does the little that is known of each title's logos and each file's tracks: they are preferences.
