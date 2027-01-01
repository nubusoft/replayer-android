// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.allowHardware
import com.nubusoft.replayer.R
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.FilesOf
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.CatalogRepository.Companion.ROW_PAGE
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.RowKind
import com.nubusoft.replayer.catalog.SourcePicker
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.catalog.TmdbImages
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.data.ResumePoint
import com.nubusoft.replayer.data.Watching
import com.nubusoft.replayer.data.decimal
import com.nubusoft.replayer.data.isLoose
import com.nubusoft.replayer.data.titleKey
import com.nubusoft.replayer.network.FileKind
import com.nubusoft.replayer.network.FileTitle
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.kindOf
import com.nubusoft.replayer.player.HomePreview
import com.nubusoft.replayer.player.PlayRequest
import com.nubusoft.replayer.player.titled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** One Home row: its title and cards. [more]: it goes on after them; [offset] is the catalog's place of the next page, which isn't their number when some were repeated. */
private data class HomeRowData(val id: String, val title: String, val cards: List<TitleCard>, val offset: Int = cards.size, val more: Boolean = cards.size >= ROW_PAGE)

/** With another page of the catalog after what it has, without the titles it already had. */
private fun HomeRowData.with(page: List<TitleCard>): HomeRowData {
    val known = cards.mapTo(HashSet()) { it.titleId }
    return copy(cards = cards + page.filter { known.add(it.titleId) }, offset = offset + page.size, more = page.size >= ROW_PAGE)
}

/** With those of [fresh], the same row read again, that it hasn't, after its own: what is shown never moves (standard B991). */
private fun HomeRowData.grown(fresh: HomeRowData): HomeRowData {
    val known = cards.mapTo(HashSet()) { it.titleId }
    val all = cards + fresh.cards.filter { known.add(it.titleId) }
    return if (fresh.offset >= offset) copy(cards = all, offset = fresh.offset, more = fresh.more) else copy(cards = all, more = more || fresh.more)
}

/** [shown] with what [fresh] adds to its rows, and with the rows that weren't there in their places. */
private fun grown(shown: List<HomeRowData>, fresh: List<HomeRowData>): List<HomeRowData> {
    val out = shown.toMutableList()
    for (row in fresh) {
        val at = out.indexOfFirst { it.id == row.id }
        if (at >= 0) out[at] = out[at].grown(row)
        else out.add(out.indexOfFirst { placeOf(it.id) > placeOf(row.id) }.let { if (it < 0) out.size else it }, row)
    }
    return out
}

/** A page that was asked of a catalog no longer on screen is dropped. */
internal fun homePage(repo: CatalogRepository, current: CatalogRepository, page: List<TitleCard>?): List<TitleCard>? =
    page.takeIf { repo === current }

/** Another page is read when this many cards or fewer are left ahead. */
private const val NEAR_END = 12
/** How long the first card may take to be laid out. */
private const val ENTER_FRAMES = 20

/** Home's focused card, read only by the TV hero and backdrop, so a focus move doesn't recompose the rows. */
/** The title the TV remote last rested on in Home or a grid tab: its backdrop is the screen's background. */
val HomeFocus = mutableStateOf<TitleCard?>(null)

/**
 * Home: Continue watching, then rows from the local catalog. The start of every row is read at once (a local query each,
 * milliseconds); the rest of a row, as it is walked along. On TV the focused title shows above the rows over its backdrop.
 * [starts]: each time it grows, every row goes back to its beginning and the focus to the first card, as at launch.
 */
