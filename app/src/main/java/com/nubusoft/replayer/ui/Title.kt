// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import com.nubusoft.replayer.catalog.byLanguage
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.onFocusChanged
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.Asked
import com.nubusoft.replayer.addon.FilesOf
import com.nubusoft.replayer.data.Wanted
import com.nubusoft.replayer.data.Playback
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onPlaced
import coil3.compose.AsyncImage
import com.nubusoft.replayer.catalog.TmdbImages
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import com.nubusoft.replayer.data.decimal
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.Credits
import com.nubusoft.replayer.catalog.Episode
import com.nubusoft.replayer.catalog.EpisodeInfo
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.PlaybackPrefs
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.catalog.SourceInfo
import com.nubusoft.replayer.catalog.Sound
import com.nubusoft.replayer.catalog.SourceFilter
import com.nubusoft.replayer.catalog.SourcePicker
import com.nubusoft.replayer.catalog.filteredBy
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.catalog.TitleDetail
import com.nubusoft.replayer.data.titleKey
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.player.Ahead
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.player.unreadableText
import com.nubusoft.replayer.player.PlayRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A title: details and actions over its backdrop, the poster on the right (TV); its files on request (best for this device first); picking one plays it.
 */
@Composable
fun TitleScreen(repo: CatalogRepository, saved: TitleCard, nav: Navigator, openedAt: MutableState<Opened?>, files: Boolean = false, blocked: Pair<Int, Int>? = null) {
    var detail by remember { mutableStateOf<TitleDetail?>(null) }
    var missing by remember { mutableStateOf(false) }
    // Retry: they are asked for again while the page stays.
    var asked by remember { mutableStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(repo, saved, asked) {
        asking = true
        val d = withContext(Dispatchers.IO) {
            val id = repo.find(saved)?.titleId
            id?.let { repo.detail(it) }
        }
        detail = d
        missing = d == null
        asking = false
    }
    val d = detail
    // Until the page has something to focus, this holds it: left behind, the remote would act on the hidden tab.
    var settled by remember(d?.filesFailed) { mutableStateOf(false) }
    if (!settled) {
        val waiting = remember { FocusRequester() }
        Box(Modifier.focusRequester(waiting).focusable())
        FocusOnce(waiting, true)
    }
    when {
        missing -> EmptyView(stringResource(R.string.title_gone))
        d == null -> LoadingView()
        // Afresh when the files come at last: its season and its focus depend on them.
        else -> androidx.compose.runtime.key(d.filesFailed) { TitleBody(repo, d, nav, openedAt, files, blocked, asking, asked, onRetry = { if (!asking) asked++ }) { settled = true } }
    }
}

@Composable
private fun TitleBody(repo: CatalogRepository, d: TitleDetail, nav: Navigator, openedAt: MutableState<Opened?>, files: Boolean, blocked: Pair<Int, Int>?, asking: Boolean, asked: Int, onRetry: () -> Unit, onFocused: () -> Unit) {
    val card = d.card
    LaunchedEffect(card.tmdbId) { withContext(Dispatchers.IO) { com.nubusoft.replayer.data.TmdbLogos.ensure(card.type, card.tmdbId) } }
    val prefsStore = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val prefsRev = prefsStore.revision.intValue
    val logo = readableLogo(com.nubusoft.replayer.data.TmdbLogos.url(card.type, card.tmdbId, prefsStore.logoOrder))
    val prefs = prefsStore.playback(d.originalLanguage)
    // The episode Continue watching shows for this series: Play starts it, and the page opens on its season.
    val library = LocalLibrary.current
    val continueAt = remember(card.titleId) {
        library.watching().firstOrNull { titleKey(it.playing.card) == titleKey(card) }?.playing
            ?.takeIf { p -> p.season != null && d.seasons.any { it.number == p.season } }
    }
    // Season 0 (specials) exists in some titles but should not be the default; prefer the first real season.
    var opened by openedAt
    var season by remember { mutableStateOf((blocked?.first ?: opened?.season)?.takeIf { s -> d.seasons.any { it.number == s } } ?: continueAt?.season ?: (d.seasons.firstOrNull { it.number > 0 } ?: d.seasons.firstOrNull())?.number) }
    var movieFiles by remember { mutableStateOf<List<Source>>(emptyList()) }
    var info by remember(season) { mutableStateOf(emptyMap<Int, EpisodeInfo>()) }
    var episodes by remember { mutableStateOf<List<Episode>>(emptyList()) }
    var others by remember { mutableStateOf<List<Source>>(emptyList()) }
    var inOthers by remember { mutableStateOf(opened?.file != null) }
    var read by remember { mutableStateOf(false) }
    val addons = repo.addons
    val answers = addons?.revision?.intValue
    LaunchedEffect(card.titleId, season, prefs, answers) {
        // Read off the main thread, shown from it: a list that changes while it is being measured crashes.
        if (card.type == MediaType.MOVIE) movieFiles = withContext(Dispatchers.IO) { SourcePicker.rank(repo.movieSources(card.titleId), prefs, Playback.deviceCaps()) }
        else {
            val (found, told, rest) = withContext(Dispatchers.IO) { Triple(season?.let { repo.episodes(card.titleId, it) }.orEmpty(), season?.let { repo.episodeInfo(card.titleId, it) }.orEmpty(), repo.others(card.titleId)) }
            episodes = found; info = told; others = rest
        }
        read = true
    }
    val scope = rememberCoroutineScope()
    // TV: the files (or episodes) in a dialog when asked for; phone and tablet: always listed below.
    val tv = isTv()
    var showList by remember { mutableStateOf(tv && files && !d.filesFailed) }
    val pick: (Source) -> Unit = { s ->
        // A touch screen comes back from the player to the page that it left.
        if (tv) { showList = false; opened = null }
        val req = PlayRequest(card, s.uri, s.season, s.episode, s.hdr, s.fps, stereo = s.stereo)
        scope.launch {
            val next = if (s.season != null) withContext(Dispatchers.IO) { nextEpisode(repo, req, prefs) } else null
            nav.open(Route.Play(req, next = next))
        }
    }
    val playFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    val listAction = remember { FocusRequester() }
    val listFirst = remember { FocusRequester() }
    /** The page put the focus on that button, for want of a Play, and it is still there. */
    var gaveList by remember { mutableStateOf(false) }
    var onList by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(emptySet<SourceFilter>()) }
    val caps = remember { Playback.deviceCaps() }
    // With what each file's header says, also when it was read just now: one that turns out not to play here is no longer
    // the best. The list keeps its order until the page opens again, so nothing moves under the finger.
    fun bestOf(sources: List<Source>) = SourcePicker.best(sources.map(FileFactsStore::apply), prefs, caps)
    // The episode that Play takes: the one that could not follow the last by itself, else the one in Continue watching, else the season's first.
    val episode = episodes.firstOrNull { it.season == blocked?.first && it.episode == blocked.second }
        ?: episodes.firstOrNull { it.season == continueAt?.season && it.episode == continueAt.episode } ?: episodes.firstOrNull()
    val best = if (card.type == MediaType.MOVIE) bestOf(movieFiles) else episode?.let { bestOf(it.sources) }
    // The addons are asked for what Play takes and for nothing else (standard B956, B957).
    val inPlay = if (card.type == MediaType.MOVIE) movieFiles else episode?.sources.orEmpty()
    val wantedFiles = if (card.type == MediaType.MOVIE) FilesOf(card.type, card.tmdbId) else episode?.let { FilesOf(card.type, card.tmdbId, it.season, it.episode) }
    val asks = card.tmdbId > 0 && addons != null && wantedFiles != null && repo.canAsk(card.type)
    val state = if (asks) addons.state(wantedFiles) else Asked.DONE
    LaunchedEffect(addons, wantedFiles, asks, asked) { if (asks) addons.ask(wantedFiles, retry = asked > 0) }
    /** Nothing to play yet, and somebody may still have it, or has just said so. */
    val coming = best == null && asks && (state == Asked.NOT || state == Asked.WAITING || inPlay.none { Addons.isOne(it.uri) } && addons.files(wantedFiles).isNotEmpty())
    val failed = !coming && inPlay.isEmpty() && (d.filesFailed || state == Asked.FAILED)
    // Then there is no Play, which would only end in an error; the list still lets each one be tried. Nor when that episode has no
    // file that plays here: no other is played in its place (standard B329).
    val unplayable = if (card.type == MediaType.MOVIE) nonePlayable(movieFiles, prefs.stereo2d) else episode != null && best == null
    // What Play starts is got ready while the focus rests on it; on touch screens, which have none, while the page is open.
    fun wanted(s: Source) = PlayRequest(card, s.uri, s.season, s.episode).wanted(library)
    var onPlay by remember { mutableStateOf(!tv) }
    // Not under the list of files: a touch gives the page the focus back while the list is open.
    val restsOnPlay = onPlay && !(tv && showList) && opened == null
    LaunchedEffect(best?.uri, unplayable, restsOnPlay) { if (restsOnPlay && best != null && !unplayable) Ahead.preparer.focus(wanted(best)) }
    DisposableEffect(Unit) { onDispose { Ahead.preparer.left() } }

    val told = corrected(repo, card)
    val phone = isPhone()
    var logoFailed by remember(logo) { mutableStateOf(false) }
    val heroHead: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
            // Phone has no poster column, so the clearlogo takes the title's place here; the text is the fallback.
            if (phone && logo != null && !logoFailed) {
                TitleLogo(logo, card.title, Modifier.fillMaxWidth().height(Specs.TitlePage.logoHeight), Alignment.CenterStart) { logoFailed = true }
            } else {
                Text(card.title, style = MaterialTheme.typography.displaySmall.overArt(), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val tags: @Composable () -> Unit = {
                if (told.best != Quality.UNKNOWN) Tag(qualityLabel(told.best))
                if (told.hasHdr) Tag("HDR")
                Sound.spatial(movieFiles.map(FileFactsStore::apply)).forEach { Tag(it.label) }
            }
            val info: @Composable (Modifier) -> Unit = { m ->
                Text(
                    listOfNotNull(card.year?.toString(), d.durationSec?.let { "${it / 60} min" }, card.rating?.let { "★ " + decimal(it) }, d.genres.take(3).joinToString(", ").ifEmpty { null })
                        .joinToString(" · "),
                    color = Tokens.textSecondary, style = MaterialTheme.typography.titleSmall.overArt(),
                    modifier = m,
                )
            }
            // The tags that don't fit after the text go on in the next line, instead of squeezing it.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Tokens.s1), verticalArrangement = Arrangement.spacedBy(Tokens.sHalf), itemVerticalAlignment = Alignment.CenterVertically) {
                info(Modifier)
                tags()
            }
            if (d.originalTitle.isNotBlank() && d.originalTitle != card.title) Text(d.originalTitle, style = LocalTextStyle.current.overArt(), color = Tokens.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val heroDescription: @Composable (Modifier) -> Unit = { modifier ->
        // Tv and tablet have the room: let it run several lines instead of cutting it short with space to spare.
        Text(
            d.overview, color = Tokens.textPrimary, style = MaterialTheme.typography.bodyLarge.overArt(), maxLines = if (tv) Specs.TitlePage.OVERVIEW_LINES_TV else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis, modifier = modifier,
        )
    }
    val playButton: @Composable () -> Unit = {
        if (coming) Text(stringResource(R.string.addon_looking), color = Tokens.textPrimary, style = LocalTextStyle.current.overArt())
        else if (failed) {
            if (asking) CircularProgressIndicator(Modifier.size(Tokens.s3))
            else Text(stringResource(R.string.files_failed), color = Tokens.textPrimary, style = LocalTextStyle.current.overArt())
            TvButton(onRetry, Modifier.fillMaxWidth().focusRequester(retryFocus)) {
                Text(stringResource(R.string.retry))
                Spacer(Modifier.weight(1f))
            }
        } else if (read && inPlay.isEmpty() && others.none { episode == null || it.season == episode.season })
            Text(stringResource(if (card.type == MediaType.SERIES && episode == null && addons?.givesTitles == true) R.string.addon_no_episodes else R.string.addon_no_files), color = Tokens.textPrimary, style = LocalTextStyle.current.overArt())
        else if (unplayable) Text(stringResource(R.string.title_unplayable), color = Tokens.textPrimary, style = LocalTextStyle.current.overArt())
        else if (best != null) TvButton({ pick(best) }, Modifier.fillMaxWidth().focusRequester(playFocus).onFocusChanged {
            if (tv) { if (onPlay && !it.isFocused) Ahead.preparer.leave(wanted(best)); onPlay = it.isFocused }
        }) {
            Icon(Icons.Rounded.PlayArrow, null, Modifier.padding(end = Tokens.s1))
            Text(
                if (best.season != null && best.episode != null) stringResource(R.string.play_episode, best.season, best.episode)
                else if (best.quality == Quality.UNKNOWN) stringResource(R.string.play)
                else stringResource(R.string.play_quality, qualityLabel(best.quality)),
            )
            Spacer(Modifier.weight(1f))
        }
    }
    val heroActions: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.widthIn(max = Specs.Button.columnWidth).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
            playButton()
            if (!tv) {
                TouchActions(repo, card, prefs, nav, scope)
                return@Column
            }
            @Suppress("UNUSED_VARIABLE") val rev = library.revision.intValue
            val listed = library.inMyList(card)
            TvTextButton({ library.setInMyList(card, !listed) }, Modifier.fillMaxWidth(), overArt = true) {
                Icon(if (listed) Icons.Rounded.Check else Icons.Rounded.Add, null, Modifier.padding(end = Tokens.s1))
                Text(stringResource(if (listed) R.string.in_my_list else R.string.add_to_my_list))
                Spacer(Modifier.weight(1f))
            }
            val w = rememberWatchedToggle(repo, card)
            TvTextButton({ w.toggle() }, Modifier.fillMaxWidth(), enabled = w.watched != null, overArt = true) {
                Icon(if (w.watched == true) Icons.Rounded.Check else Icons.Rounded.Visibility, null, Modifier.padding(end = Tokens.s1))
                Text(stringResource(if (w.watched == true) R.string.watched else R.string.mark_watched))
                Spacer(Modifier.weight(1f))
            }
            if (card.type == MediaType.SERIES) {
                val random = rememberRandomEpisode(repo, card, prefs, nav, scope)
                TvTextButton(random.press, Modifier.fillMaxWidth(), overArt = true) {
                    Icon(Icons.Rounded.Casino, null, Modifier.padding(end = Tokens.s1))
                    Text(stringResource(R.string.random_episode_here))
                    Spacer(Modifier.weight(1f))
                }
                if (random.none) RandomNone()
            }
            TvTextButton({ showList = true }, Modifier.fillMaxWidth().focusRequester(listAction).onFocusChanged { onList = it.isFocused }, overArt = true) {
                Icon(Icons.Rounded.VideoLibrary, null, Modifier.padding(end = Tokens.s1))
                Text(if (card.type == MediaType.MOVIE) stringResource(R.string.files_n, movieFiles.size) else stringResource(R.string.episodes))
                Spacer(Modifier.weight(1f))
            }
        }
    }
    // Tv and tablet: the three pieces stacked as one block.
    val hero: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
            heroHead(Modifier)
            // Measured last on TV: it gets what the buttons leave, and is cut to whole lines (standard B331).
            if (d.overview.isNotBlank()) heroDescription(if (tv) Modifier.weight(1f, fill = false) else Modifier)
            CreditsLine(d.credits, MaterialTheme.typography.bodyMedium.overArt())
            heroActions(Modifier.padding(top = Tokens.s2))
        }
    }
    val showOthers = others.isNotEmpty() && (inOthers || d.seasons.isEmpty())
    // The chosen season is always in sight: a long series can open on its 19th.
    val seasonsAt = rememberScrollState()
    val seasons: @Composable (PaddingValues) -> Unit = { edges ->
        if (card.type == MediaType.SERIES && (d.seasons.isNotEmpty() || others.isNotEmpty())) {
            var chosenAt by remember { mutableStateOf(0..0) }
            fun Modifier.marked(chosen: Boolean) = if (chosen) onPlaced { val x = it.positionInParent().x.toInt(); chosenAt = x..x + it.size.width } else this
            Choices { landing ->
                // Not lazy: the chosen season has to be there for the focus, however far the row was scrolled.
                Row(
                    Modifier.fillMaxWidth().padding(bottom = if (phone) 0.dp else Tokens.s2).then(landing).horizontalScroll(seasonsAt).padding(edges),
                    horizontalArrangement = Arrangement.spacedBy(Tokens.s1),
                ) {
                    d.seasons.forEach { s ->
                        val chosen = !showOthers && s.number == season
                        SelectChip(stringResource(R.string.season_n, s.number), chosen, { season = s.number; inOthers = false }, Modifier.marked(chosen), overArt = !tv)
                    }
                    if (others.isNotEmpty()) SelectChip(stringResource(R.string.season_other), showOthers, { inOthers = true }, Modifier.marked(showOthers), overArt = !tv)
                }
            }
            val config = LocalConfiguration.current
            val margins = with(LocalDensity.current) { (edges.calculateLeftPadding(LayoutDirection.Ltr) + edges.calculateRightPadding(LayoutDirection.Ltr)).roundToPx() }
            LaunchedEffect(season, showOthers, config.orientation) {
                withFrameNanos { }
                // Only the row: bringing the chip into view would scroll the page too.
                if (chosenAt.first < seasonsAt.value || chosenAt.last + margins > seasonsAt.value + seasonsAt.viewportSize) seasonsAt.scrollTo(chosenAt.first)
            }
        }
    }
    val lines = if (card.type == MediaType.MOVIE) emptyList() else if (showOthers) otherLines(others) else episodeLines(card, episodes, info)
    /** The one that was open: Back returns to it (standard B332). */
    var left by remember { mutableStateOf(opened) }
    val open: (SeriesLine) -> Unit = { left = it.at; opened = it.at }
    /** The list of episodes opens on the one that was open, else on the one that Play takes. */
    val lineAt = (left ?: episode?.let { Opened(it.season, it.episode) }).let { at -> lines.indexOfFirst { it.at == at } }.coerceAtLeast(0)
    // Its addons are asked as it opens, and for no other (standard B333); what is asked isn't lost by going back at once.
    val openedFiles = opened?.takeIf { it.file == null && card.tmdbId > 0 && addons != null && repo.canAsk(card.type) }?.let { FilesOf(card.type, card.tmdbId, it.season, it.episode) }
    LaunchedEffect(openedFiles) { if (openedFiles != null) scope.launch { addons?.ask(openedFiles, retry = true) } }
    fun looking(state: Asked?) = state == Asked.NOT || state == Asked.WAITING
    val phoneRows: LazyListScope.() -> Unit = {
        if (card.type == MediaType.MOVIE) fileRows(movieFiles, emptySet(), best, asks && state == Asked.WAITING, null, ::wanted, pick)
        else items(lines, key = { it.key }) { l -> EpisodeLine(l, null) { open(l) } }
    }
    val spacing = Arrangement.spacedBy(if (tv) 0.dp else Tokens.s1)
    /** Files under their filters, opening on [top], the one that Play takes (standard B316), whose row has [first]. [above]: what goes before them in the list, if anything. */
    val fileList: @Composable (Modifier, List<Source>, Source?, Boolean, FocusRequester, (LazyListScope.() -> Unit)?) -> Unit = { modifier, all, top, looking, first, above ->
        Column(modifier) {
            val listed = all.map(FileFactsStore::apply) // Read again here: one may have been read since the page opened.
            val useful = remember(listed) { SourceFilter.useful(listed) }
            // Those chosen for another episode may not exist in this one.
            val chosen = filters.intersect(useful.toSet())
            if ((tv || card.type == MediaType.SERIES) && useful.isNotEmpty()) {
                Choices(filters = true) { landing ->
                    Row(Modifier.fillMaxWidth().padding(bottom = Tokens.s2).then(landing).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Tokens.s1)) {
                        useful.forEach { f -> SelectChip(filterLabel(f), f in chosen, { filters = SourceFilter.toggle(chosen, f) }, overArt = !tv) }
                    }
                }
            }
            if (chosen.isNotEmpty() && listed.filteredBy(chosen).isEmpty()) {
                Text(stringResource(R.string.no_files_match), color = Tokens.textMuted, modifier = Modifier.padding(vertical = Tokens.s3))
            }
            val from = listed.filteredBy(chosen).startAt(top)
            // What is above it stays in sight, to say that there is more.
            val start = (if (above == null) from - 1 else from).coerceAtLeast(0)
            val position = remember(listed.isEmpty()) { LazyListState(start) }
            // Rows have keys, so without this the list would stay at the row it had on top.
            LaunchedEffect(position, chosen) { position.scrollToItem(start) }
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().fadeCut(position), position, verticalArrangement = spacing) {
                above?.invoke(this)
                fileRows(all, chosen, top, looking, first, ::wanted, pick)
            }
        }
    }
    /** The first step of a series (standard B332), or a film's files. */
    val list: @Composable (Modifier) -> Unit = { modifier ->
        if (card.type == MediaType.MOVIE) fileList(modifier, movieFiles, best, asks && state == Asked.WAITING, listFirst, null)
        else Column(modifier) {
            seasons(PaddingValues())
            val from = lineAt
            // A line above it stays in sight, to say that there are more.
            val position = remember(lines.firstOrNull()?.at) { LazyListState((from - 1).coerceAtLeast(0)) }
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().fadeCut(position), position, verticalArrangement = spacing) {
                items(lines.size, key = { lines[it].key }) { i -> EpisodeLine(lines[i], if (i == from) listFirst else null) { open(lines[i]) } }
            }
            if (tv) FocusLaidOut(listFirst, lines.isNotEmpty())
        }
    }
    val openedLine = opened?.let { o -> (if (o.file != null) otherLines(others) else episodeLines(card, episodes, info)).firstOrNull { it.at == o } }
    val openedTitle = opened?.let { openedTitle(card, it, openedLine?.name.orEmpty()) }
    /** The second step: the files of what was opened. */
    val openedList: @Composable (Modifier) -> Unit = { modifier ->
        // Their order is the one they had as they came: reading one moves nothing.
        val sources = openedLine?.sources.orEmpty()
        val ranked = remember(sources) { SourcePicker.rank(sources, prefs, caps) }
        val top = bestOf(sources)
        val answer = if (openedFiles != null) addons?.state(openedFiles) else null
        val failed = ranked.isEmpty() && answer == Asked.FAILED
        val first = remember { FocusRequester() }
        fileList(modifier, ranked, top, looking(answer), first) {
            if (top != null) item(key = "play") { PlayLine(top, ::wanted) { pick(top) } }
            else if (failed) item(key = "failed") {
                Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
                    Text(stringResource(R.string.files_failed))
                    TvButton({ scope.launch { addons?.ask(openedFiles!!, retry = true) } }, Modifier.focusRequester(first)) { Text(stringResource(R.string.retry)) }
                }
            }
            else if (read && ranked.isEmpty() && !looking(answer)) item(key = "none") { Text(stringResource(R.string.addon_no_files), Modifier.padding(Tokens.s2), Tokens.textMuted) }
        }
        if (tv) FocusLaidOut(first, ranked.isNotEmpty() || failed)
    }
    val poster: @Composable (Modifier) -> Unit = { modifier ->
        // The clearlogo (docs/ui.md), same as Home's hero, above the poster — never over its artwork.
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            if (logo != null) {
                TitleLogo(logo, card.title, Modifier.fillMaxWidth().height(Specs.TitlePage.logoHeight).padding(bottom = Tokens.s2))
            }
            Box(Modifier.weight(1f, fill = false).aspectRatio(Specs.Poster.RATIO).shadow(Specs.TitlePage.posterElevation, Tokens.shapePanel, clip = true).background(Tokens.surfaceHigh)) {
                AsyncImage(TmdbImages.posterLarge(card.posterPath), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
    val tablet = !tv && !phone
    val paged = !tv && opened != null
    Box(if (paged) Modifier.fillMaxSize().hidden() else Modifier.fillMaxSize()) { if (tablet) {
        // Tablet: a text column with a readable measure (details, then the files below), the poster at the right as on TV.
        BoxWithConstraints(Modifier.fillMaxSize()) { val heroMax = maxHeight * Specs.TitlePage.DETAILS_MAX_HEIGHT; Row(Modifier.fillMaxSize().padding(horizontal = Tokens.s2), horizontalArrangement = Arrangement.spacedBy(Tokens.s4)) {
            Column(Modifier.weight(1f).widthIn(max = Specs.TitlePage.columnMax).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Tokens.s3)) {
                val scroll = rememberScrollState()
                hero(Modifier.fillMaxWidth().heightIn(max = heroMax).fadeCut(scroll).verticalScroll(scroll))
                list(Modifier.weight(1f, fill = false).listPanel(TmdbImages.backdrop(card.backdropPath) != null))
            }
            Box(Modifier.weight(Specs.TitlePage.POSTER_WIDTH_TABLET).fillMaxHeight(), contentAlignment = Alignment.Center) {
                poster(Modifier.fillMaxHeight(Specs.TitlePage.POSTER_HEIGHT))
            }
        } }
    } else if (tv) {
        // Top-aligned: a short overview should leave the gap below it, not centered as blank space front and back.
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Tokens.s4)) {
            hero(Modifier.weight(1f).padding(top = Tokens.s4))
            Box(Modifier.weight(Specs.TitlePage.POSTER_WIDTH_TV).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                poster(Modifier.fillMaxHeight(Specs.TitlePage.POSTER_HEIGHT))
            }
        }
    } else {
        PhoneTitle(
            overview = d.overview,
            credits = { CreditsLine(d.credits, MaterialTheme.typography.bodyMedium.overArt()) },
            head = { heroHead(Modifier.fillMaxWidth()) },
            actions = {
                playButton()
                TouchActions(repo, card, prefs, nav, scope)
            },
            seasons = seasons, rows = phoneRows,
            start = if (card.type == MediaType.MOVIE) movieFiles.startAt(best).takeIf { movieFiles.isNotEmpty() } else lineAt.takeIf { lines.isNotEmpty() },
        )
    } }
    if (paged) {
        BackHandler { opened = null }
        OpenedPage(openedTitle.orEmpty(), { opened = null }) { openedList(if (tablet) Modifier.widthIn(max = Specs.TitlePage.columnMax).listPanel(TmdbImages.backdrop(card.backdropPath) != null) else Modifier) }
    }
    val canPlay = best != null && !unplayable
    val onlyList = tv && read && !canPlay && !failed
    // What comes late takes the focus from nobody who has moved it from where the page put it, nor from the list of files.
    val keys = keyInput()
    LaunchedEffect(onlyList) { if (onlyList) gaveList = true }
    LaunchedEffect(canPlay, failed, keys) {
        if (keys && (canPlay || failed) && !(tv && showList) && (!gaveList || onList)) runCatching { (if (canPlay) playFocus else retryFocus).requestFocus() }
    }
    FocusOnce(listAction, onlyList)
    val settled = canPlay || onlyList || failed
    LaunchedEffect(settled) { if (settled) onFocused() }
    if (tv && showList) FilesDialog(
        openedTitle ?: (card.title + " · " + if (card.type == MediaType.MOVIE) stringResource(R.string.files_n, movieFiles.size) else stringResource(R.string.episodes)),
        onDismiss = {
            if (opened != null) opened = null
            else { showList = false; filters = emptySet(); left = null; inOthers = false; runCatching { listAction.requestFocus() } }
        },
    ) {
        if (opened != null) openedList(Modifier) else list(Modifier)
        if (card.type == MediaType.MOVIE) FocusLaidOut(listFirst, movieFiles.isNotEmpty())
    }
}

