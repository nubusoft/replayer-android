// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.BrowseFilter
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.ListEntry
import com.nubusoft.replayer.catalog.SearchFilter
import com.nubusoft.replayer.catalog.filteredList
import com.nubusoft.replayer.catalog.listGenres
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Sort
import com.nubusoft.replayer.catalog.SoundChoice
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.catalog.TmdbImages
import com.nubusoft.replayer.data.titleKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A year filter: each of the last years on its own, then decades, then everything older (as replayer-movil). */
data class YearRange(val label: String, val min: Int?, val max: Int?)

fun yearRanges(allLabel: String, olderLabel: String): List<YearRange> {
    val now = java.time.Year.now().value
    return listOf(YearRange(allLabel, null, null)) +
        (now downTo 2020).map { YearRange("$it", it, it) } +
        listOf(2010, 2000, 1990, 1980).map { YearRange("$it–${it + 9}", it, it + 9) } +
        YearRange(olderLabel, null, 1979)
}

/**
 * Movies or Series: every playable title of [type] as a poster grid, filtered and sorted on the device (the whole
 * catalog is local; the slowest combination measured 58 ms on the Mac's copy of 30 000 titles).
 */
@Composable
fun BrowseScreen(repo: CatalogRepository, type: MediaType, nav: Navigator, bar: BarEntry = remember { BarEntry() }, opened: Boolean = false) {
    BrowseGrid(repo, type, nav, bar, opened, null)
}

internal val listSorts = listOf(Sort.RECENTLY_ADDED, Sort.POPULAR, Sort.RATING, Sort.NEWEST, Sort.TITLE)

internal fun List<YearRange>.forList(entries: List<ListEntry>) = filter { range ->
    range.max == null || entries.any { it.card.year?.let { y -> y <= range.max && (range.min == null || y >= range.min) } == true }
}

@Composable
fun MyListScreen(nav: Navigator, repo: CatalogRepository?, bar: BarEntry = remember { BarEntry() }) {
    val library = LocalLibrary.current
    val cards = remember(library, library.revision.intValue) { library.myList() }
    var entries by remember(cards) { mutableStateOf(cards.map { ListEntry(it) }) }
    LaunchedEffect(cards, repo, repo?.learned?.intValue) {
        entries = withContext(Dispatchers.IO) { repo?.listEntries(cards) ?: cards.map { ListEntry(it) } }
    }
    BrowseGrid(repo, null, nav, bar, false, entries)
}