@Composable
fun HomeScreen(repo: CatalogRepository, nav: Navigator, shown: Boolean, top: Dp, bottom: Dp, target: FocusRequester, intro: Intro, starts: Int, bar: BarEntry) {
    val library = LocalLibrary.current
    @Suppress("UNUSED_VARIABLE") val rev = library.revision.intValue
    val watching = library.watching()
    val titles = NetworkTitles.shared
    /** What the files played from the Network tab are of, by address (standard B909). */
    val played by produceState(emptyMap<String, FileTitle>(), titles?.revision?.intValue) { value = withContext(Dispatchers.IO) { titles?.played() }.orEmpty() }
    fun looks(w: Watching) = w.playing.let { p -> played[p.uri]?.takeIf { isLoose(p.card, p.uri) } }
    fun face(w: Watching) = looks(w)?.card ?: w.playing.card
    val labels = rowLabels()
    // Kept while a renewed catalog is read, so the focus stays where it is, however far along a row.
    var rows by remember { mutableStateOf<List<HomeRowData>?>(null) }
    var loaded by remember(repo) { mutableStateOf(false) }
    val currentRepo by rememberUpdatedState(repo)
    LaunchedEffect(repo, labels.text, shown) {
        if (!shown) return@LaunchedEffect
        loaded = false
        // The first time each row shows as soon as it is read; later the old ones stay until all are.
        val first = rows == null
        val lengths = rows.orEmpty().associate { it.id to it.offset }
        rows = loadRows(repo, labels, lengths) { if (first) rows = it }.map { it.keeping(rows, lengths) }
        // An addon's lists too: one that failed is asked again each time Home is opened (standard F181).
        if (com.nubusoft.replayer.data.Playback.secrets.originEnabled || com.nubusoft.replayer.addon.Addons.shared?.givesTitles == true) {
            for (kind in listOf(RowKind.POPULAR, RowKind.NEW_RELEASES, RowKind.RECENTLY_ADDED)) {
                rows = withContext(Dispatchers.IO) {
                    for (type in MediaType.entries) repo.refreshRow(kind, type)
                    val before = rows.orEmpty().associate { it.id to it.offset }
                    val fresh = (titleRows(repo, labels, kind, before) + if (kind == RowKind.POPULAR) ownRows(repo, labels, before) else emptyList()).map { it.keeping(rows, before) }.associateBy { it.id }
                    val shownRows = rows.orEmpty()
                    // A row that was empty until now has a place of its own: only a full load knows it.
                    if (shownRows.map { it.id }.containsAll(fresh.keys)) shownRows.map { fresh[it.id] ?: it } else loadRows(repo, labels, before)
                }
            }
        }
        loaded = true
    }
    // As TMDB's facts of the addons' titles come.
    LaunchedEffect(repo, shown, loaded, repo.learned.intValue) {
        if (!shown || !loaded || com.nubusoft.replayer.addon.Addons.shared?.givesTitles != true) return@LaunchedEffect
        val lengths = rows.orEmpty().associate { it.id to it.offset }
        val fresh = withContext(Dispatchers.IO) { listOf(RowKind.NEW_RELEASES, RowKind.TOP_RATED).flatMap { titleRows(repo, labels, it, lengths) } }
        if (fresh.isNotEmpty() && repo === currentRepo) rows = grown(rows.orEmpty(), fresh)
    }
    val scope = rememberCoroutineScope()
    val reading = remember(repo) { HashSet<String>() }
    val readOn: (HomeRowData) -> Unit = { row ->
        if (row.more && reading.add(row.id)) scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { repo.nextPage(row) }.getOrNull() }
            reading -= row.id
            // Nothing if it failed: another card asks again. Nor if the row was read anew meanwhile, or the catalog was
            // replaced: the new one can have the same row at the same offset.
            val page = homePage(repo, currentRepo, result)
            if (page != null) rows = rows?.map { if (it.id == row.id && it.offset == row.offset) it.with(page) else it }
        }
    }
    // The first posters of every row are loaded at card size as soon as the rows are known, so scrolling meets them ready.
    val context = androidx.compose.ui.platform.LocalContext.current
    val cardPx = with(androidx.compose.ui.platform.LocalDensity.current) { homeCardWidth().roundToPx() }
    val prefetched = remember(cardPx) { HashSet<String>() }
    LaunchedEffect(rows) {
        val loader = coil3.SingletonImageLoader.get(context)
        rows?.forEach { row ->
            row.cards.take(Tokens.PREFETCH_HOME_CARDS).forEach { c ->
                TmdbImages.poster(c.posterPath)?.takeIf(prefetched::add)?.let { loader.enqueue(coil3.request.ImageRequest.Builder(context).data(it).size(cardPx, cardPx * 3 / 2).build()) }
            }
        }
    }
    val tv = isTv()
    val tabletHero = !tv && !isPhone()
    // Until a card has been focused the hero shows the first one (first Seguir viendo, else the first popular one):
    // on the tablet, which is touch and never focuses a card, and on TV while focus is still on the rail.
    LaunchedEffect(tv, tabletHero, watching, rows) {
        if ((tv || tabletHero) && HomeFocus.value == null) HomeFocus.value = watching.firstOrNull()?.let(::face) ?: rows?.firstOrNull()?.cards?.firstOrNull()
    }
    // Focus returns to the card that had it (coming back from a title), else the first card.
    val focusMemory = rememberSaveable { arrayOfNulls<String>(1) }
    val firstKey = watching.firstOrNull()?.let { "w:${it.key}" } ?: rows?.firstOrNull()?.let { "${it.id}:${it.cards.first().titleId}" }
    var targetKey by remember(shown, firstKey) { mutableStateOf(focusMemory[0] ?: firstKey) }
    val requester: (String) -> FocusRequester? = remember(targetKey) { { k -> if (k == targetKey) target else null } }
    // Only at launch: coming back to Home from another tab leaves focus on the rail (the user is still choosing);
    // Right then lands on the remembered card via [target].
    // It retries for a few frames, as the card may not be laid out yet. After a sync the rows stay until the new ones
    // are in; if the focused card isn't among them, see [gone].
    var launched by rememberSaveable { mutableStateOf(false) }
    var rowsFocused by remember { mutableStateOf(false) }
    /** The rows have had the focus since Home was opened. */
    var entered by remember(shown) { mutableStateOf(false) }
    /** Up another time: every row is made anew, at its beginning. */
    var anew by remember { mutableIntStateOf(0) }
    val begins = starts to anew
    val listState = key(begins) { rememberLazyListState() }
    fun take() = runCatching { target.requestFocus() }.getOrDefault(false)
    /** To the card that had the focus or, if the rows have it no longer, to the first: either may not be laid out where the rows are. */
    suspend fun enter() {
        val row = focusMemory[0]?.let { k ->
            val i = rows.orEmpty().indexOfFirst { r -> r.cards.any { "${r.id}:${it.titleId}" == k } }
            if (watching.isEmpty()) i else if (watching.any { "w:${it.key}" == k }) 0 else if (i < 0) i else i + 1
        } ?: -1
        if (row >= 0) {
            targetKey = focusMemory[0]
            listState.scrollToItem(row)
            repeat(3) { withFrameNanos { }; if (take()) return }
        }
        focusMemory[0] = null
        targetKey = firstKey
        anew++
        repeat(ENTER_FRAMES) { withFrameNanos { }; if (take()) return }
    }
    SideEffect { bar.enter = { if (!take()) scope.launch { enter() } } }
    DisposableEffect(bar) { onDispose { bar.enter = null } }
    val startsBefore = remember { starts }
    LaunchedEffect(starts) {
        if (starts == startsBefore) return@LaunchedEffect
        focusMemory[0] = null
        targetKey = firstKey
        launched = false
    }
    LaunchedEffect(rows, targetKey, intro.moving, launched) {
        if (!shown || intro.moving || rows == null || targetKey == null || launched) return@LaunchedEffect
        for (wait in longArrayOf(0, 120, 300, 600)) {
            kotlinx.coroutines.delay(wait)
            withFrameNanos { }
            if (rowsFocused) break
            runCatching { target.requestFocus() }
        }
        launched = true
    }
    // Back from a screen opened over Home: the system drops focus while the tabs are hidden. If it was in the rows
    // when that happened, put it back on the card it was on (not when coming back from another tab: there the
    // user is still on the rail).
    val screenShown = LocalScreenShown.current
    var rowsHadFocus by remember { mutableStateOf(false) }
    var restoreFocus by remember { mutableStateOf(false) }
    LaunchedEffect(screenShown) {
        if (!screenShown) restoreFocus = rowsHadFocus
        else if (restoreFocus) {
            for (wait in longArrayOf(0, 120, 300)) {
                kotlinx.coroutines.delay(wait)
                withFrameNanos { }
                runCatching { target.requestFocus() }
            }
            restoreFocus = false
        }
    }
    // The remembered card left the rows (marked watched from its menu or the title page; Continue watching moved on
    // to the next episode): nothing would hold focus and the remote would do nothing. Focus goes to the first card.
    val liveKeys = remember(watching, rows) {
        buildSet { watching.forEach { add("w:${it.key}") }; rows?.forEach { r -> r.cards.forEach { add("${r.id}:${it.titleId}") } } }
    }
    val gone = rows != null && targetKey != null && targetKey !in liveKeys
    LaunchedEffect(gone, screenShown) {
        if (!gone || !shown || !screenShown) return@LaunchedEffect
        focusMemory[0] = null
        targetKey = firstKey
        if (tv || tabletHero) HomeFocus.value = watching.firstOrNull()?.let(::face) ?: rows?.firstOrNull()?.cards?.firstOrNull()
        // It went while another tab was open: the user is still on the rail, and Right goes to the first card.
        if (!entered) return@LaunchedEffect
        // No early exit: the closing card menu hands focus back to the window a moment later, which can land it on
        // the rail after the card already had it.
        for (wait in longArrayOf(0, 120, 300, 600, 400)) {
            kotlinx.coroutines.delay(wait)
            withFrameNanos { }
            // Scrolled down, the first card isn't there to take it.
            if (!rowsFocused && !take() && wait == 120L) anew++
        }
    }

    if (intro.moving) return
    if (intro.covers) LaunchedEffect(rows, loaded) {
        if (rows.isNullOrEmpty() && !loaded) return@LaunchedEffect
        val loader = coil3.SingletonImageLoader.get(context)
        val posters = (listOf(watching.map(::face)) + rows.orEmpty().map { it.cards }).filter { it.isNotEmpty() }
            .take(2).flatMap { it.take(Tokens.PREFETCH_HOME_CARDS) }.mapNotNull { TmdbImages.poster(it.posterPath) }
        coroutineScope {
            HomeFocus.value?.let { TmdbImages.backdrop(it.backdropPath) }?.let { launch { loader.execute(coil3.request.ImageRequest.Builder(context).data(it).allowHardware(false).build()) } }
            posters.forEach { launch { loader.execute(coil3.request.ImageRequest.Builder(context).data(it).size(cardPx, cardPx * 3 / 2).build()) } }
        }
        // Built and drawn: fading while the rows were still being made stumbled.
        repeat(3) { withFrameNanos { } }
        intro.homeReady = true
    }
    val density = LocalDensity.current
    val rowTitle = MaterialTheme.typography.titleLarge.line()
    val pinRow = remember(density, rowTitle) { PinStart(with(density) { rowTitle.toPx() + Tokens.s1.toPx() }) }
    if (loaded && watching.isEmpty() && rows.orEmpty().isEmpty()) {
        val needsTmdb by produceState<Boolean?>(null, repo) { value = withContext(Dispatchers.IO) { repo.needsTmdb() } }
        val addTmdb = LocalAddTmdb.current
        Box(Modifier.padding(start = LocalHomeInset.current)) {
            if (needsTmdb == true && addTmdb != null) NeedsTmdb(addTmdb, target, autofocus = shown) else if (needsTmdb != null) EmptyView(stringResource(R.string.home_empty))
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        if ((tv || tabletHero) && Tokens.featured) HomeHero(top, repo)
        // The rows have the hero's place, but never the bar's.
        else if (tv || tabletHero) Spacer(Modifier.height(top))
        CompositionLocalProvider(LocalBringIntoViewSpec provides if (tv) pinRow else LocalBringIntoViewSpec.current) {
            // Lazy: only the rows on screen are composed. A plain scrolling Column built every row and poster
            // (about 170) in the first frame, which froze a TV box for seconds.
            key(begins) { LazyColumn(
                (if (tv) Modifier.weight(1f) else Modifier.fillMaxSize())
                    .then(if (tv || tabletHero) Modifier.fadeCut(listState) else Modifier)
                    .onFocusChanged { rowsFocused = it.hasFocus; if (it.hasFocus) entered = true; if (!it.hasFocus) HomePreview.leave(); if (screenShown && !restoreFocus) rowsHadFocus = it.hasFocus; if (!it.hasFocus && focusMemory[0] != null && focusMemory[0] != targetKey) targetKey = focusMemory[0] },
                state = listState,
                contentPadding = PaddingValues(top = if (tv || tabletHero) 0.dp else top + Tokens.s2, bottom = if (tv) Tokens.overscanV else bottom + Tokens.s2),
                verticalArrangement = Arrangement.spacedBy(Specs.HomeRow.gap()),
                // The rows above and below are made while nothing moves, not in the frame that shows them.
                cacheWindow = remember { LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f) },
            ) {
                if (watching.isNotEmpty()) {
                    item(key = "watching") {
                        HomeRow(stringResource(R.string.row_watching), watching.size, toFirst = { focusMemory[0] = firstKey; targetKey = firstKey; target }) { onAt ->
                            items(watching.size, key = { watching[it].key }) { i -> WatchingCard(watching[i], looks(watching[i]), repo, nav, requester, focusMemory) { onAt(i) } }
                        }
                    }
                }
                items(rows.orEmpty(), key = { it.id }) { row ->
                    val start = "${row.id}:${row.cards.first().titleId}"
                    HomeRow(row.title, row.cards.size, row.more, { readOn(row) }, { focusMemory[0] = start; targetKey = start; target }) { onAt ->
                        items(row.cards.size, key = { row.cards[it].titleId }) { i ->
                            val card = pictured(row.cards[i], repo)
                            val k = "${row.id}:${card.titleId}"
                            PosterCard(
                                card.title, card.year?.toString(), TmdbImages.poster(card.posterPath),
                                onClick = { nav.open(Route.Title(card)) },
                                modifier = Modifier.width(homeCardWidth()), focusRequester = requester(k),
                                onFocused = { onAt(i); focusMemory[0] = k; HomePreview.leave(); if (tv || tabletHero) HomeFocus.value = card }, rowZoom = tv,
                                onLongClick = { CardMenu.value = MenuFor(card) },
                            )
                        }
                    }
                }
            } }
        }
    }
}

