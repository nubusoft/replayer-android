# Configure from phone

Settings → Configure from phone (TVs only) opens a QR code. The phone scans it and gets a page with every Settings
field, so a TV never needs the remote's keyboard. Code: `remote/RemoteConfigServer.kt` (server and API),
`remote/RemotePage.kt` (the page).

## Rules
- **Open only while the dialog is, and an hour at most.** Then it answers nothing and the dialog says the code has expired.
- **Home network only** (`isNear`): private, link-local and loopback IPv4 addresses, or the same /24 as the device; for anyone else the connection is closed
  without a word, before TLS (standard F10), so nothing shows that something is there.
- Random port, HTTPS with a self-signed certificate (ECDSA on P-256, one hour; standard F10) made in memory for each opening
  and never stored. The browser warns about it once per opening; there is no way round that without a public name.
- **Address:** the IPv4 the device reaches the internet with, or else its first one that isn't loopback (`pageAddress`; standard F11).
  The server listens there only, and without a network it doesn't start (standard F12b). A request whose `Host` isn't that address and port, or
  with an `Origin` that isn't the page's, gets an empty 403 before its key is looked at. Every answer of ours says not to be stored, guessed at, framed
  or told of in a referrer, and its `Content-Security-Policy` lets the page run only its own script and style, held to their hashes. No `Host`: 400.
- **Key:** 128 random bits per opening, in the QR's `#fragment`, which browsers never send. The page adds it as a
  Bearer header; `/api/settings` answers 401 without it. Compared in constant time.
- **Secrets are write-only:** the API says whether one is set, never its value.
- **All or nothing:** the whole request is validated first, then new keys are shown to their services, then a catalog is downloaded, and
  only then is anything saved. A refusal is a 400 with a reason in the
  app's language (`remote_error_*`, the same words as Replayer for LG's; standard F15), which may name the field and never repeats what was sent; a failed
  import adds one of four safe reasons (`importReason`), here and in Settings, and is logged in fixed words (`importFailure`). Unexpected failures are a 500, logged by class name only.
- **Size:** a request must announce its length, at most 128 KB, checked before the body is read. It is read in memory: NanoHTTPD's `parseBody` would
  write what passes 1 KB to a temporary file, passwords included.
- **TLS 1.2 and 1.3 only** (`safeProtocols`; 1.3 from Android 10 on).
- **Limits:** 12 connections in all and 6 from one device; 10 s for a whole request to come in, from its first byte.
- **Texts are taken as a field on the device takes them** (`cleanText`, standard B19): no control characters, 2048 characters at most. Numbers must come
  as such; their fields on the page keep digits only. A theme file is not a text field.
- **A field left out stays as it is; an empty one is cleared**, a service's key too. The password of a network or Usenet server and Origin's key
  are different (standard F17): empty is the same as left out, and the stored one stays only while the address and the login do.
- **Services are asked** (`data/ServiceCheck.kt`): a new debrid, TMDB or Origin key, or a new login of a Usenet server that is on, is shown to its service before anything is
  saved; one it refuses is a 400, and without a clear answer it is saved. `check` (`service`, and `server` for Usenet, as
  typed) asks about what is saved and saves nothing. Both answers carry `checked` (`service`, `result`), put into words by the page.
- **Updates:** `app.updateCheck`, and `app.updateSource`, the repository to look in, empty for the official one; both absent in builds that can't update themselves.
- **Opening sound:** `app.opening` is one of `app.openings`; only on TVs, absent elsewhere.
- **Storage:** `app.diskLimit` is one of `app.diskLimits`, in bytes; `app.emptyStorage` empties it: `true`, all of it, or one kind, `"artwork"`,
  `"nzb"` or `"parts"`; `app.diskUsed` (all) and `app.diskUsedBy` (by kind) are read-only.