/** [card] with the quality and HDR that its files' headers say, from the moment one is read (standard F121). */
@Composable
internal fun corrected(repo: CatalogRepository, card: TitleCard): TitleCard {
    var told by remember(card) { mutableStateOf(card) }
    val read = FileFactsStore.revision.intValue
    LaunchedEffect(repo, card, read) { told = withContext(Dispatchers.IO) { repo.corrected(card) } }
    return told
}

private fun nonePlayable(files: List<Source>, stereo2d: Boolean) = files.isNotEmpty() && files.none { FileFactsStore.apply(it).plays(stereo2d) }

/** Where a list of files opens: on [top], the one that Play takes, or on the first where it isn't there (standard B316). */
private fun List<Source>.startAt(top: Source?) = indexOfFirst { it.uri == top?.uri }.coerceAtLeast(0)

/** The files of a film, of an episode or of what belongs to none: only those that pass [chosen]. [first]: for the row it opens on. */
private fun LazyListScope.fileRows(files: List<Source>, chosen: Set<SourceFilter>, best: Source?, looking: Boolean, first: FocusRequester?, wanted: (Source) -> Wanted, pick: (Source) -> Unit) {
    val shown = files.map(FileFactsStore::apply).filteredBy(chosen)
    val from = shown.startAt(best)
    items(shown.size, key = { shown[it].linkId }) { i ->
        SourceRow(shown[i], best = shown[i].uri == best?.uri, focus = if (i == from) first else null, wanted = { wanted(shown[i]) }) { pick(shown[i]) }
    }
    if (looking) item(key = "looking") { Text(stringResource(R.string.addon_looking), Modifier.padding(Tokens.s2), Tokens.textMuted) }
}