@Composable
private fun BrowseGrid(
    repo: CatalogRepository?, type: MediaType?, nav: Navigator, bar: BarEntry, opened: Boolean, entries: List<ListEntry>?,
) {
    val sorts = if (entries != null) listSorts else requireNotNull(repo).sorts
    val defaultSort = if (entries != null) Sort.RECENTLY_ADDED else Sort.POPULAR
    var kind by rememberSaveable { mutableStateOf<MediaType?>(null) }
    var chosenSort by rememberSaveable(type) { mutableStateOf(defaultSort) }
    // The one chosen may have gone with its provider (B264).
    val sort = chosenSort.takeIf { it in sorts } ?: defaultSort
    var genre by rememberSaveable(type) { mutableStateOf<String?>(null) }
    var yearIndex by rememberSaveable(type) { mutableStateOf(0) }
    var uhd by rememberSaveable(type) { mutableStateOf(false) }
    var hdr by rememberSaveable(type) { mutableStateOf(false) }
    var sound by rememberSaveable(type) { mutableStateOf<SoundChoice?>(null) }
    // Movies only: the sagas (collections) instead of the single titles.
    var sagas by rememberSaveable(type) { mutableStateOf(false) }
    val years = yearRanges(stringResource(R.string.filter_all_years), stringResource(R.string.filter_older))
    val offeredYears = remember(entries, years) { if (entries == null) years else years.forList(entries) }
    val year = years[yearIndex]
    val filter = SearchFilter(genre, year.min, year.max, uhd, hdr, sound)
    val grid = remember(filter, kind, sort) { LazyGridState() }
    val restore = key(sagas) { rememberFocusRestore() }
    val genres: List<String>
    val items: List<TitleCard>
    val pages: Pages?
    if (entries != null) {
        genres = remember(entries) { entries.listGenres() }
        items = remember(entries, kind, filter, sort) { entries.filteredList(kind, filter, sort) }
        pages = null
    } else {
        requireNotNull(repo)
        requireNotNull(type)
        pages = remember(filter, sort) { Pages(BrowseFilter(type, genre = genre, minYear = year.min, maxYear = year.max, uhdOnly = uhd, hdrOnly = hdr, sound = sound, sort = sort)) }
        items = pages.items
        // After the first page: the catalog answers one query at a time, and the posters matter more than the menu.
        var available by remember(type) { mutableStateOf<List<String>>(emptyList()) }
        LaunchedEffect(repo, type, pages.items.isNotEmpty() || pages.done, repo.learned.intValue) {
            if (pages.items.isNotEmpty() || pages.done) available = withContext(Dispatchers.IO) { runCatching { repo.genres(type) }.getOrDefault(emptyList()) }
        }
        genres = available
        // The sagas have the screen, and [restore], to themselves.
        LaunchedEffect(pages, repo, sagas) { if (!sagas) pages.read(repo) { fresh, show -> restore.swap(grid, pages.items, fresh, ::titleKey, repo.providers, show) } }

        // A list that failed a while ago is asked again as the grid is opened (standard F181).
        LaunchedEffect(opened, repo) {
            if (opened && !sagas && withContext(Dispatchers.IO) { repo.retries(type) }) pages.read(repo, again = true) { fresh, show -> restore.swap(grid, pages.items, fresh, ::titleKey, repo.providers, show) }
        }

        // One of the orders made of TMDB's facts, opened before any was known (standard B991). One that shows something stays as it is.
        LaunchedEffect(pages, repo, repo.learned.intValue) {
            if (sort != Sort.POPULAR && !sagas && pages.done && pages.items.isEmpty()) pages.read(repo, again = true) { _, show -> show() }
        }
    }

    // From the bar: the chip or the poster that had the focus last, else the first chip (standard B107).
    val chips = if (sagas) listOf("sagas") else listOfNotNull("kind".takeIf { entries != null }, "sort", "genre", "year", "4k", "hdr", "sound") + listOfNotNull("sagas".takeIf { type == MediaType.MOVIE })
    var lastChip by remember { mutableStateOf<String?>(null) }
    val chipRow = rememberLazyListState()
    val barChip = remember { FocusRequester() }
    val firstChip = remember { FocusRequester() }
    val toFilters = rememberToFilters(firstChip, chipRow)
    val target = lastChip?.takeIf { it in chips } ?: chips.first()
    // What the system focuses by itself as the tab comes back doesn't count.
    fun chip(id: String) = Modifier.onFocusChanged { if (it.isFocused && restore.restoreTo < 0) { lastChip = id; restore.rested = false } }.then(if (id == target) Modifier.focusRequester(barChip) else Modifier)
        .then(if (id == chips.first()) Modifier.focusRequester(firstChip) else Modifier)
    val scope = rememberCoroutineScope()
    SideEffect {
        bar.enter = {
            fun FocusRequester.take() = runCatching { requestFocus() }.getOrDefault(false)
            // With no titles but a button, to it (standard B990).
            if (!((restore.rested || items.isEmpty()) && (restore.requester.take() || restore.entry.take())) && !barChip.take()) scope.launch {
                chipRow.scrollToItem(chips.indexOf(target) + 1) // After the name.
                withFrameNanos { }
                barChip.take()
            }
        }
    }
    DisposableEffect(bar) { onDispose { bar.enter = null } }

    Box(Modifier.fillMaxSize()) {
        // The grid fills the screen and scrolls under the toolbar, which fades over it.
        val topInset = LocalStatusInset.current + Specs.Toolbar.rowHeight() + detailsTopRoom()
        Box(Modifier.fillMaxSize().focusProperties { onExit = { if (requestedFocusDirection == FocusDirection.Up) toFilters() } }.focusGroup()) {
            if (sagas && type == MediaType.MOVIE && repo != null) CollectionsScreen(repo, nav, topInset = topInset, restore = restore)
            else TitleGrid(
                items, pages?.done ?: true, grid, nav, Modifier.fillMaxSize(), onNearEnd = { pages?.loadMore() },
                restore = restore, topInset = topInset, beside = true, repo = repo,
                empty = stringResource(if (entries?.isEmpty() == true) R.string.my_list_empty else R.string.nothing_here),
                needsTmdb = if (type != null && repo != null) ({ repo.needsTmdb(type) }) else null,
            )
        }
        LazyRow(
            Modifier.fillMaxWidth().fadeBar().padding(top = LocalStatusInset.current)
                .onPreviewKeyEvent { e ->
                    e.key == Key.DirectionDown && e.type == KeyEventType.KeyDown && (runCatching { restore.requester.requestFocus() }.getOrDefault(false) || runCatching { restore.entry.requestFocus() }.getOrDefault(false))
                }
                .height(Specs.Toolbar.rowHeight() + Tokens.s4).padding(start = (if (isTv()) Tokens.s1 else Tokens.s2) + LocalContentStart.current),
            chipRow,
            horizontalArrangement = Arrangement.spacedBy(Tokens.s1), verticalAlignment = Alignment.CenterVertically,
            // The row sits in the solid part of the bar; the bottom s4 is left to the fade.
            contentPadding = PaddingValues(end = (if (isTv()) Tokens.s1 else Tokens.s2) + LocalContentEnd.current, bottom = Tokens.s4),
        ) {
            // The screen names itself here (the TV rail has no labels).
            item {
                Text(
                    stringResource(when (type) { null -> R.string.nav_my_list; MediaType.MOVIE -> R.string.nav_movies; MediaType.SERIES -> R.string.nav_series }),
                    style = androidx.compose.material3.MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = Tokens.s2),
                )
            }
            // The sagas are one list, without these.
            if (!sagas) {
                if (entries != null) item {
                    val options = listOf(null to stringResource(R.string.filter_all_kinds), MediaType.MOVIE to stringResource(R.string.nav_movies), MediaType.SERIES to stringResource(R.string.nav_series))
                    FilterMenu(options.first { it.first == kind }.second, options, kind, kind != null, chip("kind")) { kind = it }
                }
                item {
                    FilterMenu(stringResource(sort.label), sorts.map { it to stringResource(it.label) }, sort, sort != defaultSort, chip("sort")) { chosenSort = it }
                }
                item {
                    FilterMenu(genre ?: stringResource(R.string.filter_all_genres), listOf<Pair<String?, String>>(null to stringResource(R.string.filter_all_genres)) + genres.map { it to it }, genre, genre != null, chip("genre")) { genre = it }
                }
                item {
                    FilterMenu(years[yearIndex].label, offeredYears.map { years.indexOf(it) to it.label }, yearIndex, yearIndex != 0, chip("year")) { yearIndex = it }
                }
                item { SelectChip("4K", uhd, { uhd = !uhd }, chip("4k")) }
                item { SelectChip("HDR", hdr, { hdr = !hdr }, chip("hdr")) }
                item { SoundMenu(sound, chip("sound")) { sound = it } }
            }
            if (type == MediaType.MOVIE) item(key = "sagas") { SelectChip(stringResource(R.string.nav_collections), sagas, { sagas = !sagas }, chip("sagas")) }
        }
    }
}

