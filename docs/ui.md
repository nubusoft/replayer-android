# UI standard (phone, tablet, TV)

Shared components live in `ui/Components.kt`. The design system derives from Replayer for LG's (replayer-webos).

## Design system
Three levels, each made only of the one above. **A colour, size, corner or duration is never written in a screen.**

1. **Theme** (`AppTheme`, `ui/Themes.kt`): the raw values a theme may change: `Palette`, `Corners`, typeface, glow, density, outlines,
   zoom and `Arrangements`. The one in use is `appTheme`. **Graphite** is the default; a phone or tablet whose system is light opens on Light the first time (`UserPrefs.settleTheme`, standard B700).
2. **Tokens** (`Tokens`, `ui/Theme.kt`): what each value is for (`panel`, `focus`, `shapePanel`, `s2`), read from the theme in
   use. Always read them where they are used: a colour kept in a top-level `val` would not follow a change of theme.
3. **Specs** (`ui/ComponentSpecs.kt`): each component's sizes, by kind of device (`PerDevice`: TV, tablet, phone, phone on its side).

- The device decides the size; the theme decides the style.
- **Text size** (Settings → Interface, `text_size`, standard B485b) multiplies every text style in one place, `Typography.of` in `ui/Theme.kt`,
  over the system's own. What holds text has a least height (`heightIn(min)`) or one made of `TextStyle.line()`, never a fixed one. The hero
  stays as tall and shows fewer lines of the overview; the plain cover of a title without a picture shrinks
  its text until no word is broken (`WholeWords`).
- **No theme changes:** `Specs.touchTarget` (48 dp), the TV's `overscanH`/`overscanV`, and what is drawn over a picture (`onVideo`,
  `videoScrim`…), which has to read on any film.
- **Texts** shared with Replayer for LG are the standard's (`../replayer-standard/texts/`), word for word: `SharedTextsTest` compares both
  `strings.xml` with it where that folder is there. No app has a text of its own: a new one goes into the standard first.
- **Themes** too (`../replayer-standard/themes/`): `SharedThemesTest` compares every token of the ten with `Themes`. The version followed is in
  `STANDARD`, and what Android doesn't allow or no device has proven in `docs/differences.md`.
- **A new theme** is one entry in `Themes` (its `id` is saved, so it never changes), its name in both `strings.xml`. `ThemesTest` refuses one that can't be read, and any screen that writes a colour, corner or size of its own.
- **Themes as files** (export, import, remove): `docs/themes.md`. An imported one is an `AppTheme` with a `name` instead of a `label`.
- `Arrangements`: the menu at the side or along the top, Home with or without the big title and its artwork, names under the
  posters, poster size. They are for wide screens, except names and poster size: a phone always has its tabs at the bottom, where
  the thumb reaches.
- A `light` theme: films stay dark (`AppTheme.overFilm`, while the player is on screen); a title's logo is shown only if it
  reads there (`readableLogo`, `Specs.TitlePage.LOGO_LIGHT`), as most are white, and the title is written instead (standard B304); the phone's system bars get dark icons.
- Settings → Interface shows every theme as a sample of itself; it changes at once, with the focus where it was. The phone page
  takes the same colours, corners and typeface (`remote/PageTheme.kt`).
- Material's own components take the theme through `ReplayerTheme` (colour scheme and shapes).
- Graphite: one solid violet `accentFill` `#6D5DF6` (white on it 4.62:1) and its light tint `accentText` `#B8B0FA` for text on the
  background (9.9:1). On phones the name on Home (`Wordmark`) is all in `accentText`. Every theme must reach 4.5:1 in both.
- Corners: `shapeLabel` 4, `shapeTag` 6, `shapeChip` 8, `shapePanel` 12 (cards, rows, fields), `shapeDialog` 16, `shapePill`.
- **A pill does something, a square stays chosen:** buttons and `ActionChip` (small, beside other controls) are `shapePill`; `SelectChip` is
  `shapeChip`. A theme may change both shapes, never make them the same.
- **Each thing is drawn in one place**, and `ThemesTest` refuses a second one:
  - `Control` (`ui/Control.kt`): everything pressed that isn't a card, at rest, chosen and focused (buttons, chips, menu, player).
  - `Backdrop` (`ui/Backdrop.kt`): artwork behind text. It measures the picture and adds only the wash that secondary text needs
    to reach 4.5:1 on nineteen in twenty of its pixels; a picture that is dark enough (light, under a light theme) is left alone.
    Picture, washes and dim are painted once into one opaque bitmap (`bake`), off the main thread, 1280 on its longer side; the last four are kept.
    Laid over each other on every frame, they alone took a Google TV Streamer's graphics chip more than a frame. Only over Home's preview are the washes drawn live.
  - `Label` (and `Tag`): a word or two, one line, never split. A row that may not fit gets `Modifier.scrollIfCut()`.
- **`ScreensTest` walks the real app** in every theme and in two imported ones at the ends of every range, as TV, tablet, phone and phone on its side, on the computer: it fails on cut, split
  or half hidden text, and on the remote's focus lost, out of sight or not where it should be. It does not cover the player,
  dialogs other than the files, or how things look. A new screen is added to its walk.
- **What a screen shows is set from the main thread**, after reading off it (`x = withContext(Dispatchers.IO) { … }`, never the
  assignment inside): a list that changes while it is being measured closes the app.
- Windows: a question is an `AskDialog`; a window with its own layout is a `WindowDialog`. No other dialog is built by hand, save
  the phone set-up one (QR). All stand on `AppDialog`, which draws them at the page's scale (standard B501).

## Navigation: one design on every device
Home, Movies, Series, My List, Network, Search, Random and Settings are **tabs** (`Tab` in `App.kt`); Search and Random are
`iconOnly`. Routes (title page, collection, player) are pushed over the tabs and are for things opened *from* content.
- The rail's floating pill (`Tokens.panel`, hairline `outline`): focused item = white circle with black icon,
  selected = raised `surfaceHigh`, otherwise grey. TV and tablets (shorter side >= 600 dp) put it vertically on the left with
  the content beside it (`Specs.NavBar.contentStart`). Phones lay the same pill flat at the bottom with six tabs; Search and
  Random are icons in Home's header. On its side (`isPhoneSideways()`) a phone has those six at the left, as all eight don't fit
  its height, and no hero on Home; it is one layout either way, so turning it loses nothing. There is no top bar and no Collections tab.