/** What stands above the files in a phone held upright: head, actions, overview and seasons, one item each. */
private const val PHONE_ITEMS_ABOVE = 4

/**
 * A phone's title page: upright, one list from the title to the last file, so nothing is squeezed by what stands above it.
 * On its side, two of them: the title and its actions at the left, the files at the right, which open on the row [start] (null until there are
 * any); upright the page opens on the title and its Play. Turning it keeps the place.
 */
@Composable
private fun PhoneTitle(overview: String, credits: @Composable () -> Unit, head: @Composable () -> Unit, actions: @Composable () -> Unit, seasons: @Composable (PaddingValues) -> Unit, rows: LazyListScope.() -> Unit, start: Int?) {
    val sideways = isPhoneSideways()
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val dir = LocalLayoutDirection.current
    val left = safe.calculateLeftPadding(dir) + Tokens.s2
    val right = safe.calculateRightPadding(dir) + Tokens.s2
    val strip = safe.calculateTopPadding()
    val top = strip + Tokens.s1
    val bottom = safe.calculateBottomPadding() + Tokens.s2
    val page = rememberLazyListState()
    val files = rememberLazyListState()
    val details = rememberScrollState()
    var open by remember { mutableStateOf(false) }
    var was by remember { mutableStateOf(sideways) }
    if (was != sideways) SideEffect {
        was = sideways
        // The seasons are the first item at the side and the last one above the files upright.
        if (sideways) files.requestScrollToItem((page.firstVisibleItemIndex - PHONE_ITEMS_ABOVE + 1).coerceAtLeast(0))
        else if (files.canScrollBackward) page.requestScrollToItem(files.firstVisibleItemIndex + PHONE_ITEMS_ABOVE - 1)
    }
    // The seasons are an item before the rows: the one above it stays in sight.
    LaunchedEffect(start != null) { if (start != null && sideways && !files.canScrollBackward) files.scrollToItem(start) }
    val more: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
            Overview(overview, open) { open = !open }
            credits()
        }
    }
    if (sideways) Row(Modifier.fillMaxSize().padding(start = left, end = right), horizontalArrangement = Arrangement.spacedBy(Tokens.s3)) {
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(details).padding(top = top, bottom = bottom), verticalArrangement = Arrangement.spacedBy(Tokens.s2)) {
            head(); actions(); more()
        }
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), files, PaddingValues(top = top + Tokens.s1, bottom = bottom), verticalArrangement = Arrangement.spacedBy(Tokens.sHalf)) {
            item { Box(Modifier.pastMargins(0.dp, Tokens.s2)) { seasons(PaddingValues(end = Tokens.s2)) } }
            rows()
        }
    } else LazyColumn(Modifier.fillMaxSize(), page, PaddingValues(start = left, end = right, top = top, bottom = bottom), verticalArrangement = Arrangement.spacedBy(Tokens.sHalf)) {
        item { head() }
        item { Column(Modifier.padding(top = Tokens.s1), verticalArrangement = Arrangement.spacedBy(Tokens.s1)) { more() } }
        item { Column(Modifier.padding(vertical = Tokens.s1), verticalArrangement = Arrangement.spacedBy(Tokens.s1)) { actions() } }
        item { Box(Modifier.pastMargins(left, right)) { seasons(PaddingValues(start = left, end = right)) } }
        rows()
    }
    // Scrolled under the system's buttons and the clock, not mixed up with them.
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.fillMaxWidth().height(safe.calculateBottomPadding() + Tokens.s1).fadeBarBottom())
    }
    if ((if (sideways) files else page).canScrollBackward || sideways && details.canScrollBackward) {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().height(strip).background(Tokens.background.copy(alpha = Tokens.FADE_BAR_ALPHA)))
            if (sideways) Row(Modifier.padding(start = left, top = strip, end = right), horizontalArrangement = Arrangement.spacedBy(Tokens.s3)) {
                CutFade(Modifier.weight(1f)) { details.value - Tokens.s1.toPx() }
                // As far as its seasons go.
                CutFade(Modifier.weight(1f).pastMargins(0.dp, Tokens.s2)) { files.cutUnder(strip.toPx()) }
            } else CutFade(Modifier.padding(top = strip)) { page.cutUnder(strip.toPx()) }
        }
    }
}