@Composable
private fun WatchingCard(w: Watching, looks: FileTitle?, repo: CatalogRepository, nav: Navigator, requester: (String) -> FocusRequester?, focusMemory: Array<String?>, onFocused: () -> Unit) {
    val p = w.playing
    val tv = isTv()
    val tabletHero = !tv && !isPhone()
    val k = "w:${w.key}"
    val episode = if (p.season != null && p.episode != null) "S%02dE%02d".format(p.season, p.episode) else null
    val prefs = LocalPrefs.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    // A release of no title has no page to open: it goes on.
    val loose = PlayRequest(p.card, p.uri).isLoose
    val file = remember(p.uri, loose) { if (loose) NetworkAddress.parse(p.uri) else null }
    val server = file?.let { f -> Playback.secrets.networkServers.firstOrNull { it.id == f.server }?.name }
    // A file that is of a title looks like it, and is a file in everything else (standard B909).
    val face = pictured(looks?.card ?: p.card, repo)
    // Known while Home was already showing it.
    LaunchedEffect(face) { if (HomeFocus.value == p.card) HomeFocus.value = face }
    PosterCard(
        looks?.let { titled(it.card, it.season, it.episode) } ?: p.card.title, episode ?: server ?: p.card.year?.toString(), TmdbImages.poster(face.posterPath),
        // On TV it goes on where it was left; its page is in the card's menu.
        onClick = {
            if (loose) nav.open(Route.Play(PlayRequest(p.card, p.uri), resume = tv))
            else if (!tv && !Playback.isOff(p.uri)) nav.open(Route.Title(p.card))
            else if (!opening) scope.launch {
                opening = true
                val route = withContext(Dispatchers.IO) { if (Playback.isOff(p.uri) || isGone(repo, p)) goOnElsewhere(repo, w, prefs, tv) else goOn(repo, p, prefs) }
                opening = false
                nav.open(route)
            }
        },
        modifier = Modifier.width(homeCardWidth()), focusRequester = requester(k),
        onFocused = { onFocused(); focusMemory[0] = k; if (tv || tabletHero) HomeFocus.value = face; if (tv) HomePreview.rest(w) },
        // Neither for one that hasn't begun (standard B210).
        progress = w.point.fraction.takeIf { w.point.positionMs > 0 }, progressLabel = positionText(w.point).takeIf { w.point.positionMs > 0 }, rowZoom = tv,
        onLongClick = { CardMenu.value = MenuFor(p.card, page = tv && !loose, release = w.key.takeIf { loose }, title = face.title) },
        icon = file?.takeIf { looks == null }?.let { iconOf(kindOf(it.name.text) ?: FileKind.VIDEO) },
    )
}