/** How the bar enters Home, Movies or Series, while they are there. */
class BarEntry { var enter: (() -> Unit)? = null }

/** The sound filter of Movies, Series and Search. */
@Composable
fun SoundMenu(selected: SoundChoice?, chipModifier: Modifier = Modifier, onSelect: (SoundChoice?) -> Unit) {
    val name: @Composable (SoundChoice?) -> String = { if (it == null) stringResource(R.string.filter_all_sounds) else it.label ?: stringResource(R.string.filter_any_atmos) }
    FilterMenu(name(selected), (listOf<SoundChoice?>(null) + SoundChoice.entries).map { it to name(it) }, selected, selected != null, chipModifier, onSelect)
}

private val Sort.label get() = when (this) {
    Sort.POPULAR -> R.string.sort_popular
    Sort.RATING -> R.string.sort_rating
    Sort.NEWEST -> R.string.sort_newest
    Sort.RECENTLY_ADDED -> R.string.sort_recently_added
    Sort.TITLE -> R.string.sort_title
}

/** The titles of [filter], [PAGE] at a time. Another catalog is read as far as the one on screen went, which stays until then (B259). */
private class Pages(private val filter: BrowseFilter) {
    val items = mutableStateListOf<TitleCard>()
    var done by mutableStateOf(false)
    private var repo: CatalogRepository? = null
    private val one = Mutex()