- Sagas are a "Sagas" chip in Movies: a group of movies is a view of Movies, not a destination.
- Back is the system Back: `BackHandler` pops the in-app stack. Where it would leave the app (Home's icon in the bar, Home by touch) it asks first,
  `LeaveDialog` (B109); leaving sends the app to the back, as Android itself does, once the focus is
  on Home's first card with its rows at their beginning, so that coming back looks like a start.

## Layout
- **The page never scrolls as a whole: the scrollable area (grid, list, form) fills the remaining space.** No fixed
  heights computed from the screen size.
- **Keyboard.** Touch screens resize for it and forms pad themselves (`imePadding`); a TV's floats, so there Android moves the page
  (`ADJUST_PAN`) and nothing else may shrink it. What opens or answers out of sight uses `Modifier.showItself()`.
- **Phones draw edge to edge.** System bars are not padded away; `LocalStatusInset` / `LocalNavInset` (`Device.kt`)
  give their heights, and bars and lists pad themselves by them. Tablets and TV use `safeDrawingPadding()`.
- **The orders of Movies and Series** (standard B264): "Top rated", "Newest" and "A–Z" are Nebula's list as it gives it, page by page, so the
  order is exact and nothing shown moves. Origin takes no part in them: it has no list by title or rating, and nothing says what its "new" goes by.
  Without Nebula the menu offers only "Popular" and "Recently added" (`CatalogRepository.sorts`).
  Those two join both lists, also under a filter: with a year, 4K or HDR, Origin's list, which knows no filters, is read until the page is decided, so
  a rare year takes several requests; a sound, which Origin doesn't say, leaves its titles out.
- **Genres and sagas** (B264, B917): Nebula says its own, by name and in Spanish; those of Origin's titles and of the user's servers are TMDB's, in the app's language, and there
  are none without a TMDB key, but for those of an addon's titles, which are then the ones it names that are TMDB's in English or Spanish (`genreNamed`, F167). `CatalogRepository.learn` asks for them one title at a time in the background, once each, and keeps them with the rest of
  TMDB's answers; under a genre only the titles that are known here already show. In another language, TMDB's own list of genres in Spanish tells which are the same.
- **Fade bars.** A bar that content scrolls under (status bar, phone header, Movies/Series toolbar, Search box, bottom
  pill) is translucent (`Tokens.FADE_BAR_ALPHA`) at its outer edge and fades to clear towards the content:
  `Modifier.fadeBar()` / `fadeBarBottom()`. The scrolling area fills the screen and takes the bar's height as content
  padding (`TitleGrid(topInset = ...)`), so nothing is cut by a hard edge. New bars use these modifiers, not their own colours.
- **What is cut under something that stays fades out** (standard B34, B223). Where the area doesn't go on under a bar but starts below a heading, a row
  of chips or a margin (Home's rows, a Settings section, a title's files, a window's text or list, the player's sheets), `Modifier.fadeCut(state)` goes right before
  its scrolling: up to `fadeBarFade`, never more than is cut. Not where the content runs to the screen's or the panel's own edge.
  A phone's title page runs on under the strip behind the clock, and the fade under it (up to `s2`) follows the same rule.
- Phone page margin `s2`. Poster grids use `GridCells.Adaptive(Specs.Poster.gridWidth())`.
- Opened tabs stay composed (the others are transparent and closed to focus), so switching is instant; idle prewarming
  opens the rest one by one (`PREWARM_DELAY_MS`), except Search and Random, and Network, so that no server is reached before it is opened (B110). On TV a rail item opens when focus rests on it for
  `Tokens.TAB_OPEN_DELAY_MS`; OK opens it at once.

## Home
Rows: Continue watching first (only when something is in progress), then Popular / Recent / New x Movies / Series.
Rows that fail or are empty are hidden; with none at all it says so (`home_empty`). A first download that failed shows the error and Retry on
every tab that needs the catalog, and so does Origin when it is the only one with something to show and doesn't answer, or what is kept of it can't be read
(standard B154); with no provider switched on they say so (`catalog_not_configured_tv`). On TV and tablet the row cut under the synopsis fades out (`fadeCut`): up to `fadeBarFade`, never into the
next row nor more than is cut. Under a title's logo there is `s2`, under a written title `s1`.
**Rows go on** (standard B224): each starts with `ROW_PAGE` (30) titles and the next page is read when `NEAR_END` (12) or fewer are left ahead,
counted from the focused card or, by touch, from the last one in sight. On TV, Right on the very last card goes back to the first, in Continue
watching too; while there may be more on their way it does nothing. A row that had gone on is read again as long as it was, and after a sync
the former rows stay until the new ones are in, so the focus keeps its place.
 On TV the focused card is pinned at the row's left edge (`PinStart`),
shows `ROW_PEEK` of the previous card and zooms by `ROW_FOCUS_SCALE`; every card reserves the zoomed height so rows
never move vertically. Posters crossfade in over a static placeholder (surface gradient with the title); no shimmer.

The TV hero (focused title, only on TV) uses `Specs.Hero.title` (48 sp bold, max 2 lines, ellipsis) over a `titleMedium` info
line; its block is as high as the fullest title needs at the chosen text size (`Specs.Hero.height()`, standard B202), so the rows below never move; the overview has a line less where the first row would not be whole above the bottom safe margin (B205). Phones and tablets have no hero. Here and on the title
page the title's logo from TMDB (`data/TmdbLogos.kt`, `TitleLogo`) takes the place of the written title when the user has given a TMDB key and
there is one. One request per title, the first time it is focused, brings the best logo of each kind (`LogoKind`); the user orders the kinds in
Settings → TMDB. A dark logo that is black or grey all over is drawn white, and one with any colour keeps it and gets a light glow (standard B304). The written title keeps the place meanwhile.

## Sound
What Nebula and Origin leave empty of a file's quality, HDR, Remux and audio comes from the release's name (`filledFrom`, standard F180: Origin's own, and Nebula's `raw_quality`, never its `filename`, which is scrambled), before anything is read.
What a file sounds like (`SourceInfo.audio`, standard F122 and F123): the catalog's summary of its tracks first, then its labels; a loose
"Atmos" goes to TrueHD or DD+ if the file has only one of them, else nobody says which kind it is. `Sound` has the names and is the only place that
tells them apart: tags, the filters of the file list and the sound menu of Movies, Series and Search (`SoundChoice`, with "any Atmos").
Lists filter through a table with each title's sounds, built by the sync and, for a catalog from before, the first time it is opened
(`CatalogDb.rebuildSounds`; raise the number in its name when the rules change). Titles only Origin has don't pass: it doesn't tell their sounds.

## Random
Tab (dice icon). Three buttons: **Random** (a film or series at 50/50, opens its page), **Random movie**, **Random
episode of any series** (plays at once, autoplay next). Pool: the first 10 pages of Popular; watched films skipped,
unwatched episodes preferred. Over the same dimmed backdrop as the other tabs (TV). Code: `ui/Random.kt`.

## Prefetch
- **Posters:** every poster grid (`TitleGrid`, Collections) calls `PrefetchPosters`: the next `Tokens.PREFETCH_ROWS`
  rows below the visible ones, at the cell's size. Home prefetches its first `PREFETCH_HOME_CARDS` posters per row.
  Change the counts in the tokens, nowhere else.
- **Films:** the link and the start of the file, only where the user rests inside a title: `docs/preloading.md`.
- The resolving screen, the resume dialog, the playback errors and the player before its first frame show the title's backdrop, never black. An error over it sits in a `surface` box (`ErrorView(boxed = true)`), never straight on the art.

## Colour
`background` < `surface` < `surfaceHigh`. `accentFill`: behind what is selected and primary actions, never text.
`accentText`: the accent as text or an icon. `success`: something worked. `danger` only for errors and risky settings. Text: `textPrimary`, `textSecondary` (70 %), `textMuted` (50 %).

## Focus (D-pad)
- Everything is reachable with the arrow keys. Cards and rows use `Modifier.focusCard` / `focusRow` (white ring, slight
  zoom, soft glow). Chips are always `SelectChip` (focused = white with black text, selected = accent fill and a tick, which still shows it under focus, otherwise
  outline), never Material `FilterChip`. TV buttons are `TvButton` / `TvOutlinedButton`. Error views focus Retry and cut the reason at 8 lines (B33); playback errors also offer
  Files, the title's other files.
- **Beside the focused poster** (standard B265, `ui/PosterDetails.kt`; TVs only), in Movies, Series, Search and My List: after `DETAILS_REST_MS` of rest a
  panel says what the title is. The posters move only as they are drawn, so the arrows still go by their real columns. It asks nobody
  (`CatalogRepository.glance`): it says what is kept, read once as it opens. What the featured title or the title page asks for meanwhile, a logo too, shows the next time.
- **The filter menus** of Movies, Series and Search (`FilterMenu`) are the app's own, not Material's dropdown, and look like Replayer for LG's: under
  the chip and inside the screen, 112 to 280 wide, `surface` with a 1-line `outline` and `radius.medium`, items 40 high that fill with the focus colour,
  scrolling when they don't fit (B253b). The current choice is bold, filled as a chosen chip is and with a tick, and focus starts on it. Its chip is filled as a chosen one while it is open, not as a focused one. OK or a tap chooses; Back or a tap outside closes;
  either way focus returns to the chip.
- Left from the content's left edge returns to the rail, on every tab; entering the rail lands on the selected tab. With the rail at the side,
  Up from a page's top row does nothing, nor Down from its last: only Left and Back reach it (standard B108), so `NavRail` refuses the system's
  search for the nearest control. With the rail on top, Up from the top row reaches it.
- From the bar into Movies or Series (`BarEntry`, B107): whichever had the focus last there, a chip or a poster; the first time, the first chip. Up from
  the first row of Search's results goes to the first filter (B254).
- Coming back from a pushed screen, grids (`rememberFocusRestore()`) and Home restore the focused cell.
- **A sync leaves Movies, Series and the sagas where they were** (standard B259): the grid is read again as long as it was, with its filters
  and order, and the old one stays until then, with no spinner. The focus stays on its title or, if it has gone, on the one in its place
  (`Pages.read`, `FocusRestore.swap`).
- After a touch or a mouse click (a TV can get them too: Android Studio's device mirroring, a USB mouse) Android refuses
  focus to buttons and cards until a key is pressed, so a one-off request is lost. Whatever must hold focus asks again
  when `keyInput()` turns true: `FocusOnce` does, and so does the tabs' safety net, which parks focus on the rail.
- **Held keys** (standard B18, `ui/HeldKeys.kt`) follow the app's times, not the system's, in every window. The system's repeats are dropped.
  A held arrow, Rewind or Forward repeats after 500 ms, every 50 ms, for 30 s at most; Back and the play keys act once for each press. OK acts
  when it is let go; held 500 ms it is a long OK, which only title cards use: anywhere else, the player included, it does nothing.
  The activity's keys pass there first (`MainActivity.dispatchKeyEvent`). A dialog or a menu is a window of its own: what it holds needs
  `Modifier.heldKeys()`, as `AskDialog`, `WindowDialog` and `FilterMenu` have. `adb shell input keyevent --longpress` is no long press here:
  the key has to be down for the time.
- Title cards have one secondary action set, opened by long press (touch) or long OK (remote): `PosterCard(onLongClick)`
  → `CardMenu`, drawn once by `App` (`ui/CardActions.kt`): mark watched / not watched (a series: every episode with
  files), add to / remove from My List, for a series a random episode, and, while the title is in Continue watching,
  remove it from there. The title page has all but the last as buttons.

- **The title page always has the focus somewhere**: an unseen holder takes it as the page opens, until Play is there. When no file plays on this
  device there is no Play but `title_unplayable`, and the focus goes to the files (episodes), where each can still be tried.
- **Files that can't be loaded** (standard B330; `TitleDetail.filesFailed`: none here, and the provider failed): the page opens all the same, with
  `files_failed` and a focused Retry where Play goes. While they are asked for again a spinner stands in for the message.
- **3D files are shown in 2D** (`Source.threeD` and `Source.stereo`, standard B328): one eye's picture, cut where it is drawn. `Stereo` is the
  layout, from the name (`stereoIn`) or the header (`Format.stereo`, kept in `FileFacts`), which wins; `Stereo.cut` is the part to show and
  its shape. The player gives it to the engine (`PlaybackEngine.stereo`, null when nothing is cut). ExoPlayer's `EyeView` lays the video's
  surface out at twice the size of a window that clips it: same decoder, same surface, HDR as ever. `SourcePicker` and the preview take one only
  when the title has nothing else. While the layout isn't known (Nebula's `(3D)` before the header is read) they count as not playable
  (`Source.plays`) and play as stored when picked. With the setting off (`UserPrefs.stereo2d`) the screen does 3D: all play as stored, and are
  chosen by the same rule. The facts keep the header's as `layout` (F120); those in 3D without one are read again.
- **An episode with no file that plays here is never started by itself, nor another in its place** (standard B329; `SourcePicker.best`
  returns only files that play here). Next episode: no card, and when the episode before it ends the player closes onto the title page
  (`Route.Title.blocked`, from `blockedAfter`), which opens on that episode's season with `title_unplayable` instead of Play and the focus
  on Episodes. Play on a series whose episode (Continue watching, else the season's first) is such a one shows the same. A random episode
  is never such a one.

## Preview behind Home (`player/Preview.kt`, TVs only)
Rules B225 to B233 of the shared standard. One second on a Continue watching card, and its film plays behind the page for 30 s, once.
- **Never HDR or Dolby Vision**, so that the TV doesn't change its picture or say so, and nothing is converted (B227). `previewFile` takes
  the file that was left if it isn't above 1080p; else another of the same film or episode: one of 1080p (the user's language first, then the
  smallest), else the lightest, and one above 1080p only if there is nothing lighter. With none, the artwork stays. Another file must be the
  same cut: one whose header says a length more than 60 s away from the left one's is closed and the next is tried, in the same 10 s
  (`otherCut`; lengths are remembered until the app starts anew). One in 3D only if there is no other (B328)
  nor of a provider that is off: for a title left on one (F7), the file that OK would play from a provider that is on takes the place of the
  one left, and the same rule goes on from there (`choose`).
- **Another file from Usenet comes last** (B228), even after one above 1080p. Origin is only asked for its files when no other will do, or
  when what was left is a release of its own that nothing is known about.
- The file's own header has the last word, read before anything is decoded (`normalPicture`); HDR that only the decoder tells is stopped
  before its first frame (`PreviewVideoRenderer`). One that turns out not to fit, or that needs extraction, isn't chosen again until the app
  starts anew: coming back to the card tries the next.
- Why HDR isn't brought down to normal picture (tried on a TV box): on the GPU most frames are dropped at 4K, and its decoder
  can't do it.
- **Sound always decoded and in two channels** (`ReplayerRenderersFactory(stereo = true)`), so a sound bar isn't told of a new format.
  The mix is B643's, with its limiter (`StereoMixer`).
- A light ExoPlayer of its own: no session, no position saved, and only the picture and sound renderers. It reads up to 50 s
  ahead and never holds more than 24 MB; its Usenet stream works with 8 MB of parts (`PreviewBuffer`). The film's own are `ReadAhead`. It is released before OK opens the real file.
- It stops on moving, on leaving the rows, and whenever the window loses the focus (a dialog, the screensaver). After a film closes it
  waits for an arrow of the remote (`HomePreview.moved`).
- `UserPrefs.preview` (Settings → Playback and the phone page), on by default on every TV.
- **Memory is looked at each time** (B233, `player/PreviewMemory.kt`): it doesn't start with less than 300 MB free (`PREVIEW_START_BYTES`) or while
  Android says that memory is low, and one that is playing stops under 150 MB (`PREVIEW_STOP_BYTES`, read each second), when Android says
  so or when it asks for memory back. A TV box kept 630 MB or more free; its free figure moves by up to 100 MB by itself.
  A debug build logs what is free before it starts, 5 s into it and after it stops, and what the app itself holds then (native and Java heap, and at 5 s its PSS): the rest is the system's, decoders above all.
- A `SurfaceView` added to a page that stands still gets no surface until the window next draws: the view asks for that itself. Without
  it there was sound and no picture from the second time on.
- **It fills the screen** (B225): the view covers it by the picture's shape, pixels that aren't square included. Black bars that are part of the picture
  are looked for in four small copies of it (`PreviewShape.kt`), half a second in which the artwork still hides it, and fall outside by laying the view
  out larger. Only what is black in all of them, alike on both sides and no more than a film's shape needs, is a bar; when in doubt there are none.
  What was found is remembered until the app starts anew. The player proper doesn't do it.
- A file of the user's servers that is of no title previews like any other (B909). A kept link that has died is asked for again once, in the same 10 s (B809).
- Why there was none, and in a debug build which file was shown and how many frames were drawn and dropped: `adb logcat -s replayer.preview`.

## Opening (`ui/Intro.kt`, `player/Opening.kt`)
The logo lights up, on a TV with a sound and on phones and tablets in silence, and holds until Home can be seen. The same as on the LG (replayer-webos, `screens/src/intro.rs`): logo, name, movement, timing and sounds, in the logo's own violet and mint whatever the theme.
- **The logo** is the launcher icon's (`drawable/ic_launcher_foreground.xml`), 200 across: its ring goes round from three o'clock until the chord, where the arrow and the
  triangle pop in. **The name** is `drawable/wordmark.xml`: the LG's Roboto at weight 900, as outlines, so that a device with another font shows the same.
  The TV's banner has both, and a development build a white band with DEV in black over them, as on the LG (`src/dev/res`).
- **When:** the first time the activity opens in a process. Not on coming back, nor from a card of the TV's home screen (one pressed meanwhile
  ends it). Leaving the app ends it too, unless its sound hadn't begun (below).