/** Whether what was left is an addon's file that it has no more, or that nobody was asked for yet (standard F169), as with what came from Trakt. Blocking. */
private fun isGone(repo: CatalogRepository, p: Playing) =
    p.uri.isEmpty() || Addons.isOne(p.uri) && (p.uri == Addons.UNASKED || repo.addons?.isGone(p.uri, FilesOf(p.card.type, p.card.tmdbId, p.season, p.episode)) == true)

/** What was left, ready to go on, with the episode after it. Blocking. */
private fun goOn(repo: CatalogRepository, p: Playing, prefs: com.nubusoft.replayer.data.UserPrefs): Route.Play {
    val file = repo.filesOf(p).firstOrNull { it.uri == p.uri }
    val req = PlayRequest(p.card, p.uri, p.season, p.episode, file?.hdr ?: false, file?.fps, stereo = file?.stereo)
    val next = if (p.season == null) null else runCatching { nextEpisode(repo, req, prefs.playback(repo.originalLanguage(p.card))) }.getOrNull()
    return Route.Play(req, resume = true, next = next)
}

/**
 * The same when the provider of its file is switched off (standard F7), or its addon has it no more: the best file of those that are on. On touch screens its
 * page, as for any other; also when their files can't be played here or didn't come, for the page to say so. If none has it, what
 * was left, whose player says that its provider is off. Blocking.
 */