    /** [swap] gets the new list and what puts it on screen. */
    suspend fun read(from: CatalogRepository, again: Boolean = false, swap: suspend (List<TitleCard>, () -> Unit) -> Unit) = one.withLock {
        if (repo === from && !again) return@withLock
        val fresh = mutableListOf<TitleCard>()
        var end: Boolean
        do {
            val before = fresh.size
            end = page(from, fresh)
        } while (!end && fresh.size < items.size && fresh.size > before)
        // Another sync closed it meanwhile: the next catalog is on its way.
        if (from.isClosed) return@withLock
        swap(fresh) {
            repo = from
            items.clear()
            items += fresh
            done = end
        }
    }

    suspend fun loadMore() = one.withLock {
        val from = repo ?: return@withLock
        if (done) return@withLock
        val all = items.toMutableList()
        val end = page(from, all)
        if (from.isClosed) return@withLock
        items += all.drop(items.size)
        done = end
    }

    /** Adds the page after [list] to it; true if it was the last one. */
    private suspend fun page(from: CatalogRepository, list: MutableList<TitleCard>): Boolean {
        val page = withContext(Dispatchers.IO) { from.browse(filter, list.size, PAGE) }
        val known = list.mapTo(HashSet()) { it.type to it.titleId }
        list += page.filter { known.add(it.type to it.titleId) }
        return page.size < PAGE
    }

    companion object { const val PAGE = 60 }
}

/**
 * Tells posters apart in a grid; a repeated one closes the app. Both ids: a saved card (My List) has no row id,
 * and a catalog's card may have no TMDB id.
 */
internal fun gridKey(c: TitleCard) = "${c.type}:${c.tmdbId}:${c.titleId}"

/**
 * Titles as a poster grid (Movies, Series, Search, My List, a collection). [done]: nothing more to load; until then
 * [onNearEnd] is called as the last rows come into view. Focus starts on the first poster when [autofocus].
 */