/** How much of the row that passes under a strip [strip] pixels high is cut there. */
private fun LazyListState.cutUnder(strip: Float) =
    cutRowFade(layoutInfo.run { visibleItemsInfo.map { (it.offset - viewportStartOffset - strip).roundToInt() } }, Float.MAX_VALUE)

/** The fade under the strip behind the clock: up to 16, never taller than what is [cut] there (standard B34). */
@Composable
private fun CutFade(modifier: Modifier, cut: Density.() -> Float) = Box(
    modifier.fillMaxWidth().layout { m, c ->
        val p = m.measure(c.copy(minHeight = 0, maxHeight = cut().coerceIn(0f, Tokens.s2.toPx()).roundToInt()))
        layout(p.width, p.height) { p.place(0, 0) }
    }.fillMaxHeight().fadeBar(),
)

/** A row that scrolls sideways runs to the edges of the screen, past the page's own margins. */
private fun Modifier.pastMargins(left: Dp, right: Dp) = layout { m, c ->
    val width = c.maxWidth + (left + right).roundToPx()
    val p = m.measure(c.copy(minWidth = width, maxWidth = width))
    layout(c.maxWidth, p.height) { p.place(-left.roundToPx(), 0) }
}

/** Who made it, in one line of text (standard B336): nothing when nobody says. */
@Composable
internal fun CreditsLine(credits: Credits, style: TextStyle) {
    val by = credits.by.ifEmpty { null }?.let { stringResource(if (credits.created) R.string.credits_creator else R.string.credits_director, it.joinToString(", ")) }
    val cast = credits.cast.ifEmpty { null }?.let { stringResource(R.string.credits_cast, it.joinToString(", ")) }
    val text = listOfNotNull(by, cast).ifEmpty { return }.joinToString(" · ")
    Text(text, style = style, color = Tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** A few lines of the overview and, if there are more, a button that opens the rest. */
@Composable
private fun Overview(text: String, open: Boolean, onToggle: () -> Unit) {
    if (text.isBlank()) return
    var longer by remember(text) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().then(if (longer) Modifier.clickable(interactionSource = null, indication = null, onClick = onToggle) else Modifier)) {
        Text(
            text, color = Tokens.textPrimary, style = MaterialTheme.typography.bodyLarge.overArt(),
            maxLines = if (open) Int.MAX_VALUE else Specs.TitlePage.OVERVIEW_LINES_PHONE, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) longer = it.hasVisualOverflow },
        )
        if (longer) Text(
            stringResource(if (open) R.string.overview_less else R.string.overview_more), Modifier.padding(vertical = Tokens.s1),
            color = Tokens.accentText, style = MaterialTheme.typography.labelLarge.overArt(),
        )
    }
}

