// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.isShared
import com.nubusoft.replayer.data.movieKey
import com.nubusoft.replayer.data.titleKey
import com.nubusoft.replayer.network.NetworkAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The title card whose long-press menu is open; [App] draws the menu once, over every screen. */
val CardMenu = mutableStateOf<MenuFor?>(null)

/** [page]: with its title page in the menu, as OK on that card doesn't open it. [release]: the key of one that is of no title. [title]: what heads it. */
class MenuFor(val card: TitleCard, val page: Boolean = false, val release: String? = null, val title: String = card.title)

/** (season, episode) of every episode of [card] that has files: what marking a whole series covers. */
fun seriesEpisodes(repo: CatalogRepository, card: TitleCard): List<Pair<Int, Int>> {
    val titleId = repo.find(card)?.titleId ?: return emptyList()
    val seasons = repo.detail(titleId)?.seasons ?: return emptyList()
    return seasons.flatMap { s -> repo.episodes(titleId, s.number).map { it.season to it.episode } }
}

/** Whether [watched] (a series: every episode) is known yet (null while a series' episodes load), and how to flip it. */
class WatchedToggle(val watched: Boolean?, val toggle: (done: () -> Unit) -> Unit) {
    fun toggle() = toggle {}
}

/**
 * Watched state of a film or a whole series. Marking it watched also takes it out of Continue watching. A whole series is
 * asked about first: undoing it would not bring back which episodes were already watched. [film]: the key of a film's mark.
 */
@Composable
fun rememberWatchedToggle(repo: CatalogRepository, card: TitleCard, film: String = movieKey(card)): WatchedToggle {
    val library = LocalLibrary.current
    @Suppress("UNUSED_VARIABLE") val rev = library.revision.intValue
    val movie = card.type == MediaType.MOVIE
    var episodes by remember(titleKey(card)) { mutableStateOf<List<Pair<Int, Int>>?>(null) }
    if (!movie) LaunchedEffect(titleKey(card)) { episodes = withContext(Dispatchers.IO) { seriesEpisodes(repo, card) } }
    val eps = episodes
    val watched = if (movie) library.isWatched(film) else eps?.let { library.isSeriesWatched(card, it) }
    var asking by remember(titleKey(card)) { mutableStateOf<(() -> Unit)?>(null) }
    asking?.let { done ->
        val yes = remember { FocusRequester() }
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { yes.requestFocus() } }
        AskDialog(
            { asking = null }, stringResource(R.string.mark_series_title, eps?.size ?: 0),
            confirm = { TvButton({ asking = null; eps?.let { library.setSeriesWatched(card, it, true) }; done() }, Modifier.focusRequester(yes)) { Text(stringResource(R.string.mark_series_yes)) } },
            dismiss = { TvOutlinedButton({ asking = null }) { Text(stringResource(R.string.cancel)) } },
        ) { Text(card.title) }
    }
    var unmarking by remember(titleKey(card)) { mutableStateOf<(() -> Unit)?>(null) }
    fun unmark() { if (movie) library.setWatched(film, false) else eps?.let { library.setSeriesWatched(card, it, false) } }
    unmarking?.let { done -> UnwatchDialog({ unmarking = null }) { unmarking = null; unmark(); done() } }
    val trakt = (androidx.compose.ui.platform.LocalContext.current.applicationContext as? com.nubusoft.replayer.ReplayerApp)?.trakt
    return WatchedToggle(watched) { done ->
        when {
            watched == null -> Unit
            watched && trakt?.linked == true && if (movie) isShared(film) else card.tmdbId > 0 -> unmarking = done
            movie -> { library.setWatched(film, !watched); done() }
            eps == null -> Unit
            !watched && eps.size > 1 -> asking = done
            else -> { library.setSeriesWatched(card, eps, !watched); done() }
        }
    }
}

/** Trakt also deletes what other apps told it (standard B999). */
@Composable
private fun UnwatchDialog(onDismiss: () -> Unit, onUnmark: () -> Unit) {
    val no = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { no.requestFocus() } }
    AskDialog(
        onDismiss, stringResource(R.string.mark_unwatched),
        confirm = { TvButton(onUnmark) { Text(stringResource(R.string.mark_unwatched)) } },
        dismiss = { TvOutlinedButton(onDismiss, Modifier.focusRequester(no)) { Text(stringResource(R.string.cancel)) } },
    ) { Text(stringResource(R.string.trakt_unwatch_warning)) }
}

