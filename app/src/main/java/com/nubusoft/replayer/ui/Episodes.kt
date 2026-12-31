// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.Episode
import com.nubusoft.replayer.catalog.EpisodeInfo
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.data.Wanted
import com.nubusoft.replayer.data.episodeKey
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.releaseOf
import com.nubusoft.replayer.player.Ahead
import com.nubusoft.replayer.player.PlayRequest

/** What was opened in the first step of a series (standard B332): an episode or, with [file], what belongs to none (B334). */
data class Opened(val season: Int?, val episode: Int?, val file: String? = null)

/** What [req] plays, in the list of its series. Null: a film. */
internal fun openedOf(req: PlayRequest): Opened? =
    if (req.card.type == MediaType.MOVIE) null else Opened(req.season, req.episode, releaseOf(req.uri).takeIf { req.episode == null })

/** A line of that step. [key]: where its place and its watched mark are kept. */
internal class SeriesLine(val at: Opened, val name: String, val note: String?, val key: String, val sources: List<Source>)

internal fun episodeLines(card: TitleCard, episodes: List<Episode>, info: Map<Int, EpisodeInfo>) = episodes.map { e ->
    val told = info[e.episode]
    SeriesLine(Opened(e.season, e.episode), told?.name.orEmpty(), told?.minutes?.let { "$it min" }, episodeKey(card, e.season, e.episode), e.sources)
}

/** One for each file: only a release says that it holds a whole season. Several may do, so each says what tells it from the others. */
@Composable
internal fun otherLines(others: List<Source>) = others.map { s ->
    val whole = s.season?.takeIf { s.uri.startsWith("origin:") }
    val note = listOfNotNull(s.quality.takeIf { it != Quality.UNKNOWN }?.let(::qualityLabel), s.sizeBytes.takeIf { it > 0 }?.let { diskAmount(it) }).joinToString(" · ")
    SeriesLine(Opened(s.season, s.episode, s.uri), if (whole != null) stringResource(R.string.season_whole, whole) else s.name, note.ifEmpty { null }, s.uri, listOf(s))
}

/** The title of the second step: the series, which episode and its name. */
internal fun openedTitle(card: TitleCard, at: Opened, name: String) =
    listOfNotNull(card.title, "S%d E%02d".format(at.season, at.episode).takeIf { at.file == null }, name.ifEmpty { null }).joinToString(" · ")

@Composable
internal fun EpisodeLine(line: SeriesLine, focus: FocusRequester?, onClick: () -> Unit) {
    val library = LocalLibrary.current
    @Suppress("UNUSED_VARIABLE") val rev = library.revision.intValue
    val tv = isTv()
    val row = if (tv) Modifier.focusCard(onClick, focus, zoom = false).padding(horizontal = Tokens.s2, vertical = Tokens.s1)
        else if (isPhone()) Modifier.focusCard(onClick, focus, zoom = false).background(Tokens.panel).heightIn(min = Specs.FileRow.heightPhone).padding(horizontal = Tokens.s2, vertical = Tokens.s1)
        else Modifier.focusRow(onClick, focus)
    Column {
        Row(Modifier.fillMaxWidth().then(row), Arrangement.spacedBy(Tokens.s1), Alignment.CenterVertically) {
            if (line.at.file == null) Text("E%02d".format(line.at.episode), Modifier.widthIn(min = Specs.FileRow.qualityWidth), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            Text(line.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            line.note?.let { Label(it, Tokens.textMuted, MaterialTheme.typography.bodyMedium) }
            val left = library.resumePoint(line.key)?.fraction
            if (left != null) Box(Modifier.width(Specs.FileRow.sizeWidth)) { ProgressLine(left) }
            else if (library.isWatched(line.key)) Icon(Icons.Rounded.Check, stringResource(R.string.watched), Modifier.size(Specs.Chip.icon), Tokens.accentText)
        }
        if (tv) HorizontalDivider(color = Tokens.outline)
    }
}

/** The first line of an episode's files: the best there is when it is pressed, got ready as the title's own Play is (B802). */
@Composable
internal fun PlayLine(best: Source, focus: FocusRequester, wanted: (Source) -> Wanted, onClick: () -> Unit) {
    val tv = isTv()
    var resting by remember { mutableStateOf(!tv) }
    LaunchedEffect(best.uri, resting) { if (resting) Ahead.preparer.focus(wanted(best)) }
    TvButton(onClick, Modifier.padding(bottom = Tokens.s1).widthIn(max = Specs.Button.columnWidth).fillMaxWidth().focusRequester(focus).onFocusChanged {
        if (tv) { if (resting && !it.isFocused) Ahead.preparer.leave(wanted(best)); resting = it.isFocused }
    }) {
        Icon(Icons.Rounded.PlayArrow, null, Modifier.padding(end = Tokens.s1))
        Text(stringResource(R.string.play), Modifier.weight(1f))
    }
}

/** A touch screen's second step: a page over the title's, which stays under it. */
@Composable
internal fun OpenedPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    // What is pressed between its rows isn't for the page below.
    val page = Modifier.fillMaxSize().pointerInput(Unit) { }
    Column(if (isPhone()) page.safeDrawingPadding().padding(horizontal = Tokens.s2) else page) {
        Row(Modifier.fillMaxWidth().padding(vertical = Tokens.s1), Arrangement.spacedBy(Tokens.s1), Alignment.CenterVertically) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            Text(title, style = MaterialTheme.typography.titleLarge.overArt(), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        content()
    }
}

/** [FocusOnce] for what takes another's place in an open window, a list's row above all: there is nothing to focus until it is laid out. */
@Composable
internal fun FocusLaidOut(requester: FocusRequester, ready: Boolean) {
    val keys = keyInput()
    LaunchedEffect(ready, keys) {
        if (!ready || !keys) return@LaunchedEffect
        withFrameNanos { }
        runCatching { requester.requestFocus() }
    }
}