/** The secondary actions in one row on touch screens: an icon over a short name each; the whole name is for screen readers. */
@Composable
private fun TouchActions(repo: CatalogRepository, card: TitleCard, prefs: PlaybackPrefs, nav: Navigator, scope: kotlinx.coroutines.CoroutineScope) {
    val library = LocalLibrary.current
    @Suppress("UNUSED_VARIABLE") val rev = library.revision.intValue
    val listed = library.inMyList(card)
    val w = rememberWatchedToggle(repo, card)
    val random = if (card.type == MediaType.SERIES) rememberRandomEpisode(repo, card, prefs, nav, scope) else null
    Row(Modifier.fillMaxWidth()) {
        TouchAction(if (listed) Icons.Rounded.Check else Icons.Rounded.Add, R.string.nav_my_list, if (listed) R.string.in_my_list else R.string.add_to_my_list, listed) { library.setInMyList(card, !listed) }
        TouchAction(if (w.watched == true) Icons.Rounded.Check else Icons.Rounded.Visibility, R.string.watched, if (w.watched == true) R.string.watched else R.string.mark_watched, w.watched == true) { w.toggle() }
        if (random != null) TouchAction(Icons.Rounded.Casino, R.string.nav_random, R.string.random_episode_here, false, random.press)
    }
    if (random?.none == true) RandomNone()
}