- **Timing**, from when the logo lights up: every sound lands on its last chord at 1.95 s, where the arrow and the triangle pop in; the name follows; nothing moves from
  2.45 s. It goes at 2.55 s if Home is ready or there is no catalog to wait for (standard B160), and at 5.7 s whatever happens, in a fade of 0.7 s. Before that the logo rests, barely lit, until three
  frames have come steadily (0.25 s at least) and then, for 1 s at most, until the sound has begun (B165): 2.5 s in all at most.
- **Nothing waits for it:** the catalog opens and Home reads its rows and loads its posters behind. Only building the rows waits until the logo is
  still (`Intro.moving`), as it would make the logo stumble. Ready (`Intro.homeReady`) is the first two rows built with their posters and the
  background; without a catalog there is nothing to wait for.
- **It can't be skipped**: that time is for getting Home ready. Keys and touches do nothing, and a key still held as it goes never reaches Home.
  The volume works, and Back leaves the app.
- While it covers the page (`Intro.covers`) there are no dialogs, no preview, no tabs built ahead, and the screen reader only finds the logo. Home does
  take the focus, so that it has it when it is seen.
- With Android's animations off the logo is whole from the start and goes at once; the sound and the hold stay.
- **Sounds:** the LG's own files (`assets/openings`, FLAC, made by its `openings.py`), in stereo, at a fifth of the volume: a cue,
  not a fanfare. Where the output takes surround as PCM, its `-surround.mka` instead (7.1, made as soft; folded to 5.1 where that is all it takes), and stereo again if that fails. They lower other apps' sound instead of ending it, and stop when a film or a preview begins.
  Left before any of it was played, as when a TV that wakes changes its input, the logo's time goes on counting: back within it, the sound plays from its beginning; later there
  is neither logo nor sound (B165). Android doesn't tell whether a sound bar is ready, so the sound is always played: without a cable
  (`ACTION_HDMI_AUDIO_PLUG` 0) HDMI is no longer an output and the sound goes elsewhere, which says nothing of a bar. What happened each time: `adb logcat -s replayer.opening`.
  `UserPrefs.opening`: *Soft* by default, *Random* draws one each time, *No sound* keeps the animation. Settings → Interface, where choosing
  one plays it, and the phone page, where it doesn't.
- **A sound nobody heard:** each one leaves a line, also in a release: `adb logcat -d -v time -s replayer.opening`. What the device could sound through
  before and after (volume, HDMI audio plug and its channels, where media goes, of which outputs), and each step in ms from asking. "focus
  refused", "focus lost", "stopped" or an error: the app never played it whole. "sounding" and "ended" with the whole length played: it was lost beyond
  the app. The log is kept until it fills up or the device restarts: `adb logcat -G 16M` makes it last longer, until the next restart.

## Watched and Continue watching
- A card whose saved place is 0 (the next episode) shows neither bar nor time (B210).
- On a TV, OK on a Continue watching card goes on with the film (B210), with or without the preview. Its page is the first action of the
  card's menu, "Open title page" (B217). By touch, a tap opens the page.
- A card whose provider is switched off (F7, `goOnElsewhere`) plays the best file of a provider that is on, if one has the title, which is
  looked up by type and TMDB id (`CatalogRepository.lookUp`). The header of that file says how long it is: within 60 seconds of the one left, it
  goes on from there; else the player asks. By touch, a tap opens the page here too. If none has it, the player says that the provider is off.
- A title is told apart by its TMDB id, or without one by its name and year (`titleKey`, `CatalogRepository.find`). Replayer for LG saves the same keys.
- Marking a whole series asks first (`rememberWatchedToggle`): undoing it doesn't bring back which episodes were watched.
- Watched = past 90 % of the runtime, or marked by hand. A file that doesn't say its length is watched when it plays to its end (B681). Marking takes the title (a series: all its resume points)
  out of Continue watching. A finished episode leaves the next one there at its start (`Library.upNext`, position 0,
  no resume question), and the series page's Play starts the episode Continue watching shows.
- An episode that starts by itself after the one before (at its end, or "Play now" on the next-episode card) never
  shows the resume question and starts at 0:00, even if it had a resume point (`Route.Play.fromStart`, `startPosition`;
  B601, B665). That point is not deleted: it is replaced as this playback goes on, as for any other. An episode chosen
  by hand still asks.
- "Remove from Continue watching" forgets the resume point (a series: every episode's, or an older one would take its
  place) and leaves the watched marks alone.

