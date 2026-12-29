// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.replayer.app.BuildConfig
import com.replayer.app.R
import com.replayer.app.catalog.CatalogRepository
import com.replayer.app.catalog.Glance
import com.replayer.app.catalog.MediaType
import com.replayer.app.catalog.Quality
import com.replayer.app.catalog.Sound
import com.replayer.app.catalog.TitleCard
import com.replayer.app.data.TmdbLogos
import com.replayer.app.data.Watching
import com.replayer.app.data.decimal
import com.replayer.app.data.titleKey
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/*
 * TRIAL, debug builds on a TV only: once the focus rests on a poster of a grid, what the title is, beside it. The posters at
 * its right move away, or it and those before it go left where there is no room. To remove it: this file, its use in TitleGrid and BrowseScreen,
 * PosterCard's captionHidden and CatalogRepository.glance.
 */

/** With the focus on a poster, the key O of a keyboard turns it off and on. */
internal val detailsOn = mutableStateOf(BuildConfig.DEBUG)

/** Whether the focus must rest before it opens; the key N changes it. */
internal val detailsRest = mutableStateOf(true)

private const val REST_MS = 300L

internal fun Modifier.detailsSwitch() = if (!BuildConfig.DEBUG) this else onPreviewKeyEvent { e ->
    val change: () -> Unit = when (e.key) {
        Key.O -> ({ detailsOn.value = !detailsOn.value })
        Key.N -> ({ detailsRest.value = !detailsRest.value })
        else -> return@onPreviewKeyEvent false
    }
    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) change()
    true
}

/** More room under the toolbar of Movies and Series: its fade ends above the first row instead of greying the text. */
@Composable
internal fun detailsTopRoom(): Dp = if (isTv() && detailsOn.value) Tokens.s4 - Specs.Poster.gap() else 0.dp

/** How many posters wide the text is in a row of [columns]: narrower when there is no synopsis to fill it. */
internal fun panelWidth(synopsis: Boolean, columns: Int): Int = minOf(if (synopsis) 3 else 2, columns - 1).coerceAtLeast(0)

/**
 * How many columns the poster in [column] moves while the text, [wide] columns, is open at the right of the one in [focused].
 * Near the row's end the focused one and those before it go left, as Home's rows do, by what is missing at the right.
 */
internal fun aside(column: Int, focused: Int, columns: Int, wide: Int): Int {
    val missing = (wide - (columns - 1 - focused)).coerceAtLeast(0)
    return if (column <= focused) -missing else wide - missing
}

/** Which poster of a grid has the text beside it. */
internal class PosterDetails(private val grid: LazyGridState) {
    private val focus = mutableIntStateOf(-1)
    /** Another one closes the text at once. */
    var focused
        get() = focus.intValue
        set(i) { if (i != focus.intValue) { focus.intValue = i; moves++; read = null } }
    /** Tells a focus that left and came back within one frame from one that stayed. */
    var moves by mutableIntStateOf(0)
        private set
    /** What is said of the focused title. Null: closed. */
    var read by mutableStateOf<Read?>(null)
    val columns get() = grid.layoutInfo.maxSpan

    /** Read once, before it opens: what is learnt later shows the next time, so that an open one never changes its width. */
    class Read(val glance: Glance?)

    /** How many columns wide the text is, or 0 while closed. */
    val wide get() = read.let { if (it == null || !detailsOn.value) 0 else panelWidth(!it.glance?.overview.isNullOrBlank(), columns) }

    /** How many columns the poster [i] moves aside. */
    fun shift(i: Int): Int {
        val n = columns
        return if (focused < 0 || wide == 0 || i / n != focused / n) 0 else aside(i % n, focused % n, n, wide)
    }
}