- **Servers of the Network tab:** `network`, the whole list (standard F130), without passwords. A server sent without one keeps its own
  only while its protocol, host, port and user are the same. `trusted` is given and never taken: it is kept while the
  protocol, host and port are the same, and `forgetTrust: true` drops it. `check` with `network` (a server as typed) connects to it and saves
  nothing; its answer carries `networkCheck`: empty if it works, `reason` and `message` (F134) if not, or `kind` and `fingerprint` for the page
  to ask about. A yes is the same `check` with the fingerprint shown as `accept`:
  it goes on if the server still has it. The page then sends it as `accept` of that server in `network`, at once if the server is saved and with it if it
  isn't: it is kept as accepted. Any other value than the one last shown for that protocol, host and port is a 400.
- **Folders of those servers:** `networkFavourites`, a list of `{server, path}`, and `networkLibrary`, a list of `{id, server, path, mode, headers}`
  (standard F139), whole lists both. `path` is written as in an address (`%` and `:` of a name as `%25` and `%3A`; empty for the server's starting folder): the page does it with what is
  typed. A new folder of `networkLibrary` comes without `id`, is explored at once and needs a TMDB key; one whose `id` isn't that place's is a 400;
  `mode` and `headers` left out stay as they are, or are `manual` and `false`. `explore`, beside them, is the `id` of one to explore again, and
  `cancelExplore` of one to stop exploring, which keeps what it had.
  Each of `networkLibrary` is given with `result` (`{titles, leftOut, day}`, `day` as `YYYY-MM-DD`; or `{reason, message}` if it failed; absent if it was
  never explored), `exploring` (files so far; absent when it isn't being explored) and `unmatched` (names below the folder, 500 at most); they are ignored when sent back.
- **Addons:** `catalog.importUrl` adds Nebula, `catalog.removeNebula` forgets it; `origin` holds Origin's address
  and key (an empty `url` removes it) and both on/off switches (`enabled` for Origin, `nebula`); one switched off is asked for nothing: the page then shows only its switch and its removal, and an update or a `check` of it (or of a Usenet server that is off) is a 400. Adding either needs `catalog.acceptNotice: true` once
  (`catalog.noticeAccepted` says whether it was given), the same notice as in Settings.
  `addons` is the list of those of Stremio's protocol, whole and in order: `{id, enabled, off}` for one that is there, with `address` only to set it up again,
  and `{address}` for a new one, which needs that notice too; one left out is removed. The manifest of each address sent is read before anything is saved, and one that doesn't
  answer isn't (standard F16). It is given with the name, the host, the logo inside the document (`data:`, the only pictures the page may show) and what it gives, never its address.
  `{"check": {"addon": <id>}}` reads its manifest again.

## The page
- In the app's language, whatever the phone's (`appLanguage`, standard F19). Its texts are the app's string resources, the same as in Settings
  wherever both say the same thing; `js(R.string.…)` writes one as a JavaScript string. The few that only the page has are the `phone_*` ones, in the shared
  standard too. A refusal that comes without a reason (404, 405) reads `remote_error_rejected`; `remote_error_internal` is for what fails inside.
  Choosing another language reloads the page.
- A list of the TV's Settings sections; each opens alone, and the phone's Back returns to the list (`history` state, the
  address and its key untouched). A new field goes in its section with `put`.
- Rebuilt from the API's answer after each save. Text typed and not yet saved survives that (`drafts`), and so does focus.
- While the catalog syncs it asks every 3 s and changes only the catalog card; while a folder is explored, only that folder.
- **Themes:** `theme.id` chooses one, `theme.import` (a file's text, with `theme.fileName`) adds and chooses one, `theme.remove` (an id) removes an
  imported one. The answer carries the chosen one as a file (`theme.file`), which the page saves. Rules: `docs/themes.md`.
- The theme changes in place, on the TV and on the page, whose CSS variables come with the settings (`PageTheme.kt`).
- The app's language changes in place (`locale` in the activity's `configChanges`): a restart would close the server.

## Android 17
Apps targeting 37 receive no local network connections without `ACCESS_LOCAL_NETWORK`. It is asked for when the dialog
is opened; if refused, Settings says why the page can't open.