## Text fields
Use `TextInput` (Components.kt), never a bare Material text field: with a D-pad, focus rings the field and OK opens the
keyboard, so moving through a form never pops it up; D-pad Up/Down always leave it. A field entered by touch keeps the focus when a
physical keyboard takes over. What a field takes (`cleanText`, standard B19; Search and
the phone page too): no control characters, 2048 characters at most, and only digits with `KeyboardType.Number`.
A field is as wide as its card, and the arrows go by the distance between middles, so a form says where they go beside buttons or chips: Down from the
last field to the first button that is on (`onEnter` on their group), and to a field between a button and chips from both (`ServerForm`).
A row of chips (`Chips`, the sections of Settings, the seasons) is entered from above or below on the chosen one, or on the first if none is (standard B416):
`SelectChip` tells its `Choices` whether it is chosen. Settings' sections also open once the focus has rested on one for `SECTION_REST_MS` (B402), so the menu
leads to the open one too. In a form the row is as wide as the fields (`Chips(Modifier.fillMaxWidth())`), or the arrows would skip it.
A row of filters, where any number may be on, is entered on its first: `Choices(filters = true)` for a file list's, `rememberToFilters` for the lazy
ones over the grids and Search. A row of choices isn't lazy, or the chosen chip might not be there to take the focus. A `SettingRow` is a focus group as wide as the page, so Up and Down stop at
every one in order. A page that scrolls over fixed buttons (the first setup) has its `focusGroup` before its `verticalScroll`: after it, the group is as tall as
its content, reaches below the buttons, and Up from them finds nothing.

## States
`LoadingView`, `ErrorView` (with Retry when it helps), `EmptyView`.

## TV
- What counts as a TV (`isTv`, `ui/Device.kt`): Android's TV mode, a TV feature (Leanback, Fire TV), or no touchscreen connected, for the
  boxes that run a tablet's Android and never say they are TVs. Settings → Interface (and the phone page) overrides it. Always ask `isTv()`.
- The interface is fitted to 960 dp of width, a TV's own, because those boxes have other densities.
- The whole interface is drawn at `Tokens.TV_SCALE` (0.9) through `LocalDensity`; type is `TvTypography` (LG's scale / 2).
- Overscan: `overscanH` 48 dp / `overscanV` 27 dp. One margin, `Specs.NavBar.margin`, from the screen edge to the rail, from
  the rail to the content and from the content to the right edge (`Specs.NavBar.contentStart`, `Modifier.tvEndMargins()`). Both leave
  out `s1`, which every screen adds itself (room for the focus glow): cards, chips and fields all start on the posters'
  line. Home's backdrop and rows run under the rail and to the right edge. Tabs in `backdropTabs` sit over `HomeBackdrop` (dim 0.5,
  Home 0), the others over `screenGlow`.
- Title page: a fixed details column on the left, sources and season chips on the right.
- Player controls mirror Replayer for LG's (`player/PlayerControls.kt`); keys reach the player through `PlayerKeys`.

## Player
- Keys: the player takes only the D-pad, OK, Back and media keys (`PLAYER_KEYS`); volume and mute go to the system.
  Touch: the seek bar is dragged or tapped (44 dp tall hit area). The back gesture (predictive back, Android 16+, never
  a key event) closes an open player menu through a `BackHandler`.
- Until the first picture, Rewind, Forward and the seek bar do nothing, nor do seeks through the MediaSession (headset, Assistant): where it starts doesn't move (B649).
- An audio or subtitles row adds the track's own name unless it already has that exact text (B633).
- On-screen Back button (first in the button row, or beside the title upright): phones and tablets only. TV has none, as Google's TV guidelines ask: the
  remote's Back key closes the menu, then hides the controls, then leaves.