/** Opens [details] once the focus rests and what it says has been read, so that it opens whole. */
@Composable
internal fun OpenAtRest(details: PosterDetails, items: List<TitleCard>, repo: CatalogRepository?) {
    val card = items.getOrNull(details.focused)
    LaunchedEffect(details.moves, card, repo) {
        details.read = null
        if (card == null) return@LaunchedEffect
        if (detailsRest.value) delay(REST_MS)
        details.read = PosterDetails.Read(withContext(Dispatchers.IO) {
            TmdbLogos.ensure(card.type, card.tmdbId, ask = false)
            repo?.glance(card)
        })
    }
}

/** The place of the poster [i] in a grid with [PosterDetails]: it moves aside for another's text and has its own beside it. */
@Composable
internal fun BesidePoster(i: Int, card: TitleCard, details: PosterDetails, poster: @Composable (captionHidden: Boolean) -> Unit) {
    val shift by remember(i, details) { derivedStateOf { details.shift(i) } }
    // A plain value: measured while the grid scrolls, before this is composed again, a state would already be another's 0.
    val open = remember(i, details) { derivedStateOf { if (i == details.focused) details.wide else 0 } }.value
    val moved = animateFloatAsState(shift.toFloat(), tween(Tokens.ROW_SCROLL_MS), label = "aside")
    val gap = with(LocalDensity.current) { Specs.Poster.gap().toPx() }
    Box(
        // Only drawn elsewhere: with its place moved too, Up and Down would leave the column.
        Modifier.zIndex(if (open != 0) 1f else 0f).drawWithContent { translate(moved.value * (size.width + gap)) { this@drawWithContent.drawContent() } }.graphicsLayer {
            // Past the last column it is gone by the time it is a whole one out; at the left it goes under the bar, as in Home.
            val n = details.columns
            if (n > 0 && moved.value > 0f) alpha = 1f - (i % n + moved.value - (n - 1)).coerceIn(0f, 1f)
        },
    ) {
        poster(open != 0)
        if (open != 0) DetailsPanel(card, details.read?.glance, Modifier.layout { measurable, constraints ->
            // Takes no room of its own, or the row would grow: as wide as the columns it covers and as high as the poster.
            val cell = constraints.maxWidth
            val width = (open * cell + (open - 1) * gap).roundToInt()
            val text = measurable.measure(Constraints.fixed(width, (cell / Specs.Poster.RATIO).roundToInt()))
            layout(0, 0) { text.place((cell + gap).roundToInt(), 0) }
        })
    }
}