/** Long press (touch) or long OK (remote) on a title card: mark watched or not, add to or remove from My List, play a random episode (series), out of Continue watching. */
@Composable
fun CardMenuDialog(repo: CatalogRepository, nav: Navigator) {
    val menu = CardMenu.value ?: return
    val card = menu.card
    val library = LocalLibrary.current
    @Suppress("UNUSED_VARIABLE") val rev = library.revision.intValue
    val key = menu.release ?: movieKey(card)
    val w = rememberWatchedToggle(repo, card, key)
    val listed = library.inMyList(card)
    val watching = menu.release != null || library.watching().any { titleKey(it.playing.card) == titleKey(card) }
    val first = remember { FocusRequester() }
    LaunchedEffect(card, w.watched != null) { withFrameNanos { }; runCatching { first.requestFocus() } }
    val close = { CardMenu.value = null }
    val prefs = LocalPrefs.current.playback()
    // Closing the menu cancels a draw still running.
    val scope = rememberCoroutineScope()
    var drawing by remember(card) { mutableStateOf(false) }
    var nothing by remember(card) { mutableStateOf(false) }
    AskDialog(close, menu.title, titleLines = 2, confirm = { TvTextButton(close) { Text(stringResource(R.string.cancel)) } }) {
            val scroll = rememberScrollState()
            Column(
                // Scrolls: a phone on its side is lower than a series' four actions.
                Modifier.fadeCut(scroll).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(Tokens.s1),
            ) {
                if (menu.page) TvTextButton({ close(); nav.open(Route.Title(card)) }, Modifier.fillMaxWidth().focusRequester(first)) {
                    Icon(Icons.Rounded.Info, null, Modifier.padding(end = Tokens.s1))
                    Text(stringResource(R.string.open_title))
                    Spacer(Modifier.weight(1f))
                }
                // A file of a server can only leave the row (standard B909).
                val server = menu.release?.let(NetworkAddress::isOne) == true
                if (!server) TvTextButton({ w.toggle(close) }, Modifier.fillMaxWidth().then(if (menu.page) Modifier else Modifier.focusRequester(first)), enabled = w.watched != null) {
                    Icon(if (w.watched == true) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null, Modifier.padding(end = Tokens.s1))
                    Text(stringResource(if (w.watched == true) R.string.mark_unwatched else R.string.mark_watched))
                    Spacer(Modifier.weight(1f))
                }
                if (!server) TvTextButton({ library.setInMyList(card, !listed); close() }, Modifier.fillMaxWidth()) {
                    Icon(if (listed) Icons.Rounded.Remove else Icons.Rounded.Add, null, Modifier.padding(end = Tokens.s1))
                    Text(stringResource(if (listed) R.string.remove_from_my_list else R.string.add_to_my_list))
                    Spacer(Modifier.weight(1f))
                }
                if (card.type == MediaType.SERIES) TvTextButton({
                    if (!drawing) {
                        drawing = true; nothing = false
                        scope.launch {
                            val play = withContext(Dispatchers.IO) { randomPlayOf(repo, library, prefs, card) }
                            drawing = false
                            if (play != null) { close(); nav.open(play) } else nothing = true
                        }
                    }
                }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Casino, null, Modifier.padding(end = Tokens.s1))
                    Text(stringResource(R.string.random_episode_here))
                    Spacer(Modifier.weight(1f))
                }
                if (watching) TvTextButton({ library.removeFromWatching(card, key); close() }, Modifier.fillMaxWidth().then(if (server) Modifier.focusRequester(first) else Modifier)) {
                    Icon(Icons.Rounded.Close, null, Modifier.padding(end = Tokens.s1))
                    Text(stringResource(R.string.remove_from_watching))
                    Spacer(Modifier.weight(1f))
                }
                if (nothing) Text(stringResource(R.string.random_none))
            }
    }
}
