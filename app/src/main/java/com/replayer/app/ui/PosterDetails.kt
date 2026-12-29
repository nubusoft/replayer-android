// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import com.replayer.app.BuildConfig
import com.replayer.app.R
import com.replayer.app.catalog.CatalogRepository
import com.replayer.app.catalog.Glance
import com.replayer.app.catalog.MediaType
import com.replayer.app.catalog.Quality
import com.replayer.app.catalog.Sound
import com.replayer.app.catalog.TitleCard
import com.replayer.app.data.Watching
import com.replayer.app.data.decimal
import com.replayer.app.data.titleKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/*
 * TRIAL, debug builds on a TV only: beside the focused poster of a grid, what the title is. The posters on that side move
 * away and those that no longer fit fade out. To remove it: this file, its use in TitleGrid, and CatalogRepository.glance.
 */

/** How many posters wide the text is: 2 (A), 3 (B) or 0, off. With the focus on a poster, the keys A, B and O of a keyboard change it. */
internal val detailsWidth = mutableIntStateOf(if (BuildConfig.DEBUG) 2 else 0)

internal fun Modifier.detailsSwitch() = if (!BuildConfig.DEBUG) this else onPreviewKeyEvent { e ->
    val width = when (e.key) { Key.A -> 2; Key.B -> 3; Key.O -> 0; else -> return@onPreviewKeyEvent false }
    if (e.type == KeyEventType.KeyDown) detailsWidth.intValue = width
    true
}

/** Where the text opens in a row of [columns] beside the poster in [column]: how many columns wide, negative at its left. */
internal fun opening(column: Int, columns: Int, wanted: Int): Int {
    val right = columns - 1 - column
    return when {
        right >= wanted -> wanted
        column >= wanted -> -wanted
        right >= column -> right
        else -> -column
    }
}

/** Which poster of a grid has the text beside it. */
internal class PosterDetails(private val grid: LazyGridState) {
    var focused by mutableIntStateOf(-1)
    val columns get() = grid.layoutInfo.maxSpan

    fun openingAt(i: Int) = if (i == focused && columns > 0) opening(i % columns, columns, detailsWidth.intValue) else 0

    /** How many columns the poster [i] moves aside. */
    fun shift(i: Int): Int {
        val n = columns
        if (focused < 0 || n == 0 || i / n != focused / n) return 0
        val open = openingAt(focused)
        return if ((open > 0 && i > focused) || (open < 0 && i < focused)) open else 0
    }
}

/** The place of the poster [i] in a grid with [PosterDetails]: it moves aside for another's text and has its own beside it. */
@Composable
internal fun BesidePoster(i: Int, card: TitleCard, repo: CatalogRepository?, details: PosterDetails, poster: @Composable () -> Unit) {
    val shift by remember(i, details) { derivedStateOf { details.shift(i) } }
    // A plain value: measured while the grid scrolls, before this is composed again, a state would already be another's 0.
    val open = remember(i, details) { derivedStateOf { details.openingAt(i) } }.value
    val moved = animateFloatAsState(shift.toFloat(), tween(Tokens.ROW_SCROLL_MS), label = "aside")
    val gap = with(LocalDensity.current) { Specs.Poster.gap().toPx() }
    Box(
        Modifier.zIndex(if (open != 0) 1f else 0f).graphicsLayer {
            translationX = moved.value * (size.width + gap)
            // Past the grid's first or last column there is no room: gone by the time it is a whole column out.
            val n = details.columns
            if (n > 0 && moved.value != 0f) (i % n + moved.value).let { at -> alpha = 1f - maxOf(-at, at - (n - 1)).coerceIn(0f, 1f) }
        },
    ) {
        poster()
        if (open != 0) DetailsText(card, repo, Modifier.layout { measurable, constraints ->
            // Takes no room of its own, or the row would grow: as wide as the columns it covers and as high as the poster.
            val cell = constraints.maxWidth
            val columns = kotlin.math.abs(open)
            val width = (columns * cell + (columns - 1) * gap).roundToInt()
            val text = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(width, (cell / Specs.Poster.RATIO).roundToInt()))
            layout(0, 0) { text.place(((if (open > 0) cell + gap else -(width + gap))).roundToInt(), 0) }
        })
    }
}

@Composable
private fun DetailsText(card: TitleCard, repo: CatalogRepository?, modifier: Modifier) {
    val library = LocalLibrary.current
    val started = remember(card, library.revision.intValue) { library.watching().firstOrNull { titleKey(it.playing.card) == titleKey(card) } }
    var glance by remember(card) { mutableStateOf<Glance?>(null) }
    LaunchedEffect(repo, card) { glance = withContext(Dispatchers.IO) { repo?.glance(card) } }
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(Tokens.ROW_SCROLL_MS)) }
    val type = MaterialTheme.typography
    val small = type.bodyMedium.copy(shadow = Tokens.textShadow)
    Column(modifier.graphicsLayer { alpha = shown.value }, Arrangement.spacedBy(Tokens.sHalf)) {
        Text(card.title, style = type.titleLarge.copy(shadow = Tokens.textShadow), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val g = glance
        val length = if (card.type == MediaType.MOVIE) g?.durationSec?.let { "${it / 60} min" } else g?.seasons?.takeIf { it > 0 }?.let { seasonsText(it) }
        Text(
            listOfNotNull(card.year?.toString(), length, (g?.card ?: card).rating?.let { "★ " + decimal(it) }).joinToString(" · "),
            style = small, color = Tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val left = started?.let { startedText(it) }
        if (left != null) Text(left, style = small, color = Tokens.accentText, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else if (g != null) Row(Modifier.scrollIfCut(), Arrangement.spacedBy(Specs.Tag.gap)) {
            // As on the title's page.
            if (g.card.best != Quality.UNKNOWN) Tag(qualityLabel(g.card.best))
            if (g.card.hasHdr) Tag("HDR")
            Sound.spatial(g.files).forEach { Tag(it.label) }
        }
        // With large text, only the whole lines that fit.
        val line = small.line()
        if (g != null && g.overview.isNotBlank()) BoxWithConstraints(Modifier.weight(1f, fill = false)) {
            val lines = (maxHeight / line).toInt().coerceAtMost(OVERVIEW_LINES)
            if (lines > 0) Text(g.overview, style = small, color = Tokens.textPrimary, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
    }
}

private const val OVERVIEW_LINES = 2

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