private fun goOnElsewhere(repo: CatalogRepository, w: Watching, prefs: com.nubusoft.replayer.data.UserPrefs, tv: Boolean): Route {
    val p = w.playing
    val title = runCatching { repo.lookUp(p.card) }.getOrNull()
    repo.askAddons(p.card, p.season, p.episode)
    val files = repo.filesOf(p)
    if (files.isEmpty() && title?.filesFailed != true && p.uri.isNotEmpty() && p.uri != Addons.UNASKED) return Route.Play(PlayRequest(p.card, p.uri, p.season, p.episode))
    val playback = prefs.playback(title?.originalLanguage)
    val best = SourcePicker.best(files, playback, Playback.deviceCaps())
    if (!tv || best == null) return Route.Title(p.card)
    val req = PlayRequest(p.card, best.uri, p.season, p.episode, best.hdr, best.fps, stereo = best.stereo)
    // A place of Trakt's is of no file in particular: there is no other length to ask about (standard B1003).
    val anyFile = p.uri.isEmpty()
    return Route.Play(req, resume = anyFile, next = runCatching { nextEpisode(repo, req, playback) }.getOrNull(), leftMs = w.point.durationMs.takeIf { !anyFile })
}

/** The catalog's files of the film or episode that was playing. Blocking. */
internal fun CatalogRepository.filesOf(p: Playing): List<com.nubusoft.replayer.catalog.Source> {
    val titleId = find(p.card)?.titleId ?: return emptyList()
    val season = p.season ?: return movieSources(titleId)
    return episodes(titleId, season).firstOrNull { it.episode == p.episode }?.sources.orEmpty()
}