@Composable
private fun RowScope.TouchAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, spoken: Int, on: Boolean, onClick: () -> Unit) {
    val name = stringResource(spoken)
    val color = if (on) Tokens.accentText else Tokens.textPrimary
    Column(
        Modifier.weight(1f).clip(Tokens.shapePanel).clickable(onClickLabel = name, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics { contentDescription = name; role = Role.Button; onClick(name) { onClick(); true } }.padding(vertical = Tokens.s1),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Tokens.sHalf),
    ) {
        Icon(icon, null, Modifier.size(Specs.TitlePage.actionIcon), color)
        Text(stringResource(label), color = color, style = MaterialTheme.typography.labelMedium.overArt(), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** TV: the files over the dimmed page, as tall as they need. Back closes it, and nothing else does (standard B500). */
@Composable
private fun FilesDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) =
    WindowDialog(onDismiss, Modifier.fillMaxWidth(Specs.FileRow.DIALOG_WIDTH), margin = 0.dp) {
        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        content()
    }

/** For text drawn straight on the backdrop; not for labels on a filled surface (Play, tags, file rows). */
internal fun TextStyle.overArt() = copy(shadow = Tokens.textShadow)

/**
 * One file. Its header is read once ever ([FileFactsStore]) for what the catalog doesn't say, which also leaves its
 * link or NZB ready for Play: on the TV by resting on it, on touch screens, where nothing has focus, with a button.
 */
@Composable
private fun SourceRow(s: Source, best: Boolean, label: String? = null, focus: FocusRequester?, wanted: () -> Wanted, onClick: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    @Suppress("UNUSED_VARIABLE") val rev = LocalPrefs.current.revision.intValue
    val done = FileFactsStore.has(s) || !Addons.mayAhead(s.uri)
    val tv = isTv()
    var reading by remember(s.uri) { mutableStateOf(false) }
    val broken = Ahead.preparer.failedRead(s.uri)
    var showing by remember(s.uri) { mutableStateOf(false) }
    val choose = { if (broken != null) showing = true else onClick() }
    suspend fun read(retry: Boolean = false) {
        reading = true
        var gettingLink = true
        try {
            FileFactsStore.read(context, s, retry) { gettingLink = false }
            Ahead.preparer.note(s.uri, null)
        } catch (e: TimeoutCancellationException) {
            Ahead.preparer.note(s.uri, e, gettingLink)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Ahead.preparer.note(s.uri, e, gettingLink)
        } finally {
            reading = false
        }
    }
    LaunchedEffect(broken) { if (broken == null) showing = false }
    if (showing && broken != null) {
        val facts = FileFactsStore.of(s.uri)
        val stage = stringResource(if (broken.gettingLink) R.string.file_failed_link else R.string.file_failed_read)
        UnreadableDialog(
            unreadableText(broken.cause, !broken.gettingLink && facts?.playable == false),
            com.nubusoft.replayer.player.fileDetails(stage, s.uri, s.service, broken.cause, facts),
            retry = {
                Ahead.preparer.stop()
                read(retry = true)
                Ahead.preparer.failure(s.uri) == null
            },
            close = { showing = false },
            play = { showing = false; onClick() },
        )
    }
    if (!tv) {
        val row = if (isPhone()) Modifier.focusCard(choose, focus, zoom = false).background(Tokens.panel).heightIn(min = Specs.FileRow.heightPhone)
            .padding(start = Tokens.s2, end = if (done) Tokens.s2 else Tokens.sHalf, top = Tokens.sHalf, bottom = Tokens.sHalf) else Modifier.focusRow(choose, focus)
        Row(Modifier.fillMaxWidth().then(row), verticalAlignment = Alignment.CenterVertically) {
            SourceLine(s, best, label, scrolling = true, Modifier.weight(1f))
            if (!done) IconButton({ scope.launch { read() } }, enabled = !reading) {
                when {
                    reading -> CircularProgressIndicator(Modifier.size(Specs.FileRow.status), strokeWidth = Specs.Progress.stroke)
                    broken != null -> Icon(Icons.Rounded.ErrorOutline, stringResource(R.string.file_unreadable), tint = Tokens.danger)
                    else -> Icon(Icons.AutoMirrored.Rounded.ManageSearch, stringResource(R.string.file_read_action), tint = Tokens.textSecondary)
                }
            }
        }
        return
    }
    // Leaving the row stops it; coming back to one that failed tries again.
    var focused by remember { mutableStateOf(false) }
    val sweeping = Ahead.preparer.reading == s.uri
    Column {
        Row(
            Modifier.onFocusChanged {
                if (it.isFocused && !focused) Ahead.preparer.focus(wanted()) else if (focused && !it.isFocused) Ahead.preparer.leave(wanted())
                focused = it.isFocused
            }.focusCard(choose, focus, zoom = false)
                .then(if (sweeping) Modifier.readingSweep() else Modifier).padding(horizontal = Tokens.s2, vertical = Tokens.s1),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.s1),
        ) {
            SourceLine(s, best, label, scrolling = focused, Modifier.weight(1f))
            if (broken != null) Icon(Icons.Rounded.ErrorOutline, stringResource(R.string.file_unreadable), Modifier.size(Specs.FileRow.status), Tokens.danger)
        }
        HorizontalDivider(color = Tokens.outline)
    }
}

/** Why a file couldn't be read, and playing it all the same (standard B325). */
@Composable
internal fun UnreadableDialog(failure: com.nubusoft.replayer.player.FileFailureText, details: String, retry: suspend () -> Boolean, close: () -> Unit, play: () -> Unit) {
    val first = remember { FocusRequester() }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy) {
            try {
                if (retry()) close()
            } finally {
                busy = false
            }
        }
    }
    AskDialog(
        close, stringResource(failure.title),
        confirm = {
            // Keep the actions together in reading order inside AskDialog's end-aligned button area.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Specs.Question.betweenButtons)) {
                if (busy) CircularProgressIndicator(Modifier.size(Specs.FileRow.status), strokeWidth = Specs.Progress.stroke)
                else {
                    TvButton({ busy = true }, Modifier.focusRequester(first)) { Text(stringResource(R.string.retry)) }
                    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
                }
                TvOutlinedButton(play) { Text(stringResource(R.string.play)) }
                TvOutlinedButton(close) { Text(stringResource(R.string.close)) }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
                Text(failure.reason, color = Tokens.textPrimary)
                Text(details, style = MaterialTheme.typography.bodySmall, color = Tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
    )
}

/** The row itself as a progress bar without a known end: a band of the accent crossing it. */
@Composable
private fun Modifier.readingSweep(): Modifier {
    val at = rememberInfiniteTransition(label = "reading").animateFloat(
        0f, 1f, infiniteRepeatable(tween(Tokens.READING_SWEEP_MS, easing = LinearEasing)), label = "reading",
    )
    return drawBehind {
        val band = size.width * Specs.FileRow.READING_BAND
        val x = at.value * (size.width + band) - band
        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Tokens.accentFill.copy(alpha = Specs.FileRow.READING_ALPHA), Color.Transparent), startX = x, endX = x + band))
    }
}

