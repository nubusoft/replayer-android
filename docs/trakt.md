# Trakt

One switch: linked or not. Not linked, the app makes no request to Trakt. The rules are the standard's: B993 to B1006 and F182 to F190. This says how `trakt/` keeps them.

> Replayer uses Trakt but is not endorsed or certified by Trakt.

## The app at Trakt
One **public client id and no secret**, in one place: `traktClientId` (`TraktApi.kt`), copied from F182. `.dev` builds carry the Development app's, released ones the Production
app's. Whoever publishes an app made from this source puts an id of their own, or none: then `createTrakt` gives nothing and Trakt is nowhere in it, About included.

## The pieces
- `data/Library.kt` is what the screens read, with Trakt or without. It tells `onChange` what is changed by hand, and never what a sync writes (`Library.sync`). It is the app's (`ReplayerApp.library`),
  not the activity's, so that the background work writes to the same one.
- `TraktQueue` is what waits to be sent, on disk. Later changes about a title replace earlier ones.
- `TraktSync.run`, one at a time: reads if asked or if something waited over a minute, sends the queue in order, then what is playing now.
  One that read is a whole sync: when it ended is kept with the queue (`syncedAt`), and an unlink forgets it.
- `TraktPlayback` is one playback, from opening the player to leaving it, whatever engines, links and retries it goes through (`player/ToldToTrakt.kt` holds it outside them).
- `Trakt` is the switch that Settings and the phone page show. `work/TraktWork.kt` tries again what was left, with a network; how long it waits is `TraktSync`'s to say.

## What isn't obvious
- **The library is saved first and the snapshot last**: interrupted, the same sync is done again.
- **A list that may be incomplete throws** before anything is applied, or it would look like removals: pages and counts are checked (`TraktApi.list`).
- **An episode is scrobbled by its own Trakt id**, looked up once (`TraktSync.episodeId`, kept in the `trakt` preferences). In the history it goes by its series' TMDB id and its numbers.
- **Trakt adds a play each time it is told.** One whose answer was lost is never scrobbled again: it is looked for, and if it isn't there it goes to the history with its date.
- **A place to take away** is queued as a title, not as Trakt's id of it: the ids are read when it is sent, and only those left until then go.
- **A full watchlist** (420): the room is read, the newest go, and the others stay queued with `fullAt` for a day or until "Sync now".
- **A place from Trakt without a file** has an empty `Playing.uri`. It is in Continue watching only if an addon can be asked (`Library.canAsk`), and gets its file when a catalog has one.
- **The player's title isn't touched by a sync** until it closes; what was skipped is then applied.

## Known limits
- Trakt keeps a percentage, so a place from another device is approximate.
- Season and episode numbers go as the catalogs have them. Where Trakt numbers differently (some anime) marks land on another episode or nowhere.
- Dates are this device's clock's: a wrong clock can make the older change win.
- With the catalog's background update off there is no daily sync, only those that the open app starts.