/** Row titles, read in composition so the rows can be built off the main thread. */
private class RowLabels(val text: Map<String, String>)

@Composable
private fun rowLabels(): RowLabels {
    val movies = stringResource(R.string.nav_movies)
    val series = stringResource(R.string.nav_series)
    return RowLabels(
        buildMap {
            put("own:movie", movies)
            put("own:series", series)
            put("popular:movie", stringResource(R.string.row_popular, movies))
            put("popular:series", stringResource(R.string.row_popular, series))
            put("new:movie", stringResource(R.string.row_new_releases, movies))
            put("new:series", stringResource(R.string.row_new_releases, series))
            put("added:movie", stringResource(R.string.row_recently_added, movies))
            put("added:series", stringResource(R.string.row_recently_added, series))
            put("top:movie", stringResource(R.string.row_top_rated, movies))
            put("top:series", stringResource(R.string.row_top_rated, series))
        },
    )
}

/** Popular first, as it is what most people pick; then what's new, then the best rated; then the categories. */
private val ROW_KINDS = listOf(
    "popular" to RowKind.POPULAR, "new" to RowKind.NEW_RELEASES, "added" to RowKind.RECENTLY_ADDED, "top" to RowKind.TOP_RATED,
)

/** The rows of one [kind], films then series; an empty one is left out. */
private fun titleRows(repo: CatalogRepository, labels: RowLabels, kind: RowKind, lengths: Map<String, Int>): List<HomeRowData> {
    val name = ROW_KINDS.first { it.second == kind }.first
    return listOf("movie" to MediaType.MOVIE, "series" to MediaType.SERIES).mapNotNull { (suffix, type) ->
        val id = "$name:$suffix"
        val length = length(lengths[id])
        repo.row(kind, type, length).takeIf { it.isNotEmpty() }?.let { HomeRowData(id, labels.text.getValue(id), it, more = it.size >= length) }
    }
}

/** The films' and then the series' of each of [ROW_KINDS]; what comes after them all has the last place. */
private val PLACES = ROW_KINDS.flatMap { (name) -> listOf("$name:movie", "$name:series") }
private fun placeOf(id: String) = PLACES.indexOf(id).let { if (it < 0) PLACES.size else it }

/** The addons' own lists (standard B992). */
private fun ownRows(repo: CatalogRepository, labels: RowLabels, lengths: Map<String, Int>): List<HomeRowData> = repo.ownRows().mapNotNull { row ->
    val length = length(lengths[row.id])
    repo.ownRow(row, length).takeIf { it.isNotEmpty() }?.let { HomeRowData(row.id, row.title(labels.text.getValue("own:${row.list.type.db}")), it, more = it.size >= length || repo.goesOn(row)) }
}

/** As long as the row was, in whole pages. */
private fun length(before: Int?) = maxOf(ROW_PAGE, ((before ?: 0) + ROW_PAGE - 1) / ROW_PAGE * ROW_PAGE)

/** A row that went on while it was being read again ([lengths]: how long they were then) keeps what it got meanwhile. */
private fun HomeRowData.keeping(shown: List<HomeRowData>?, lengths: Map<String, Int>): HomeRowData {
    val now = shown?.firstOrNull { it.id == id } ?: return this
    if (!more || now.offset <= offset || now.offset == lengths[id]) return this
    return with(now.cards.drop(cards.size)).copy(offset = now.offset, more = now.more)
}