@Composable
fun TitleGrid(
    /** Null: the heading of those after it, TMDB's own (standard B358). */
    items: List<TitleCard?>, done: Boolean, grid: LazyGridState, nav: Navigator, modifier: Modifier = Modifier,
    autofocus: Boolean = false, empty: String = stringResource(R.string.nothing_here), onNearEnd: suspend () -> Unit = {},
    restore: FocusRestore = rememberFocusRestore(),
    /** Room at the top for a [fadeBar] overlaying the grid. */
    topInset: Dp = 0.dp,
    /** On a TV, says beside the focused poster what the title is ([PosterDetails]), with what [repo] knows of it. */
    beside: Boolean = false, repo: CatalogRepository? = null,
    /** Whether it is empty for want of a TMDB key (standard B990). Null: that can't be why. */
    needsTmdb: (() -> Boolean)? = null,
) {
    val tv = isTv()
    val details = if (beside && tv) remember(grid) { PosterDetails(grid) } else null
    details?.heading = items.indexOf(null)
    if (details != null) OpenAtRest(details, items, repo)
    val nearEnd by remember(grid) {
        derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= grid.layoutInfo.totalItemsCount - 12 }
    }
    LaunchedEffect(nearEnd, items.size, done) { if (nearEnd && !done) onNearEnd() }
    PrefetchPosters(grid, items.map { TmdbImages.poster(it?.posterPath) })
    when {
        items.isEmpty() && done -> {
            val add = LocalAddTmdb.current
            val needs by produceState(if (needsTmdb == null || add == null) false else null, repo) { if (value == null) value = withContext(Dispatchers.IO) { needsTmdb?.invoke() } }
            Box(modifier) { if (needs == true && add != null) NeedsTmdb(add, restore.entry) else if (needs != null) EmptyView(empty) }
        }
        items.isEmpty() -> Box(modifier) { LoadingView() }
        else -> LazyVerticalGrid(
            columns = GridCells.Adaptive(Specs.Poster.gridWidth()),
            state = grid,
            contentPadding = posterGridPadding(topInset),
            horizontalArrangement = Arrangement.spacedBy(Specs.Poster.gap()),
            verticalArrangement = Arrangement.spacedBy(Tokens.s2),
            modifier = modifier.fillMaxSize().onFocusChanged { restore.inGrid = it.hasFocus; if (!it.hasFocus) details?.focused = -1 },
            // The next rows are made while nothing moves, not in the frame that shows it.
            cacheWindow = remember { LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f) },
        ) {
            itemsIndexed(items, key = { _, it -> it?.let(::gridKey) ?: "more" }, span = { _, it -> GridItemSpan(if (it == null) maxLineSpan else 1) }) { i, item ->
                if (item == null) {
                    Text(
                        stringResource(R.string.search_more_tmdb), style = MaterialTheme.typography.titleLarge.overArt(), fontWeight = FontWeight.Bold,
                    )
                    return@itemsIndexed
                }
                val card = pictured(item, repo)
                val place = restore.placeOf(i, grid)
                val poster = @Composable { captionHidden: Boolean ->
                    PosterCard(
                        card.title, card.year?.toString(), TmdbImages.poster(card.posterPath), onClick = { nav.open(Route.Title(card)) },
                        modifier = if (place.entry) Modifier.focusRequester(restore.entry) else Modifier,
                        focusRequester = restore.requester.takeIf { place.last },
                        onFocused = { restore.focused(i); details?.focused = i; if (tv) HomeFocus.value = card },
                        onLongClick = { CardMenu.value = MenuFor(card) },
                        captionHidden = captionHidden,
                    )
                }
                if (details == null) poster(false) else BesidePoster(i, card, details, poster)
            }
            if (!done) item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().height(Specs.Toolbar.height * 2), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Tokens.accentFill)
                }
            }
        }
    }
    if (autofocus) FocusOnce(restore.requester, items.isNotEmpty())
}

/** Loads the posters of the next [Tokens.PREFETCH_ROWS] rows below the visible ones (docs/ui.md, "Image prefetch"). */
@Composable
fun PrefetchPosters(grid: LazyGridState, urls: List<String?>) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val latest by androidx.compose.runtime.rememberUpdatedState(urls)
    LaunchedEffect(grid) {
        androidx.compose.runtime.snapshotFlow {
            val visible = grid.layoutInfo.visibleItemsInfo
            val columns = visible.count { it.offset.y == visible.firstOrNull()?.offset?.y }.coerceAtLeast(1)
            Triple(visible.lastOrNull()?.index ?: -1, columns, visible.firstOrNull()?.size)
        }.collect { (last, columns, cell) ->
            val loader = coil3.SingletonImageLoader.get(context)
            for (i in last + 1..last + Tokens.PREFETCH_ROWS * columns) {
                val url = latest.getOrNull(i) ?: continue
                // At the cell's size, as the cards ask for it, so they find it in the memory cache.
                loader.enqueue(coil3.request.ImageRequest.Builder(context).data(url).apply { cell?.let { size(it.width, it.width * 3 / 2) } }.build())
            }
        }
    }
}