@Composable
private fun DetailsPanel(card: TitleCard, g: Glance?, modifier: Modifier) {
    val library = LocalLibrary.current
    val started = remember(card, library.revision.intValue) { library.watching().firstOrNull { titleKey(it.playing.card) == titleKey(card) } }
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(Tokens.ROW_SCROLL_MS)) }
    val type = MaterialTheme.typography
    val small = type.bodyMedium
    val url = TmdbLogos.url(card.type, card.tmdbId, LocalPrefs.current.let { p -> p.revision.intValue; p.logoOrder }).takeIf { Tokens.titleLogos }
    var failed by remember(url) { mutableStateOf(false) }
    var loaded by remember(url) { mutableStateOf(false) }
    val logo = url.takeUnless { failed }
    FilledColumn(
        modifier.graphicsLayer { alpha = shown.value }.background(Tokens.panel, Tokens.shapePanel).border(Tokens.hairline, Tokens.outline, Tokens.shapePanel).padding(Tokens.s1),
        headGrows = logo != null,
        head = {
            Box {
                if (logo != null) TitleLogo(logo, card.title, Modifier.fillMaxSize(), Alignment.CenterStart, onLoaded = { loaded = true }) { failed = true }
                // The written title keeps the place meanwhile (docs/ui.md).
                if (logo == null || !loaded) Text(card.title, style = type.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        },
        facts = {
            val length = if (card.type == MediaType.MOVIE) g?.durationSec?.let { "${it / 60} min" } else g?.seasons?.takeIf { it > 0 }?.let { seasonsText(it) }
            Text(
                listOfNotNull(card.year?.toString(), length, (g?.card ?: card).rating?.let { "★ " + decimal(it) }).joinToString(" · "),
                style = small, color = Tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
        badges = {
            val left = started?.let { startedText(it) }
            if (left != null) Text(left, style = small, color = Tokens.accentText, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            else if (g != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(Tokens.sHalf), verticalArrangement = Arrangement.spacedBy(Tokens.sHalf), maxLines = 2) {
                // As on the title's page.
                if (g.card.best != Quality.UNKNOWN) Tag(qualityLabel(g.card.best))
                if (g.card.hasHdr) Tag("HDR")
                Sound.spatial(g.files).forEach { Tag(it.label) }
            }
        },
        // As many whole lines as its height holds.
        text = { Text(g?.overview.orEmpty(), style = small, color = Tokens.textPrimary, overflow = TextOverflow.Ellipsis) },
    )
}

/** A logo's share of the panel's height, before what the synopsis leaves over. */
private const val LOGO_SHARE = 0.28f

/** The four parts one under another, from the top down to the bottom edge: [text] gets what the others leave, and what is less than a line of it goes to a logo ([headGrows]) or between the parts. */
@Composable
private fun FilledColumn(
    modifier: Modifier, headGrows: Boolean, head: @Composable () -> Unit, facts: @Composable () -> Unit, badges: @Composable () -> Unit, text: @Composable () -> Unit,
) = Layout(listOf(head, facts, badges, text), modifier) { (top, facts, badges, text), box ->
    val wide = Constraints(maxWidth = box.maxWidth)
    val space = Tokens.sHalf.roundToPx()
    val middle = (facts + badges).map { it.measure(wide) }.filter { it.height > 0 }
    val taken = middle.sumOf { it.height + space }
    val logo = (box.maxHeight * LOGO_SHARE).roundToInt()
    val written = if (headGrows) null else top.first().measure(wide)
    val room = (box.maxHeight - taken - space - (written?.height ?: logo)).coerceAtLeast(0)
    val synopsis = text.first().measure(wide.copy(maxHeight = room)).takeIf { it.width > 0 && it.height <= room }
    var over = room - (synopsis?.height ?: 0)
    val first = written ?: top.first().measure(Constraints.fixed(box.maxWidth, minOf(logo + over, Specs.TitlePage.logoHeight.roundToPx()))).also { over -= it.height - logo }
    val parts = listOf(first) + middle + listOfNotNull(synopsis)
    // With no synopsis, or one too short to reach the bottom, they stay together at the top.
    val extra = if (synopsis != null && parts.size > 1 && over < space * 2 * parts.size) over / (parts.size - 1) else 0
    layout(box.maxWidth, box.maxHeight) {
        var y = 0
        parts.forEach { it.place(0, y); y += it.height + space + extra }
    }
}

/** "S01E05 · Quedan 12 min", or the episode that comes next. Null when the file didn't say its length. */
@Composable
private fun startedText(w: Watching): String? {
    val p = w.playing
    val episode = if (p.season != null && p.episode != null) "S%02dE%02d".format(p.season, p.episode) else null
    if (w.point.positionMs == 0L) return episode?.let { stringResource(R.string.next_episode) + " · " + it }
    val left = w.point.durationMs - w.point.positionMs
    return listOfNotNull(episode, if (left > 0) leftText(((left + 59_999) / 60_000).toInt()) else null).joinToString(" · ").ifEmpty { null }
}

// Not in the shared texts yet: they go into the standard, with their one-form (F9), if this stays.
@Composable
private fun trial(es: String, en: String) = if (com.replayer.app.data.Playback.language().startsWith("es")) es else en

@Composable
private fun seasonsText(n: Int) = if (n == 1) trial("1 temporada", "1 season") else trial("$n temporadas", "$n seasons")

@Composable
private fun leftText(minutes: Int) = if (minutes == 1) trial("Queda 1 min", "1 min left") else trial("Quedan $minutes min", "$minutes min left")