private fun CatalogRepository.nextPage(row: HomeRowData): List<TitleCard>? {
    val (name, rest) = row.id.split(':', limit = 2)
    if (name == "cat") return category(rest, offset = row.offset)
    if (name == "addon") return ownRowPage(row.id, row.offset)
    return rowPage(ROW_KINDS.first { it.first == name }.second, if (rest == "movie") MediaType.MOVIE else MediaType.SERIES, row.offset)
}

/** [onProgress] gets the rows read so far, each time there are more. */
/** Reads off the main thread but reports on the caller's: rows that change while the list is being measured crash it. */
private suspend fun loadRows(repo: CatalogRepository, labels: RowLabels, lengths: Map<String, Int>, onProgress: (List<HomeRowData>) -> Unit = {}): List<HomeRowData> {
    val out = ArrayList<HomeRowData>()
    for ((_, kind) in ROW_KINDS) {
        out += withContext(Dispatchers.IO) { titleRows(repo, labels, kind, lengths) }
        if (out.isNotEmpty()) onProgress(out.toList())
    }
    // Categories other than plain films: the catalog's own names (Anime, Documental, Dibujo…).
    out += withContext(Dispatchers.IO) {
        repo.categories().filter { it != "Película" && it != "General" }.map {
            val length = length(lengths["cat:$it"])
            val cards = repo.category(it, length)
            HomeRowData("cat:$it", it, cards, more = cards.size >= length)
        }.filter { it.cards.size >= 3 } + ownRows(repo, labels, lengths)
    }
    return out
}

/**
 * TV Home: the focused title above the rows, over its backdrop ([HomeBackdrop]): name, year · type, rating.
 */