/** A chip naming the current choice; it opens the choices. [active]: the choice isn't the default one. */
@Composable
fun <T> FilterMenu(label: String, options: List<Pair<T, String>>, selected: T, active: Boolean, chipModifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val chip = remember { FocusRequester() }
    // Back on the chip once the menu closes: otherwise focus is lost and the remote's next press goes nowhere.
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (open) opened = true else if (opened) runCatching { chip.requestFocus() } }
    var bottom by remember { mutableStateOf(0) }
    Box(Modifier.onGloballyPositioned { bottom = it.boundsInWindow().bottom.toInt() }) {
        SelectChip(label, active, { open = true }, chipModifier.focusRequester(chip), open = open)
        if (open) ChoiceMenu(options, selected, bottom, { open = false }) { onSelect(it); open = false }
    }
}

/**
 * The choices of a [FilterMenu], under its chip and inside the screen. It scrolls when they don't fit; focus starts on [selected],
 * and Back or a tap outside closes it. [chipBottom]: in the window, in pixels.
 */
@Composable
private fun <T> ChoiceMenu(options: List<Pair<T, String>>, selected: T, chipBottom: Int, onDismiss: () -> Unit, onSelect: (T) -> Unit) {
    val density = LocalDensity.current
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val side = if (isTv()) Specs.NavBar.margin - Tokens.s1 else Tokens.s2
    val foot = safe.calculateBottomPadding() + if (isTv()) Tokens.overscanV else Tokens.s2
    val place = remember(density, side) { UnderChip(with(density) { side.roundToPx() }) }
    val chosen = remember { FocusRequester() }
    val below = with(density) { (LocalWindowInfo.current.containerSize.height - chipBottom).toDp() } - foot
    Popup(place, onDismiss, PopupProperties(focusable = true)) {
        // A popup is a window of its own and starts from the system's density, without the TV scale.
        CompositionLocalProvider(LocalDensity provides density) {
            val scroll = rememberScrollState()
            Column(
                Modifier.heldKeys().widthIn(Specs.Menu.minWidth, Specs.Menu.maxWidth).width(IntrinsicSize.Max)
                    .heightIn(max = below.coerceAtLeast(Specs.Menu.item + Tokens.s1 * 2))
                    .clip(Tokens.shapePanel).background(Tokens.surface).border(Tokens.hairline, Tokens.outline, Tokens.shapePanel)
                    .padding(vertical = Tokens.s1).fadeCut(scroll).verticalScroll(scroll),
            ) {
                // Removing the last matching title can leave the active filter outside the menu.
                val focusIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
                options.forEachIndexed { index, (value, text) ->
                    val control = if (value == selected) rememberControl(Tokens.onAccent, Tokens.accentFill) else rememberControl()
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Specs.Menu.item)
                            .then(if (index == focusIndex) Modifier.focusRequester(chosen) else Modifier)
                            .then(control.pressable(Tokens.shapeLabel) { onSelect(value) })
                            .padding(horizontal = Tokens.sMid),
                        horizontalArrangement = Arrangement.spacedBy(Tokens.s1), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (value == selected) Icon(Icons.Rounded.Check, null, Modifier.size(Specs.Chip.icon), control.content())
                        else Spacer(Modifier.size(Specs.Chip.icon))
                        val weight = if (value == selected) FontWeight.Bold else FontWeight.Normal
                        Label(text, control.content(), MaterialTheme.typography.labelLarge.copy(fontWeight = weight), Modifier.scrollIfCut())
                    }
                }
            }
            FocusOnce(chosen, true)
        }
    }
}