- Button row: a phone held upright has two, playback above and subtitles, audio, speed, fit, volume boost and info below, with Back beside the
  title; landscape, tablet and TV have one. The system's bars are hidden while the player is open (not on TV).
  There, picture mode and volume boost are icons: one per mode (`FitScreen`, `ZoomOutMap`, `Theaters`, `Expand`), and
  `VolumeUp`, `accentText` above 100 %. An icon that stands for a value (`ControlButton(showLabel = true)`) draws it
  above the button while focused and for 2 s after a tap, taking no room in the row, and has it as its content
  description. Disabled, it still takes focus, so the remote can read why. Speed stays text.
  Speed isn't there while the sound goes out untouched (B651, `speedOffered`), known once the output is set up. It plays at 1× then, and what was
  picked comes back with a decoded track (`HoldSpeed`; ExoPlayer drops it by itself and wouldn't); MPV decodes everything, so it always has it.
  A film starts at 1×, an episode at the last speed picked in its series (`SeriesTracks.speed`).
  The info panel has one column there too.
- Info panel on a phone (shorter side < 600 dp, either orientation): mostly opaque (`infoPanelBackgroundPhone`, the
  rail pill's fill) because it sits over a small, often bright picture. Tablet and TV keep the
  translucent one.
- The title row and the side sheets (audio, subtitles, style) start below the status bar on phones and tablets, read
  from `WindowInsets.statusBars` as `App.kt` does (`playerTopInset`); on TV the margin is `overscanV`.
- Picture (`player/VideoFit.kt`): Fit, Zoom, Cinema, Stretch, cycled by one button. Media3's content frame always lays
  out with FIT and each mode is a centred scale of it (`videoScale`, unit-tested): Zoom fills the screen keeping
  proportions, Cinema crops the black bars of a 2.39:1 film baked into a 16:9 file (×1.33 on a 16:9 screen), Stretch
  distorts. Many files are 16:9 with the bars in the picture, so on a 16:9 TV only Cinema changes anything. The
  subtitles sit inside that frame, so they get the inverse scale: they always stay in the fitted box, on screen.
  On MPV (`mpvFitProperties`) the same four modes map to `keepaspect`/`panscan`/`video-zoom`; Cinema is a fixed
  ×1.344 zoom (2.39 ÷ 16/9), identical to ExoPlayer's on a 16:9 screen and close on wider phone screens.
- Audio: the player takes audio focus (Media3 `setAudioAttributes(…, true)`), pauses when headphones are unplugged,
  and pauses when the app stops (home, another app, screen off). Nothing plays in the background, and the decoders are let go
  meanwhile on both engines (`letGo`, `takeBack`: loaded again on coming back, paused at the same place). A paused film that kept them while YouTube
  played took a TV box's whole codec service down at its next seek (`DEAD_OBJECT`, 4 times of 4; never in 60 seeks without leaving). A decoder lost while
  playing is made again once, in silence; mpv would go on in software by itself, so its `hwdec-current` is followed (`MpvDecoder`), and only a
  second loss of a film that software can follow (1080p or less) is left to it.
- Screen saver: the device's own. The screen is kept on only while a film plays or loads (`keepsScreenOn`); paused, and
  in the menus, the device's timeout runs. "Stay awake" in Android's developer options stops it in every app: check that first.
- MediaSession (`player/PlayerSession.kt`): wraps the active engine's `Player` (ExoPlayer or `MpvPlayer`; a fallback
  to the other engine recreates it), published while the player is on screen and released with it; no
  `MediaSessionService`, no notification, nothing in the background. Metadata is catalog text only (title; `SxxEyy`
  for an episode, else the year) and a TMDB backdrop (poster if none) loaded through Coil; never the file's URL
  (`mediaId` is the library key). Controllers get transport commands only (play/pause, seek, ±10 s like the buttons):
  no stop, no media item change, no volume. They act on the same player, so resume points and pause-on-stop hold.
  Media keys in `MEDIA_KEYS` are taken by `PlayerControls` on press *and* release, so they never also reach the
  session; other media keys (headset hook) go to the session.
- Controls are composed once and faded with `graphicsLayer` alpha, never added/removed on show: building them on
  every show cost 20–33 ms frames on a TV box, a visible hitch over the video. Hidden, a transparent layer takes
  taps (show only) and focus is cleared so the next key starts from Play; the time/bar stop updating while hidden.
- Remote, controls hidden: OK plays/pauses; every other D-pad key, Left/Right included, only shows them (no 10 s
  jump: a jump freezes the picture ~350 ms while it decodes). Media fast-forward/rewind keys still jump.

- Audio decoding (`player/AudioDecoding.kt`, ExoPlayer only): Settings → Playback and the phone page, `UserPrefs.audioDecoding`.
  *Automatic* (default): untouched to the output if it takes it, else the device's decoder, else FFmpeg. It passes over
  `OMX.google.*` for Dolby (Android never had one: the box's maker added it, and one is reported to be silent) and any decoder
  found silent. *Device*: never passes one over. *In software*: FFmpeg for all it can decode, and nothing goes out untouched.
  - Decoded sound goes out as PCM with all its channels, on MPV too (standard B642), where the output takes them.
  - Between the two, on ExoPlayer (`player/SurroundConverter.kt`; not on MPV: `docs/differences.md`): where the sound goes by an optical link, or
    HDMI says no more than two channels of PCM and Android doesn't say that 5.1 goes out as it is, surround goes out as Dolby Digital Plus 5.1, or as
    Dolby Digital 5.1 if only that is taken, at 640 kbps. HDMI that doesn't say how many it takes gets PCM. 7.1 is folded as FFmpeg does (sides whole, back −3 dB) under B643's limiter; 88.2 kHz and
    more come down to 44.1 or 48. To the rest of the app it is decoded sound: the level is measured before, and speed and boost stay on offer:
    both act before the encoder (Media3's Sonic; a gain under the limiter), so the format stays. The output plays at 1, and `SurroundConverter` turns its clock into the film's. Never on *In software*. If it can't be (no encoder before Android 8, or the
    output fails with it) it is PCM until the player closes.
    Where only two channels come out and it isn't converted, the app mixes it down itself, with B643's levels and limiter, on every Android
    version (Android's own mix has no limiter, and before 12L is 6 dB lower): `SoundOutput.twoChannels` says where, a phone's speakers and
    headphones included, unless Android makes the sound go around the listener (`Spatializer`). On ExoPlayer `StereoMixer`, inside Media3's
    output, so the level is measured before; on MPV `MPV_STEREO`, also where AudioTrack failed and OpenSL took over, before the level is measured.
  - Found silent (`DecoderRecord`, per decoder **and format**, kept until the firmware changes): 5 s under −80 dBFS from a
    decoder that never gave sound for that format switches to FFmpeg at the same position; it is remembered only if
    FFmpeg then gives sound within 1 s. Otherwise the film was silent there and the next playback uses the device again.
    A track that goes out untouched can't be measured, so it is never judged.
  - "Decode in software", under the tracks in the player's audio menu, is for that title only (a series: all its episodes)
    and remembered with it (`Library.softwareAudioFor`); it never changes the setting.
- Info panel (`player/InfoPanel.kt`, `MpvInfoPanel.kt`; the rows both engines tell alike in `InfoRows.kt`; B675): five sections, one at a time, Summary
  first on every opening (`InfoState` lives as long as the panel is open). The text keeps the size chosen and a long section scrolls. Two columns
  from a panel 900 wide with more than 12 rows: a TV (1002 wide there, at `TV_SCALE`), a tablet or a long phone on its side.
  Opening it hides the controls, which stay hidden, and it has the keys (`infoWithKeys` in `PlayerControls`), but not under the next episode's card.
  Back closes it; by touch, also a tap beside it. At the right of the names, the film's position, with a pause icon while paused. Nothing in it takes the focus.
- Info panel, 3D (`InfoAbout.stereo`, B676): the layout and what is shown, one eye with its size or both, for a film in 3D whose layout is known; nothing for any other.
- Info panel, Bitrate (`player/PictureRate.kt`): the file's average, then the picture's own over the last 10 s and its highest since the start, counted with the
  panel closed too: on ExoPlayer from the size of each picture as it is read, on MPV from its `video-bitrate`.
- Info panel, Audio: say what is measured and what is only asked for. "Sound level" is read from the decoded samples (peak
  of the last 1–2 s, or how long it has been silent), the one row that proves there is sound up to Android. "Sent to
  Android" is the format handed over, not what leaves by HDMI.
- Info panel, File and network (`player/Traffic.kt`): "Needs" is file size ÷ duration, an average (scenes go above it).
  "Speed" is the last second, then the averages of the last 5, 30 and 60 s, "—" until that long has been measured, sampled once a second from the
  start, panel open or not. With the buffer full only what the film uses is downloaded, so those settle at "Needs"; "max."
  (highest 5 s average) shows what the connection has managed.
- Info panel, Start (`player/LoadingStops.kt`): from opening the player to the first picture, the link and the screen's change included but not the time at "Continue watching?", then how many
  times it halted to load and for how long in all, the one going on included. The start, a seek and another track don't count, nor what halts within a
  second of them (MPV goes on after a seek with nothing read ahead); a wait for a fresh link does. Another engine
  counts its stops from zero.
- Info panel, Frames (`player/LostFrames.kt`, both engines): the frames dropped before the picture moves and in the first second after a start, a
  skip, a resume or a stop to load are left out, so more than 0 means frames lost while playing.
- Info panel, Brightness and Mastered at (`player/Light.kt`): what the file says of itself, only if it does. From the container on ExoPlayer,
  so a file that only says it inside its video shows neither. Media3 rounds the mastering screen's black to whole nits, so only its peak
  is shown, and puts 1000 and 200 nits where an MKV says nothing: that very pair is taken as unknown. MPV gives both ends, from
  `video-dec-params`; `video-params` holds its guesses.
- Info panel, Why: also what is lost when sound made of objects is decoded ("Dolby Atmos is lost on the way"). On ExoPlayer
  a TrueHD's Atmos and which DTS-HD it is come from the track's first sample (`player/SoundKind.kt`, MKV and MP4), as in the audio menu; MPV has
  them from FFmpeg. The panel never takes the catalog's word.
- Info panel, sound level: ExoPlayer's is measured on the samples it sends (`SoundMeter`). MPV's comes from FFmpeg's `astats` in its `af`, read
  four times a second while the panel is open; its dropouts from its log, through a client of its own (`native/mpvstream`), as the only other way is to
  copy its warnings, with titles in them, to Android's log. The ones that a start, a seek or a resume gives aren't counted.
- Info panel, a row says nothing rather than zero: dropouts appear once there is one. The subtitles on screen, with their delay, are under Tracks.
- Volume boost: 100 / 125 / 150 % (`player/VolumeBoost.kt`), a volume button in the row that cycles the levels,
  also in Settings → Playback and on the phone page; one global preference (`UserPrefs.volumeBoost`, default 100 %),
  so the player's button changes it too. A platform `LoudnessEnhancer` on the player's audio session (re-attached
  when the session id changes, released with the player); gain = 10·log2(level/100) dB, its limiter keeps peaks.
  MPV plays on an audio session the app makes for it (`audiotrack-session-id`), so the effect is the same one there: mpv's own `volume` isn't
  used, so there is one boost and one limiter for both (standard B652). With mpv's OpenSL ES output, its fallback, there is no session and so no boost.
  It only acts on PCM the app outputs: when the audio sink is configured for an encoded format
  (`AudioRoute.bitstream` on ExoPlayer; MPV decodes everything) the button is disabled
  and its label reads "Vol. passthrough"; if the device refuses the effect it reads "Vol. unavailable". Never shown as active when it can't act.

- Default tracks (`player/DefaultTracks.kt`, both engines), for a file and series with nothing picked by hand: Settings →
  Playback → Audio and subtitles, an ordered list of combinations (`TrackCombo`: audio, "only if it is the original
  language", subtitles or none). By default the audio language without subtitles, then the original version with them.
  1. The first combination the file has whole plays; else the first whose audio it has; else the original language; else the
     file's default. Never a commentary, by the file's own marks or the track's name (standard B639; Media3 skips an MKV's, so
     `player/MatroskaMarks.kt` reads them). Then `preferBitstream`, within that language.
  2. A combination without subtitles shows the audio's forced ones (`forcedSubtitles`, on by default). When the wanted
     subtitles are missing: the first the file has of any combination (those for the hard of hearing last), then the
     other Spanish, else none.
  3. Changing the audio in the player applies 2 again, until subtitles are picked by hand for that file or its series.
  The original language comes from TMDB (the user's key); unknown, "original" combinations don't count. The Play button ranks
  files by the same list (`SourcePicker`). Spanish is two languages, `es` (Spain) and `es-419` (Latin America, flag of
  Mexico, "LAT" in subtitle lists): the tag's region or the track's name tells them apart (`SourceInfo.trackLanguage`), and
  Spanish that doesn't say is Spain's. A file that labels no audio at all counts as Spanish, as when picking the file.
- A language's name (B633), in the player's audio and subtitles menus, the info panel, the combinations in Settings and the
  phone page: one function, `languageName` (`ui/Languages.kt`). In the app's language (`appLanguage`), not the device's,
  with a capital. The system's name for it, except the ones with variants, which are texts of the app and carry their region:
  "Spanish (Spain)" (`es`, alone or of a country outside America), "Spanish (Latin America)" (`es-419`, of an American
  country, or so called by the track's own name, as when it is chosen: F114), "Portuguese (Portugal)" (`pt`), "Portuguese (Brazil)", "Chinese (Simplified)" and "Chinese (Traditional)" by script
  or region; a Chinese that says neither is "Chinese". Three-letter codes give the same name as two-letter ones; a code
  nobody has a name for is shown as it is.
- Subtitle delay: a row at the bottom of the player's subtitles menu (label and value, −/+ buttons in 100 ms steps,
  Reset; ±30 s; `+0.3 s` = subtitles show later). Remembered per file with the track pick (`TrackPick`);
  a series also remembers the last audio and subtitle pick (`SeriesTracks`: language, forced, label) and the last speed
  for its other episodes, never the delay. Done by
  `player/SubtitleDelay.kt`, which renders Media3's text renderer and libass's renderer at a shifted stream position
  (renderer time minus the stream offset): it covers every kind they handle (embedded and sideloaded text, SSA/ASS,
  bitmap PGS/DVB). On MPV, `sub-delay`. Within a second of the end it is
  not shifted, or the player would never end.

- Engines: ExoPlayer (default) or MPV (always labelled "MPV (experimental)" where it is chosen), Settings → Playback → Player engine (also on the phone page; both hide it below Android 8, which MPV needs). The controls,
  menus, info panel layout and keys are the same on both; the info panel's Video section names the engine in use.
  Its channel row adds "→ stereo" when surround is playing and HDMI only takes 2 channels at that moment;
  nothing else warns. Mixed down for anything else, it says that two channels are sent.
  If the chosen engine fails before playback starts, for a reason other than the link, the other engine tries once
  from the same position, silently. A video format the device can't decode counts as such a failure on both, which
  would otherwise play the sound alone. From ExoPlayer there is no second try above 1080p, since MPV would have to decode it in software
  and hangs. With no engine left, or once playing, the error says so and offers Files. MPV tells it by deselecting the video, or by starting the
  sound with no picture decoded (`mpvLostPicture`), as its tracks are once the file is loaded: before, it has selected none (`MpvTrackList`).
  It isn't ready until it has started (`mpvReady`), so a decoder that gives nothing is still a failure before playback starts.
- **HDR rule** (`player/EngineChoice.kt`, no setting): HDR10/HDR10+/HLG/Dolby Vision always play on ExoPlayer,
  because MPV renders through OpenGL and tone-maps to SDR (and only ExoPlayer converts DV profile 7). Decided before
  starting from the catalog's `Source.hdr` (carried in `PlayRequest.hdr`); when the catalog doesn't say (Continue
  watching, untagged files), MPV reads its decoded `video-params/gamma` and hands `pq`/`hlg` streams to ExoPlayer at
  the same position. If ExoPlayer then can't start the file, MPV is the fallback anyway (tone-mapped beats nothing).
  Either switch keeps the position, tracks, subtitle delay, boost, picture mode, speed and the info panel; an HDR
  handover also stays paused if it was. The new engine gets its own MediaSession and MPV's stream is closed.
  The Engine row says why: "ExoPlayer 1.x (HDR: always ExoPlayer)", "MPV … (the other engine could not start this file)".

- **Screen refresh rate** (`player/FrameRate.kt`, `UserPrefs.matchFrameRate`, Settings → Playback and the phone page,
  TVs only, **off by default**: the TV goes black 1–2 s per switch). On, the screen runs at the video's rate:
  - Which mode: same resolution always; the current one if the video already fits it (30 fps at 60 Hz stays), else the
    exact rate, else its lowest whole multiple (25 → 50, 23.976 → 47.952/119.88). 23.976 and 24 are different rates
    (tolerance 0.05 %). Nothing fits: no switch. The rule is `modeFor`, unit-tested.
  - Which rate: the catalog's `mediainfo` `video.fps` (`PlayRequest.fps`); otherwise `player/FrameRateProbe.kt` opens
    the link (or the Usenet file, through the same stream) before the player and reads MKV's DefaultDuration or MP4's average, else measures the first ~4 s of frames
    (at most 8 s or 32 MB). Only standard rates count; anything else plays without switching.
  - When: `ScreenRateGate` in `PlayScreen.kt`, **before any engine is created**, over the title's backdrop. The engine
    starts once Android reports the new mode plus 2 s (Android's advice; HDMI audio may be away until then), or after
    5 s without a switch, and then the request is withdrawn. So the rule is the same for both engines and an engine
    handover keeps the mode. OK or a media key pauses meanwhile and leaving the app too: the video starts paused.
  - Back to the original: when the player route closes (Back, the end of autoplay, leaving an error screen) and while
    the app is in the background (asked again on return, paused). The next episode replaces the route without closing
    it, so the same rate doesn't switch again; an unknown or unmatched one goes back to the original first.
  - `preferredDisplayModeId`, not `Surface.setFrameRate`: Android recommends it when a heavy (HDMI) switch is wanted;
    `setFrameRate` only does those if the user also turned on the system's "Match content frame rate", and needs an
    engine's surface. With the setting on, Media3's own `setFrameRate` is turned off so they can't disagree.
  - Log: `adb logcat -s replayer.display`; the info panel's Screen mode row shows the one in use.

- **Screen resolution** (`UserPrefs.matchResolution`, same places, TVs only, **off by default**): a video that fits in
  1920x1080 (720p and SD too) goes out at 1080p, so the TV upscales it. Same gate, same single switch as the refresh rate,
  and it works without it (then the rate stays the nearest to the screen's own). The size is read from the file by the
  same probe, never from the catalog's label. 4K, an unknown size, or a screen at 1080p or less: no change. Rule: `sizedMode`.
- MPV draws at its surface's size, and a TV lays the app out at 1080p, so `MpvEngine` gives a video larger than
  that a surface of the screen's real pixels, and a smaller one none (enlarged by mpv to 4K, 1080p fell to 8 a second). Measured on a TV box: 4K at 24 fps drops nothing; at 60 fps it shows about 27 (15 on a 1080p surface). ExoPlayer needs nothing: the decoder's own buffers go to the screen.
- Subtitle style: Replayer for LG's options and defaults (size 50-200 %, font, text colour and opacity, box colour and
  opacity; 100 %, default font, white, black at 50 %), `data/SubtitleStyle.kt`, stored by `UserPrefs.subtitleStyle`.
  The editor (`ui/SubtitleStyleEditor.kt`: one step cell per option, Reset) is 3 rows of 2 from
  560 dp (on TV Left/Right move between columns; OK opens a cell, which then shows its arrows, Left/Right change the value and
  OK or Back closes it) and one column
  below that and in the player's sheet (Left/Right or the arrows step). It is shown in
  Settings → Subtitles (`SubtitleStyleSettings()`, with a sample line) and in the player's subtitles menu under
  "Style" (compact, no sample: the video behind shows the change). Each engine's `Video` (`player/Engine.kt`) applies it.
  No "system style" option: the app never read the system CaptionManager.
- **Subtitle style rule, both engines** (one `SubtitleStyle`, no per-engine settings): plain-text subtitles (SRT,
  WebVTT, unstyled text tracks) take every option: size, font, text colour and opacity, box colour and opacity, and
  they rise above the controls while those are shown. **SSA/ASS keep the file's own styles** (fonts, colours,
  positions, karaoke and effects) and take only the user's size, as a scale. Bitmap subtitles (PGS, VobSub) are
  pictures and keep the file's look. On MPV this is `sub-ass-override=scale` (`player/MpvOptions.kt`, mapping
  below); on ExoPlayer, libass inside Media3 (next item). The setting "ASS/SSA subtitles: keep the file's own style"
  (`UserPrefs.assFileStyle`, default on) applies to both engines: off, ASS/SSA take the user's whole style (ExoPlayer:
  Media3 flattens them to plain text; MPV: `sub-ass-override=force`).
  **Marks inside SRT** (B647): the app cleans each cue before Media3's parser sees it (`player/PlainSubtitles.kt`): italics, bold and
  `{\an1}` to `{\an9}` stay, the four entities become their signs, the rest goes. A file's own colours, font and size (WebVTT, MP4 text) are taken
  off as well (B655). Besides the tracks inside the film, the
  subtitle files beside a video of the user's own servers are offered (standard B907). On MPV the app draws the plain tracks itself, with Media3's `SubtitleView` over the picture: mpv's own drawing is off (`sub-visibility`),
  each line comes from `sub-text/ass-full` with mpv's timing and delay, is cleaned the same way and gets the same style and place (`MpvPlayer.plainCues`). The
  app's own FFmpeg keeps `{\i1}` and `{\b1}` until then (`native/ffmpeg/italics.patch`). ASS/SSA and pictures stay mpv's.
  MPV mapping, for what mpv draws: size → `sub-scale` (size/100) over `sub-font-size` 38 (Media3's 0.0533 of a 720-px-high window);
  font → `sub-font` with the matching system font linked for libass (`MpvFonts`; Roboto when the device lacks it);
  text colour/opacity → `sub-color` `#AARRGGBB`; box → `sub-border-style=background-box` + `sub-back-color`, no
  outline or shadow (ExoPlayer's `EDGE_TYPE_NONE`); position → `sub-margin-y` 8 % / 30 % of the height
  (ExoPlayer's bottom padding fractions); delay → `sub-delay` (same sign: + shows later).
- Styled ASS/SSA (`player/StyledSubtitles.kt`, peerless2012's ass-media over libass). The rule, like mpv's
  `sub-ass-override` (ExoPlayer side of the rule above): **ASS/SSA keep the file's own styling by default**; Settings → Subtitles → "ASS/SSA subtitles:
  keep the file's own style" (`UserPrefs.assFileStyle`, also on the phone page) turned off draws them as plain text in
  the user's style, through Media3 as before. Read when a player opens (takes effect on the next video). SRT and other
  plain text always use the user's style.
  - Mapping of the user's settings to libass: size (50–200 %) → libass font scale (live, also from the player's menu);
    subtitle delay → the libass renderer gets the same shifted position as the text renderer; text colour/opacity, box
    colour/opacity and font **do not apply** (the file decides); the controls lifting subtitles while visible does not
    apply either (the file positions its lines).
  - Only embedded MKV tracks go to libass (what the catalog serves); Media3's text renderer gets no cues for them, so
    nothing is drawn twice. Fonts attached to the MKV (`font/*`, `application/x-truetype-font`…) are loaded into
    libass; when the file names a font it doesn't carry, Fontconfig picks from `/system/fonts` (`sans-serif`
    default; Roboto/Noto cover Latin and accents, Noto CJK where the device has it). Attachments placed after the
    clusters (rare) are not read.
  - Rendering: the OpenGL overlay, a `TextureView` (`AssSubtitleView`) added inside Media3's `SubtitleView` (inside the
    `AspectRatioFrameLayout` content frame, so it covers exactly the visible video rectangle). With Zoom/Cinema/Stretch
    the overlay cancels the `SubtitleView`'s inverse scale (`applyFit` in `Engine.kt`), so libass lines and signs scale
    and crop with the picture they are positioned in, while Media3's own cues stay in the fitted box. The overlay is sized
    to that view and capped at 1920×1080 pixels; libass and GL drawing run on the overlay's own thread, about every third render tick,
    never on the UI thread. The fontconfig scan of the system fonts runs once per player, on the loading thread,
    when the first ASS track is found.
  - Safeguard: if the native library doesn't load, the player keeps Media3's plain SSA rendering.
  - Release builds: `app/proguard-rules.pro` keeps the two private `MatroskaExtractor` fields ass-media reads by
    reflection.

## My List (B380)

Movies, Series and My List share the bar and focus handling in `BrowseGrid`. My List keeps the order from
`Library.myList()` until another order is chosen. Its genres and year ranges come from the whole saved list,
including titles no longer in the catalog. Only local facts count. Each tab owns its grid, focus and choices (B110).

## Wide-screen grid tabs

Movies, Series, My List and Search span the full width: the tab adds no side or bottom padding, and the grid and its
bar apply `LocalContentStart` / `LocalContentEnd` themselves, so the fade bar bleeds to the screen edges instead of
showing as a box.

## TV home screen

`work/HomeRows.kt`, through Android's TV provider (no library; the platform's `TvContract`). TVs with Android 8 or later.
- **Continue watching goes to the system's own row** (Watch Next: "Play Next"), up to 20 titles, one per series, with the
  position. **Replayer's one row holds recommendations** ("Recommended"): the catalog's popular films and series by turns,
  without what is being watched or has been watched. Not personalised. The two never repeat each other.
- Published when the app leaves the screen, and after the daily background sync. Only cards that changed are touched.
- A card opens its title page, as Home's do. It replaces whatever the app had open; Back goes to Home.
- What the user removes there is respected (launchers hide the card or delete it, so the app remembers what it published): a Continue watching card comes back only when that title is played again, a
  recommendation not while it is still recommended, and Replayer's row is never asked for a second time.
- No setting in Replayer: the launcher's own "Customize channels" turns the rows on and off.
- **Limits.** Google TV's home (checked on Android 14) accepts the cards and shows neither row:
  its Continue watching is for apps approved by Google, and it leaves Replayer's row hidden. The app can't detect that. It
  publishes there too, for other launchers that read the same data (not tested). The Android TV home (emulator) shows
  both. Before Android 8 there are no such rows, and Fire TV is not tested. Google drops Watch Next on Google TV in the second half of 2027
  for its Engage SDK, which needs Google's approval and is a proprietary library (a licence question for a GPL app).

## Addons of Stremio's protocol (`addon/`, standard B940 to B961, F160 to F175)

`Addons` has their list, their files and their state; `AddonTitles` what they list (`addons.sqlite`); `AddonClient` is all that is ever asked: manifest, lists, details and files.

- **An answer may be hostile** (F175): `jsonOf` reads only strict JSON (`StrictJson.kt`), as the system's reader takes much more, and each text is cut before anything looks for
  something in it, so no expression may be one that goes back over a text. An addon leads into the home network only if it is there (`isAtHome`, asked before each connection), and mpv
  opens nothing that a file names (`access-references=no`).
- **One more provider:** `CatalogRepository` joins their titles as it joins Origin's. Their lists have no name or order that can be trusted, so all of a type
  make one, by turns, and only "Popular" and Random have it.
- **Files are asked for one title at a time**: a film's and those of the episode that Play takes as the page opens, each other episode's when it is
  opened (B333), never by resting on it: a mouse leaves nothing focused. `Addons.revision` goes up as each answers. A late Play takes the focus only where the page itself had put it.
- **With `UserPrefs.addonAhead` off, nothing of theirs is opened before Play** (B811, B812): no header, no link got ready, no preview. On, as it is by default, never a
  file that its addon says isn't ready. `Addons.mayAhead` says which, and `askAhead` looks again just before asking. A row says what the file's name says, and what
  the addon does of the service behind it and whether it is ready (F168).
- **An id of the addon's own** (F166) is placed by its name and year, on TMDB (`AddonTitles.place`): one film or series alone with both, or the title is left out.
  Its files are asked of that addon by that id, and of the others by TMDB's or IMDb's, as any title's.
- **Pictures** are TMDB's only (standard F167): `cards` joins those kept in `pictures`, and a card without any asks `CatalogRepository.pictured` while it is
  composed (`pictured` in `ui/Components.kt`), 4 at a time. Without a TMDB key it stays with its name.
- **Their links are played as given**, never through a debrid service (`Playback.resolve`), by `AddonDataSource` on both engines: https all the way, 5 redirects,
  and the file's own headers only to the host and port of its link.
- **A link may open something else**, such as a service's notice: what isn't as long as the addon says, give or take 1 %, plays, but leaves nothing (F168): no facts, parts
  on disk, link, resume point or watched mark, and nothing follows it. `AddonDataSource` looks at the length (`AddonLink.isAnother`); facts kept before that count no longer (`FileFacts.measured`).
- **What they answered about a title's files** is kept for a day (`KeptLists`, F171, sealed as keys are): `Addons.ask` shows it first, with "Looking" under it, and the new
  list takes its place. Nothing is opened from it: `Addons.file` waits for the addon's answer. A series shows it as each episode is opened.
- **Where a link led** is kept with it (`KeptLinks.led`, F143) and tried before it, with none of the addon's headers; `Playback.forget` drops the one last given alone.
- **A file goes by** `addon:<addon's id>/<hash>` everywhere. Its link is asked for again by the title it was left as (`Addons.note`). An episode after this one that nobody was asked
  about yet is `addon:` alone (`Addons.UNASKED`) until the last 2 minutes, when its list is asked for (B663).
- **A request made for them** says who the app is (`USER_AGENT` in `net/Http.kt`, F173), as all of the app's do; only a file's own headers can say something else.
- **A refused key** (B449) is noted by whatever request met it (`data/Refusals.kt`, in memory, also Origin's) and said on the row; nothing is asked for it.
- **Search** asks those that offer one 500 ms after the last letter (`CatalogRepository.seek`); what comes late joins without moving the focus.
- **More on TMDB** (B358): with a TMDB key and an addon that gives files, Search asks TMDB too (`seekTmdb`, `more`), and what no provider had goes last, films and series
  by how known they are, under a heading across the grid (a null in `TitleGrid`'s items). Such a title is only in memory (`sought`) and in no row or grid; one saved in My List or left half
  seen is taken from there (`find`), so a title whose provider went away also opens and has its files asked for.

## Settings

Without any provider, the screens that need a catalog show "Add addon" (Settings → Addons with its form open) and, on
TV, "Configure from phone" (`FirstAddon`). The first provider ever added asks to accept a notice that catalogs are third
parties' (`CatalogNotice`, `UserPrefs.catalogNotice`).

One titled section per topic (Interface: the language, the text size, a TV's opening sound and the interface mode as rows of one block, then the themes; Playback, Subtitles, Addons (`AddonSettings.kt`, standard B940 to B945: a row per addon with chips only, never chips mixed with buttons; "Add addon" opens one form, which asks the kind first and then only what that kind needs; a new kind goes there, never in its own section; removing any asks first), one per debrid account (all on the "Content providers" tab, also a new service's),
then the version line), each a title and help above a hairline card (`SettingsSection`) whose rows are
`SettingRow`: label and help left, control right (`Chips` of `SelectChip`, a button), stacked when the row is narrower
than 560 dp or the control in one line would leave the name less than a third of it. What a check or a save answered goes under the row or
form it is about and stays, never in a toast or a snackbar (B408); why an update of the catalog failed stands after its date (`CatalogStore.failure`, stored) until one works: `error` colour if asked for by hand, secondary if it began by itself (B157). A chip holds a short value (a few words); any explanation goes in the row's help, because a long chip
squeezes the label. Rows are `s2` apart, the items of one list
(combinations, logos' languages, servers, folders: `SettingList`) `s1` (B403). An ordered list (`TrackCombos`) is a title row with its add button on the right, which opens the
choices below it, then a row per item with ↑, ↓ and Remove; controls stay on the right, because a remote's Down skips one
on the left. Text fields sit full width in the card (they are `surface`, the card is outlined, not filled, so they
stay visible). On tablets and TV the cards run from the rail to the right margin, like the tabs above them; phones use the `s2`
margin. The list fills the screen and takes the bars' heights as content padding (`LocalStatusInset` on top, pill +
`LocalNavInset` at the bottom on phones), so it scrolls under the fade bars and the last row clears the pill.
Dates (`dayText`, B485d) are in the app's language, never the device's: "27 dic 2026", "Dec 27, 2026", "hoy", "ayer". Three are shown: when a folder of
the catalog was last explored and when Nebula's was last updated, with its titles (B408; both also on the phone page; Origin is asked each time, so it has no
such date), and, with its time and never as "hoy", when Replayer last closed by itself (`ClosingDialog`).
Sizes on disk (`diskAmount`, B32), the limits too, count in 1024s: whole KB below 1000, whole MB below 1000, then GB with a decimal unless it is 0. An empty file has none; an empty kind of what is kept is 0 KB.

**What is typed and not saved** (standard B409), and the result of a check, stays while the app is open, also after a visit to another tab; opening
another section clears it. It lives only in the composition (`remember`, never `rememberSaveable`, which Android may write to disk: some of it is
keys). A phone's section stays composed, hidden, behind the list of sections.

**About**: while the previous Replayer is installed with nothing left to give (`Handover.spent`, F149), its uninstall button stands under `setup_again`.

**About** (B490): each part in the APK has its name, its authors, `licence · source` and "Read the licence", which opens the text whole
(`LicenceDialog`): Up and Down scroll it by half a window, Back or Close leaves.
Above them, on every device and with or without a key, TMDB's logo and `tmdb_notice` (B987), and nowhere else. The logo (`drawable/tmdb.xml`) is TMDB's own file: its shape
and colours are never changed, in any theme, and it is no taller than the letters of the version line. Under it, in a build that has Trakt, `trakt_notice` (B1006).

**Trakt** (`ui/TraktSection.kt`, B993 to B997): one block after TMDB's, whatever is asked for at the moment. What had the focus goes with its state, so what takes its
place has it. Everything else about Trakt is in `docs/trakt.md`.

**Checking a service** (`KeySection`, `ServiceCheckState` in `ui/Settings.kt`): every service with a key or a login has a
"Check" button, and its answer is one line under it: plain when it works, `error` colour otherwise. Saving a key asks
first: refused, it stays in the field and is not saved; no clear answer, it is saved and the line says so. Nebula has
no button: Update already asks it.

## First setup (`ui/Setup.kt`, standard B980 to B986, F174)
A few pages over Home the first time, while nothing of the person's is here (`setupDue`, asked by `MainActivity`): the previous Replayer's if it can be offered, a welcome (B988), both in two halves (`OpeningPage`, B989) and without the count of steps, Look, Sources,
"Before you press Play" and what is left in Settings. A route (`Route.Setup`), so Home gets ready under it, and the opening covers it.
- **Each control is Settings' own** (`LanguageRow`, `ThemeChoices`, `TextSizeRow`, `OpeningRow`, `PreviewRow`, `PrepareRow`, `AddonAheadRow`) and so are the forms, opened over the
  page: a change is made once. A new page is an entry of `SetupPage`.
- **It is over** (`UserPrefs.setupDone`) when it is finished or skipped, when the previous Replayer's data comes, and as soon as anything of the person's is stored (`SetupOver`); the one on screen stays.
- **The previous Replayer's page** (`SetupPage.PREVIOUS`, B982, F148, F150) is the only place that offers to bring its data. It comes back at every start, alone and with neither the count of pages nor "Skip
  all", for as long as `Handover.offers` says: that app is installed, nothing of the person's is here and nothing was brought. One before 1.0.1
  hands nothing over: the page says to update it, and its main button opens it (`Handover.open`); coming back looks again. Its logo is the opening's (`Logo`), still and in the theme's colours. Something stored during the setup takes it away. `Handover`
  itself refuses to read or take anything over a person's data (`HoldsData`), whoever asks.
- On a TV the phone's page is served for as long as Sources is shown, also while something is added by hand. A development build with test values in `local.properties` has data
  from its first start: there it is seen only from Settings → About.

## Title page

**Phones** (`isPhone()`: shorter side under 600 dp, so also on their side; `PhoneTitle`). Upright, one list from the title to the last
file or episode: nothing has a scroll of its own, so nothing is squeezed by what stands above it. On its side, two columns that
scroll apart: title and actions at the left, seasons and files at the right; no poster. Turning it keeps the place, and
the chosen season is always in sight. The overview shows `TITLE_OVERVIEW_LINES_PHONE` lines and "More"; the secondary actions are one row
of icons with short names (`PhoneAction`). A file is two lines in `fileRowHeightPhone` (56 dp), filled with `fileRowBackgroundPhone` (the
rail's 88 %). The text covers the whole backdrop, so all of it is dimmed (`TITLE_BACKDROP_DIM_PHONE`). It runs under the
system bars, with a dark strip behind the clock once scrolled.

**Wide screens.** Tablets (shorter side >= 600 dp, not TV): a text column capped at
`Specs.TitlePage.columnMax` (640 dp, a readable measure) with title, meta, synopsis and buttons, then the files or
season chips and episode lines below it, and the poster at the right as on TV. TV keeps its own two-column design, opens the files
or episodes in a centred dialog (`FilesDialog`: focus starts on the file that Play takes, in sight, else on the first, B316; a tap outside does nothing, B500; one line per file, only the audio and subtitles may be cut
short, and they scroll on the focused file (always on touch screens); once the file is read, each language's flag stands before its own formats; on top, optional filters (`SourceFilter`), only those that would leave some files out. Resting on a file (`docs/preloading.md`) reads its
header, once ever, with a band of the accent crossing the line meanwhile (`readingSweep`); after a failure, resting on it again retries; phones and tablets have a button for it instead: `FileFactsStore` keeps the result on the device and it replaces what the catalog says), and the
synopsis in as many whole lines as the buttons leave, 8 at most (`OVERVIEW_LINES_TV`, B331); with none, no gap (D-pad, 10-foot). On tablets the details block scrolls once it passes
`Specs.TitlePage.DETAILS_MAX_HEIGHT` (60 %) of the height, so the file list always keeps the rest and Play stays reachable.
Under the synopsis, one line says who made it (`CreditsLine`, B336): TMDB's word, which comes with its details (`append_to_response=credits`), or the addon's without a key.

**A series goes in two steps** (`ui/Episodes.kt`, standard B332 to B335), whatever its source: the season chips with one line per episode, then the files
of the one that is opened (`Opened`), under a Play of their own; the focus starts on the file that it takes (B316). On TV both are the same window, where Back goes from the second to the first and then closes it;
on a phone or tablet the second is a page over the title's (`OpenedPage`), kept by `Route.Title.opened`, so that the player comes back to it. "Other", the last chip,
has what belongs to no one episode (`CatalogRepository.others`). The two steps change without a slide: no theme has a page transition.

**Shadows over the backdrop** (every device; tokens in `Theme.kt`), so the page reads on bright artwork:
- Numbers with a decimal go through `decimal` (`data/AppLanguage.kt`): the sign is the app's language's, never the device's (B32). Sizes are `diskAmount`, bit rates `bitRate` (B676).
- The captions under Home's and the grids' posters and the empty and loading messages have the shadow too (B10); Movies', Series', My List's and Search's bars are nearly solid.
- Text drawn straight on the backdrop uses `Tokens.textShadow`: title, info line, original title, synopsis, and the bare
  buttons and unselected season chips (`overArt = true`) until focus or selection fills them. Never on a filled surface (Play, tags, file rows). It is set
  per text style, not through `LocalTextStyle`: explicit styles ignore that, and buttons would inherit it.
- The logo uses `Modifier.logoShadow()`: dark copies of the image's own shape, not of its rectangle, on every API level.
  The edge is stepped, not blurred (blur needs API 31), and a black logo gains little from it.
- The poster is raised by `Specs.TitlePage.posterElevation`, with its rounded shape.

## Next-episode card
In the last 15 s of an episode. While it shows, the remote's keys are the card's (`NextCard`): it takes the focus, so OK plays the next
episode; Left and Right go between its two buttons; Back hides it, the episode goes on and the next one doesn't start by itself. A side sheet
open as it appears (audio, subtitles, style) closes, so that one Back is enough; the info panel stays (B688).

## Network (`ui/Network.kt`, standard B900 to B919; its servers and its folders in the catalog in `NetworkSettings.kt`, B930 to B934)
The user's own servers, with or without a catalog: the list of servers, then one folder at a time, in rows of 48 that behave as controls (B13).
- `NetworkPlaces` remembers each server's folder and row while the app is open, and moves the row to the next file when one ends.
- A folder held (`FolderMenu`, B913) becomes a favourite: its row is above the servers (B914). They are in `UserPrefs.networkFavourites`; the phone page
  manages them too (B933). A server's row held has a menu of its own (`ServerMenu`): its starting folder in the catalog, editing it in Settings,
  from which Back returns to the tab, and removing it.
- On TV it is over Home's picture, dimmed as in Movies (`backdropTabs`, B200); a message or an error over it sits in a box (`artBox`, B26 and B27).
  Its rows, and a tablet's list of files over the title's picture, are on a panel (`listPanel`, B35), as tall as they are, which stays while they
  scroll inside it. Nothing else has rows of text over artwork: Settings has the glow in every theme, a TV's files, the filters and the menus are
  windows of their own, and a phone's title page scrolls whole, its files on cards with their own fill.
- The same dialog puts a folder in the catalog (B915). `NetworkExplorer` explores it, while the app is in front: names only (`explore`), a folder at a time and written down
  as it goes (`found`), so any number of files fits in memory; a link back to a folder above is known by holding just the same; a folder inside that can't be
  read is counted and named and keeps what it had (B934), unless the first one doesn't answer either: then the server has gone, and nothing changes (B918). What each
  file is by its name (`Recognise.kt`, F140), and TMDB for the title (`TitleSearch`). What it finds is in `NetworkTitles`, a database of its own
  (`network.sqlite`), and `CatalogRepository` joins it as it joins Nebula and Origin: position by position (a search instead by what begins with it and by popularity, `ordered`, B352), and truly in order by title, rating and
  year, as every one of its titles is known here. A category leaves it out: only Nebula
  has them. The sound is what its files' names say, or their headers once read (`NetworkTitles.correct`, F121).
- A file that is of a title is that title's wherever it is opened from (B917): `playRequest` makes it so, and `Library.adopt` moves under the title
  what was kept by its address before. When it ends, one opened from its folder goes back to the folder all the same.
- "Recently added" goes by the day a file was first found: servers' own dates aren't asked for.
- `FocusHold`: while a folder is read there is nothing to focus, and Compose would give the focus to the bar; an invisible spot of the page keeps it.
- A file that isn't in the catalog is of no title (`isLoose`): it goes by its address `net:<id>/<path>` in the library, as a release of Origin's found by name goes by its
  own. `networkLink` reads its folder again before playing, which tells what is wrong in the words of F134 and finds the subtitles beside it.
- A file replaced on its server under the same name is noticed by its size and date (F120): `FileFactsStore.listed` compares what each listing says
  (the tab, exploring, opening it) with what there was when the file was last opened, and forgets its header and its resume point. That is why the
  resume question waits for the server. FTP without MLSD only counts the day: `LIST` leaves out the time of old files.
- Both engines read it through `NetworkDataSource`, which reads ahead in pieces of 1 MB, up to 4 at once (`AheadRead`, F138), where the
  protocol allows; SFTP does it in its own small messages, and FTP and FTPS read one stretch. Nothing of it goes to the disk. A failure is shown at once: no other link is asked for and the other engine isn't tried.
- Subtitles beside the video are Media3's own subtitle configurations on ExoPlayer, read once picked; on MPV they are its `sub-files`, read
  before it starts. One that can't be read is an empty track. Their track ids are `beside0`, `beside1`…
- While it opens the loading says `network_opening`, not `resolving` (B906).
- A file without video shows `SoundCover`; MPV's own drawing of the picture is off (`audio-display`), so both engines look the same.
- Android 17 asks for the local network the first time a server is opened or checked. Whatever the answer it connects: one out in the internet works
  without it, and one at home fails as unreachable.
- A server removed, here or from the phone page, takes with it all that was kept of its files (`Library.forgetServer`).
- A file left half played is looked up in TMDB as the player closes (`NetworkExplorer.played`, B909), so that its card in Continue watching has the title's poster and
  name, its menu that name, and the panel above the rows the title's logo, picture and words. What it is of stays in `network.sqlite` for that alone: to all the rest it is a file. Without an answer, or a key, it is asked again the next time it is played.

## Random episode (series page and card menu)

A "Random episode" button sits under Add to My List on a series page. Pressing it draws an episode (unwatched first, specials only if there is
nothing else) and starts it, with next-episode autoplay. One known to have no file that plays here is never drawn, nor a season of those: the 8 tries
are for the episodes that the addons have to be asked about (standard B374). Seasons are read as they are drawn, so a series costs one season's
files unless the drawn ones have nothing. When nothing comes out, `random_none` is said under the button.

A series card's long-press menu has it too (`randomPlayOf`), without opening the page; there it is drawn on the press.