/**
 * What is known of a file: one line, or two on a phone, where one would leave no room for the audio. [scrolling]: audio
 * and subtitles that don't fit move along to show the rest (on the TV, only on the file with the focus).
 */
@Composable
private fun SourceLine(s: Source, best: Boolean, label: String?, scrolling: Boolean, modifier: Modifier) {
    val gap = Arrangement.spacedBy(Specs.Tag.gap)
    val picture: @Composable () -> Unit = {
        label?.let { Text(it, fontWeight = FontWeight.Bold) }
        // On wide screens the quality has a column of its own, so every line starts alike; empty when unknown, never a bare
        // "?". On a phone each file is a card of its own: the tags follow the quality.
        val phone = isPhone()
        if (!phone || s.quality != Quality.UNKNOWN) Text(
            if (s.quality == Quality.UNKNOWN) "" else qualityLabel(s.quality), if (phone) Modifier else Modifier.widthIn(min = Specs.FileRow.qualityWidth),
            if (best) Tokens.accentText else Tokens.textPrimary, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
        )
        val plays = s.plays(LocalPrefs.current.stereo2d)
        if (!plays) Tag(stringResource(R.string.file_unplayable), textColor = Tokens.danger)
        if (!s.ready) Tag(stringResource(R.string.file_not_ready), textColor = Tokens.textPrimary)
        if (s.cut) Tag(stringResource(R.string.file_incomplete), textColor = Tokens.danger)
        if (s.threeD) Tag("3D", textColor = Tokens.textPrimary)
        if (s.hdr) Tag(s.hdrFormat ?: "HDR", textColor = Tokens.textPrimary)
        Sound.spatial(listOf(s)).forEach { Tag(it.label, textColor = Tokens.textPrimary) }
        if (s.remux && plays) Tag("Remux", textColor = Tokens.textPrimary)
    }
    // The one part that may be cut short: the size always stays whole.
    val audio: @Composable (Modifier) -> Unit = { m ->
        val text: @Composable (String) -> Unit = {
            Text(it, color = Tokens.textSecondary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false)
        }
        Box(m) {
            Row(Modifier.scrollIfCut(scrolling), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                // Where they stay once the file is read, when each language gets its own audio beside it.
                if (s.audioTracks.isEmpty() && s.languages.isNotEmpty()) LanguageTag(languageBadges(s.languages))
                if (s.audioTracks.isEmpty()) text(s.audioCodecs.filter { c -> Sound.entries.none { it.spatial && it.names(c) } }.take(3).joinToString(" · "))
                s.audioTracks.byLanguage().forEach { (language, names) ->
                    if (language != null) LanguageTag(languageBadges(listOf(language)))
                    text(names.joinToString(" · "))
                }
                if (s.subtitles.isNotEmpty()) text("CC " + s.subtitles.joinToString(" ") { if (it == SourceInfo.LATIN_AMERICAN) "LAT" else it.uppercase() })
            }
        }
    }
    val origin: @Composable () -> Unit = {
        // The server's own name: there may be several (standard B916).
        val server = NetworkAddress.parse(s.uri)?.let { f -> Playback.secrets.networkServers.firstOrNull { it.id == f.server }?.name.orEmpty() }
        val addon = if (Addons.isOne(s.uri)) Addons.of(s.uri, Playback.secrets.addons)?.manifest?.name.orEmpty() else null
        Row(Modifier.widthIn(max = Specs.FileRow.servedMax)) {
            Text(
                server ?: addon ?: if (s.uri.startsWith("origin:")) "Origin" else "Nebula", Modifier.weight(1f, fill = false).widthIn(max = Specs.FileRow.providerMax),
                color = Tokens.textMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            )
            // Whole: only the addon's name may be cut (B322).
            s.service?.let { Text(" · $it", color = Tokens.textMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false) }
        }
    }
    val size: @Composable () -> Unit = {
        Text(
            if (s.sizeBytes > 0) diskAmount(s.sizeBytes) else "", Modifier.widthIn(min = Specs.FileRow.sizeWidth),
            Tokens.textPrimary, textAlign = TextAlign.End, maxLines = 1, softWrap = false,
        )
    }
    if (isPhone()) {
        Column(modifier) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                // Scrolls only when it doesn't fit, like the audio under it.
                Row(Modifier.weight(1f).scrollIfCut(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) { picture() }
                size()
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                audio(Modifier.weight(1f))
                origin()
            }
        }
    } else {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
            picture()
            audio(Modifier.weight(1f))
            origin()
            size()
        }
    }
}