/** Right under the chip and from its left edge, moved in where the screen ends less [side] pixels. */
private class UnderChip(private val side: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset(anchorBounds.left.coerceAtMost(windowSize.width - side - popupContentSize.width).coerceAtLeast(0), anchorBounds.bottom)
}


/**
 * The cell the remote last rested on takes focus back when a screen opened over this one is closed: the system drops
 * focus while the tabs are hidden and hands it out as they return, usually to another cell. Give each cell
 * [requesterFor] and report focus with [focused].
 */
class FocusRestore {
    val requester = FocusRequester()
    /** On the first visible cell: where Down from a toolbar lands when [requester]'s cell has scrolled out of the grid. */
    val entry = FocusRequester()
    var last by mutableStateOf(0)
    /** The index to return to while a restore is pending; stray focus the system hands out meanwhile is ignored. */
    var restoreTo by mutableStateOf(-1)
    /** The grid has the focus now. */
    var inGrid = false
    /** Whose titles the grid shows ([CatalogRepository.providers]). */
    private var providers: Set<String>? = null
    /** A cell had the focus last, not the toolbar over the grid. */
    var rested = false

    fun requesterFor(i: Int): FocusRequester? = if (i == last) requester else null

    /** What a cell is to the focus: [entry] and [last]. */
    data class Place(val entry: Boolean, val last: Boolean)

    /** Of the cell [i]. Only those it changes for are composed again as the focus moves, not all on screen. */
    @Composable
    fun placeOf(i: Int, grid: LazyGridState): Place =
        remember(this, i, grid) { derivedStateOf { Place(i == grid.firstVisibleItemIndex, i == last) } }.value
    fun focused(i: Int) { if (restoreTo < 0) { last = i; rested = true } }

    /**
     * [show] puts [new] in place of [old], the same list read again: the focus stays on its title or, if it has gone, on the
     * one that takes its place, at the same height on the screen (B259).
     */
    suspend fun <T> swap(grid: LazyGridState, old: List<T>, new: List<T>, id: (T) -> Any, of: Set<String>, show: () -> Unit) {
        val from = if (restoreTo >= 0) restoreTo else last
        val title = old.getOrNull(from)?.let(id)
        // Of other providers it is another list, which starts at its beginning.
        val another = providers.let { it != null && it != of }
        providers = of
        val to = if (another) 0 else new.indexOfFirst { id(it) == title }.takeIf { it >= 0 } ?: from.coerceAtMost(new.lastIndex).coerceAtLeast(0)
        val cell = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == from }
        val had = inGrid
        show()
        last = to
        if (another) grid.requestScrollToItem(0)
        else if (cell != null && old.isNotEmpty() && new.isNotEmpty()) grid.requestScrollToItem(to, -cell.offset.y)
        // Under another screen: it comes back to it later.
        if (restoreTo >= 0) restoreTo = to
        else if (had && new.isNotEmpty()) try {
            restoreTo = to
            repeat(2) { androidx.compose.runtime.withFrameNanos { } }
            runCatching { requester.requestFocus() }
        } finally { restoreTo = -1 }
    }
}

@Composable
fun rememberFocusRestore(restore: FocusRestore = remember { FocusRestore() }): FocusRestore {
    val shown = LocalScreenShown.current
    LaunchedEffect(shown) {
        if (!shown) restore.restoreTo = restore.last
        else if (restore.restoreTo >= 0) {
            restore.last = restore.restoreTo
            // The system may hand out focus again after the first request: ask a few times.
            for (wait in longArrayOf(0, 120, 300)) {
                kotlinx.coroutines.delay(wait)
                androidx.compose.runtime.withFrameNanos { }
                runCatching { restore.requester.requestFocus() }
            }
            restore.restoreTo = -1
        }
    }
    return restore
}