@Composable
private fun HomeHero(top: Dp, repo: CatalogRepository) {
    val card = HomeFocus.value
    LaunchedEffect(card?.tmdbId) { card?.let { withContext(Dispatchers.IO) { com.nubusoft.replayer.data.TmdbLogos.ensure(it.type, it.tmdbId) } } }
    val order = LocalPrefs.current.let { p -> p.revision.intValue; p.logoOrder }
    val url = card?.let { com.nubusoft.replayer.data.TmdbLogos.url(it.type, it.tmdbId, order) }
    var failed by remember(url) { mutableStateOf(false) }
    var loaded by remember(url) { mutableStateOf(false) }
    val logo = readableLogo(url).takeUnless { failed }
    var overview by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(card?.titleId, card?.let(::titleKey)) {
        overview = null
        card?.let {
            overview = withContext(Dispatchers.IO) {
                (repo.find(it)?.titleId?.let(repo::detail)?.overview?.takeIf { o -> o.isNotBlank() }
                    // What a file played from the Network tab is of may be in no catalog.
                    ?: if (it.tmdbId > 0) NetworkTitles.shared?.title(it.type, it.tmdbId)?.overview else null)?.takeIf { o -> o.isNotBlank() }
            }
        }
    }
    val lines = Specs.Hero.overviewLines(top)
    Box(Modifier.fillMaxWidth().height(top + Specs.Hero.height(lines)).padding(top = top + Tokens.s2, start = Tokens.s1 + LocalHomeInset.current)) {
        if (card == null) return@Box
        val told = corrected(repo, card)
        Column(Modifier.fillMaxHeight().fillMaxWidth(Specs.Hero.WIDTH), verticalArrangement = Arrangement.Top) {
            // Prefer the TMDB clearlogo (docs/ui.md); the text title is the fallback and the layout space while it loads.
            val written: @Composable () -> Unit = {
                // One line: long titles shrink down to heroTitleMinTv instead of wrapping.
                Text(card.title, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(minFontSize = Specs.Hero.titleMin, maxFontSize = Specs.Hero.title), style = MaterialTheme.typography.displaySmall.copy(fontSize = Specs.Hero.title, lineHeight = Specs.Hero.title * Specs.Hero.TITLE_LINE, shadow = Tokens.textShadow), fontWeight = FontWeight.ExtraBold)
            }
            if (logo != null) Box {
                TitleLogo(logo, card.title, Modifier.fillMaxWidth().height(Specs.Hero.logoHeight), Alignment.CenterStart, shadow = false, onLoaded = { loaded = true }) { failed = true }
                // A light theme may turn out not to show it.
                if (Tokens.lightTheme && !loaded) written()
            } else written()
            Text(
                listOfNotNull(
                    card.year?.toString(),
                    stringResource(if (card.type == MediaType.MOVIE) R.string.kind_movie else R.string.kind_series),
                    card.rating?.let { "★ " + decimal(it) },
                    told.best.takeIf { it.rank >= 3 }?.let { if (it.rank == 4) "4K" else "1080p" },
                    if (told.hasHdr) "HDR" else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.titleMedium.copy(shadow = Tokens.textShadow), fontWeight = FontWeight.SemiBold, color = Tokens.textSecondary,
                // A logo fills its height; a written title brings room of its own.
                modifier = Modifier.padding(top = if (logo != null) Tokens.s2 else Tokens.s1),
            )
            if (overview != null) {
                Text(
                    overview!!, maxLines = lines, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.copy(shadow = Tokens.textShadow),
                    color = Tokens.textSecondary,
                    modifier = Modifier.padding(top = Tokens.s2).fillMaxWidth(Specs.Hero.OVERVIEW_WIDTH),
                )
            }
        }
    }
}

@Composable
private fun homeCardWidth() = Specs.Poster.rowWidth()

/** TV: the focused card stays at the row's left edge (after [start]) and the row scrolls under it. */
@OptIn(ExperimentalFoundationApi::class)
private class PinStart(private val start: Float) : BringIntoViewSpec {
    // The title above it is laid out in whole pixels: less than one is there already, or a row would shift by one as it gets the focus.
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = (offset - start).takeIf { kotlin.math.abs(it) >= 1f } ?: 0f

    @Suppress("DEPRECATION")
    override val scrollAnimationSpec: androidx.compose.animation.core.AnimationSpec<Float> = tween(Tokens.ROW_SCROLL_MS, easing = FastOutSlowInEasing)
}

/** One horizontal row, as Replayer for LG's: on TV a quarter of the card before the focused one peeks at the left. */
/** TV: how far Home's content starts from the left edge. Home spans the whole screen so its rows scroll under the rail column. */
val LocalHomeInset = androidx.compose.runtime.compositionLocalOf { 0.dp }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeRow(
    title: String, count: Int, more: Boolean = false, onNearEnd: () -> Unit = {},
    /** Makes the first card the one to focus, and says how. */
    toFirst: () -> FocusRequester,
    /** Told which card has focus. */
    content: LazyListScope.(onAt: (Int) -> Unit) -> Unit,
) {
    val tv = isTv()
    val inset = LocalHomeInset.current
    val start = Specs.Poster.edge() + inset
    val gap = Specs.Poster.gap()
    val cardSpan = homeCardWidth() + gap
    val state = rememberLazyListState(cacheWindow = LazyLayoutCacheWindow(ahead = cardSpan * 3, behind = cardSpan))
    val peek = if (tv) gap + homeCardWidth() * Specs.HomeRow.PEEK else 0.dp
    val startPx = with(LocalDensity.current) { (start + peek).toPx() }
    val pin = remember(startPx) { PinStart(startPx) }
    val active = remember { mutableStateOf(false) }
    val nearEnd by rememberUpdatedState(onNearEnd)
    var at by remember { mutableIntStateOf(-1) }
    // Counted from the card with focus, or by touch from the last one in sight.
    if (more) LaunchedEffect(state, count) {
        snapshotFlow { if (tv) at else state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { if (count - 1 - it <= NEAR_END) nearEnd() }
    }
    val scope = rememberCoroutineScope()
    // Past the last card a row goes round; while there may be more on their way it waits.
    val round = Modifier.onPreviewKeyEvent { e ->
        if (!tv || e.key != Key.DirectionRight || e.type != KeyEventType.KeyDown || at != count - 1) return@onPreviewKeyEvent false
        if (!more && count > 1) scope.launch {
            state.scrollToItem(0)
            val first = toFirst()
            repeat(5) {
                withFrameNanos { }
                if (at == 0) return@launch
                runCatching { first.requestFocus() }
            }
        }
        true
    }
    Column(Modifier.onFocusChanged { active.value = it.hasFocus }) {
        Text(title, style = MaterialTheme.typography.titleLarge.copy(shadow = Tokens.textShadow), fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = start))
        CompositionLocalProvider(LocalBringIntoViewSpec provides if (tv) pin else LocalBringIntoViewSpec.current, LocalRowActive provides active) {
            LazyRow(
                state = state,
                contentPadding = if (tv) PaddingValues(start = start + peek, end = Tokens.overscanH * 2, top = Tokens.s1, bottom = Tokens.s1) else PaddingValues(horizontal = start, vertical = Tokens.s1),
                horizontalArrangement = Arrangement.spacedBy(gap),
                modifier = if (tv) round.layout { measurable, constraints ->
                    val extra = peek.roundToPx()
                    val p = measurable.measure(constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra))
                    layout(p.width - extra, p.height) { p.place(-extra, 0) }
                } else Modifier,
                content = { content { at = it } },
            )
        }
    }
}

private fun positionText(p: ResumePoint): String {
    val s = p.positionMs / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}