@Composable
private fun filterLabel(f: SourceFilter) = when (f) {
    SourceFilter.UHD -> "4K"
    SourceFilter.FHD -> "1080p"
    SourceFilter.HD -> "720p"
    SourceFilter.HDR -> "HDR"
    SourceFilter.TRUEHD_ATMOS -> Sound.TRUEHD_ATMOS.label
    SourceFilter.DDP_ATMOS -> Sound.DDP_ATMOS.label
    SourceFilter.ATMOS -> Sound.ATMOS.label
    SourceFilter.DTS_X -> Sound.DTS_X.label
    SourceFilter.TRUEHD -> Sound.TRUEHD.label
    SourceFilter.DTS_HD -> Sound.DTS_HD.label
    SourceFilter.DTS -> Sound.DTS.label
    SourceFilter.DDP -> Sound.DDP.label
    SourceFilter.DD -> Sound.DD.label
    SourceFilter.REMUX -> "Remux"
    SourceFilter.SPANISH -> stringResource(R.string.filter_spanish)
    SourceFilter.ENGLISH -> stringResource(R.string.filter_english)
}

internal fun qualityLabel(q: Quality) = when (q) {
    Quality.UHD -> "4K"
    Quality.FHD -> "1080p"
    Quality.HD -> "720p"
    Quality.SD -> "SD"
    Quality.UNKNOWN -> "?"
}

/**
 * The episode after [req] that has files (this season, then the next there is: B660), with its best file; null after the last. When only the
 * addons can have it, [Addons.UNASKED] stands for its file until they are asked: here, with [ask]. Blocking then.
 */
fun nextEpisode(repo: CatalogRepository, req: PlayRequest, prefs: PlaybackPrefs, ask: Boolean = false): PlayRequest? {
    val after = episodeAfter(repo, req) ?: return null
    if (ask) repo.askAddons(req.card, after.season, after.episode)
    val e = if (ask) episodeAfter(repo, req) ?: return null else after
    val best = SourcePicker.best(e.sources, prefs, Playback.deviceCaps())
        ?: return if (!ask && repo.unasked(req.card, e.season, e.episode)) PlayRequest(req.card, Addons.UNASKED, e.season, e.episode) else null
    return PlayRequest(req.card, best.uri, e.season, e.episode, best.hdr, best.fps, stereo = best.stereo)
}

private fun episodeAfter(repo: CatalogRepository, req: PlayRequest): Episode? {
    val season = req.season ?: return null
    val episode = req.episode ?: return null
    val titleId = repo.find(req.card)?.titleId ?: return null
    // The specials come after nothing, and nothing after them.
    if (season == 0) return null
    val canAsk = repo.canAsk(MediaType.SERIES)
    fun has(e: Episode) = canAsk || e.sources.isNotEmpty()
    return repo.episodes(titleId, season).firstOrNull { it.episode > episode && has(it) }
        ?: generateSequence(repo.seasonAfter(titleId, season)) { repo.seasonAfter(titleId, it) }.firstNotNullOfOrNull { repo.episodes(titleId, it).firstOrNull(::has) }
}

/** The episode after [req], if none of its files can be played here: it is never started by itself, nor another in its place (standard B329). */
fun blockedAfter(repo: CatalogRepository, req: PlayRequest, stereo2d: Boolean = true): Episode? = episodeAfter(repo, req)?.takeIf { e -> e.sources.isNotEmpty() && e.sources.none { it.plays(stereo2d) } }


/** "Random episode" of this series. [none]: nothing came out of the last press, which is said under the button (standard B374). */
private class RandomEpisode(val none: Boolean, val press: () -> Unit)

/** Drawn when it is pressed, so nothing is asked for before. */
@Composable
private fun rememberRandomEpisode(repo: CatalogRepository, card: TitleCard, prefs: PlaybackPrefs, nav: Navigator, scope: kotlinx.coroutines.CoroutineScope): RandomEpisode {
    val library = LocalLibrary.current
    var drawing by remember(card.titleId) { mutableStateOf(false) }
    var none by remember(card.titleId) { mutableStateOf(false) }
    return RandomEpisode(none) {
        if (!drawing) scope.launch {
            drawing = true; none = false
            val play = withContext(Dispatchers.IO) { randomEpisodeOf(repo, library, prefs, card)?.let { Route.Play(it, next = nextEpisode(repo, it, prefs)) } }
            drawing = false
            if (play != null) nav.open(play) else none = true
        }
    }
}

@Composable
private fun RandomNone() = Text(stringResource(R.string.random_none), color = Tokens.textSecondary, style = LocalTextStyle.current.overArt())
