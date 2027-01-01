// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.compose.runtime.withFrameNanos
import com.nubusoft.replayer.ui.diskAmount
import com.nubusoft.replayer.ui.fadeCut
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import com.nubusoft.replayer.ui.TitleBackdrop
import com.nubusoft.replayer.data.Kept
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Wanted
import com.nubusoft.replayer.usenet.ArticleMissing
import com.nubusoft.replayer.usenet.NzbFile
import com.nubusoft.replayer.usenet.PackedRelease
import com.nubusoft.replayer.usenet.UsenetMemoryLow
import com.nubusoft.replayer.usenet.UsenetStream
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.nubusoft.replayer.R
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.FilesOf
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.data.ResumePoint
import com.nubusoft.replayer.data.episodeKey
import com.nubusoft.replayer.data.movieKey
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.UntrustedServer
import com.nubusoft.replayer.ui.TrustDialog
import com.nubusoft.replayer.ui.failureText
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import com.nubusoft.replayer.nebula.ResolveError
import com.nubusoft.replayer.nebula.ResolveException
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.ui.ErrorView
import com.nubusoft.replayer.debrid.DebridException
import com.nubusoft.replayer.ui.LoadingView
import com.nubusoft.replayer.ui.LocalLibrary
import com.nubusoft.replayer.ui.AskDialog
import com.nubusoft.replayer.ui.Specs
import com.nubusoft.replayer.ui.Tokens
import com.nubusoft.replayer.ui.TvButton
import com.nubusoft.replayer.ui.TvOutlinedButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * What to play: a catalog file of [card] (an episode when [season] and [episode] are set). [hdr]: the catalog says
 * the file is HDR or Dolby Vision (not kept in Continue watching: MPV checks the stream). [fps]: the catalog's frame
 * rate, as unreliable and as absent there (see [ScreenRateGate]).
 */
data class PlayRequest(
    val card: TitleCard,
    val uri: String,
    val season: Int? = null,
    val episode: Int? = null,
    val hdr: Boolean = false,
    val fps: Double? = null,
    /** Plain video selected from the parsed NZB. [uri] remains the release's, or the file's own. */
    val nzbFile: NzbFile? = null,
    /** How its name says that it keeps two eyes, if it is in 3D; its header has the last word. */
    val stereo: Stereo? = null,
) {
    val key: String get() = if (isLoose || card.type == MediaType.SERIES && episode == null) uri else if (season == null || episode == null) movieKey(card) else episodeKey(card, season, episode)
    /** A Usenet release found by its name: of no title, so without a page. */
    val isLoose: Boolean get() = com.nubusoft.replayer.data.isLoose(card, uri)
    /** A release that isn't an episode's nor a film's: which of its files plays says where its place is kept (standard F61). */
    val picksFile: Boolean get() = nzbFile == null && uri.startsWith("origin:") && '#' !in uri && key == uri
    /** To get it ready, from where it was left. */
    fun wanted(library: Library) = Wanted(uri, season, episode, library.resumePoint(key)?.positionMs ?: 0)
    val title: String get() = titled(card, season, episode)
}

/** The title, and which episode of it. */
internal fun titled(card: TitleCard, season: Int?, episode: Int?) = if (season != null && episode != null) "%s · S%02dE%02d".format(card.title, season, episode) else card.title

/**
 * Where playback starts, or null to ask (B601 of the shared standard). [fromStart]: an episode that started by itself
 * (B665) never asks and starts at its beginning, whatever resume point it had.
 */
internal fun startPosition(resume: ResumePoint?, resumeDirectly: Boolean, fromStart: Boolean): Long? =
    if (resume == null || fromStart) 0L else if (resumeDirectly) resume.positionMs else null

/** Two files of the same film or episode, close enough for a place in one to be the same in the other (standard F7). */
internal fun sameLength(aMs: Long?, bMs: Long?) = aMs != null && bMs != null && aMs > 0 && bMs > 0 && abs(aMs - bMs) <= 60_000

/** Two files of the same film or episode whose lengths, both known, say that they are different cuts (standard B227). */
internal fun otherCut(aMs: Long?, bMs: Long?) = aMs != null && bMs != null && aMs > 0 && bMs > 0 && !sameLength(aMs, bMs)

/**
 * [PlayFile], once it is known which file of a release it is: its place is that file's. [settleNext]: near the end, what [next] is once the
 * addons were asked for its files.
 */
@Composable
fun PlayScreen(req: PlayRequest, resumeDirectly: Boolean, fromStart: Boolean, leftMs: Long?, next: PlayRequest?, displayRate: DisplayRate?, originalLanguage: String?, onDone: () -> Unit, onEnded: () -> Unit, onFiles: () -> Unit, onSettings: () -> Unit, onNext: (PlayRequest) -> Unit, settleNext: suspend () -> PlayRequest? = { next }) {
    var file by remember { mutableStateOf(req.takeUnless { it.picksFile && !Playback.isOff(it.uri) }) }
    HideSystemBars()
    when (val f = file) {
        null -> PickFile(req, onDone, onFiles) { file = it }
        else -> ToldToTrakt(f) { PlayFile(f, resumeDirectly, fromStart, leftMs, next, displayRate, originalLanguage, onDone, onEnded, onFiles, onSettings, settleNext, onNext) }
    }
}

/** Which file of the release of [req]: its only one, or the one that is chosen. */
@Composable
private fun PickFile(req: PlayRequest, onDone: () -> Unit, onFiles: () -> Unit, onPick: (PlayRequest) -> Unit) {
    var videos by remember { mutableStateOf(emptyList<NzbFile>()) }
    var error by remember { mutableStateOf<Exception?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    fun pick(file: NzbFile) = onPick(req.copy(uri = fileUri(req.uri, file, videos), nzbFile = file))
    LaunchedEffect(attempt) {
        error = null
        try {
            videos = releaseVideos(req)
            if (videos.size == 1) pick(videos.single())
        } catch (e: java.io.IOException) {
            error = e
        }
    }
    val e = error
    if (e != null) return PlaybackError(req.card, stringResource(R.string.playback_failed), resolveErrorText(e), onFiles = onFiles) { attempt++ }
    Box(Modifier.fillMaxSize()) {
        TitleBackdrop(req.card)
        // The one place that earlier versions kept for a whole release of several isn't read: it can't be known which file it was in.
        if (videos.size > 1) VideoDialog(videos, onDone, ::pick) else Box(Modifier.safeDrawingPadding()) { LoadingView(stringResource(R.string.resolving)) }
    }
}

/** The videos of a release that may be the one to play, never none. */
private suspend fun releaseVideos(req: PlayRequest): List<NzbFile> =
    runInterruptible(Dispatchers.IO) { releaseVideos(req.uri, req.season, req.episode) }

internal fun releaseVideos(uri: String, season: Int?, episode: Int?): List<NzbFile> = try {
    (Playback.secrets.origin() ?: throw NzbUnavailable()).videosAt(uri, season, episode).ifEmpty { throw ArticleMissing() }
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    throw if (e is PackedRelease || e is ArticleMissing || e is UsenetMemoryLow) e else NzbUnavailable()
}

/**
 * Resolve the file, ask whether to resume, then play. [next]: the following episode, if any, for autoplay.
 * [fromStart]: this one started by itself after the episode before it. [leftMs]: the length of the file that was left, when this
 * is another provider's: it goes on without asking only if it is as long.
 */
@Composable
private fun PlayFile(req: PlayRequest, resumeDirectly: Boolean, fromStart: Boolean, leftMs: Long?, next: PlayRequest?, displayRate: DisplayRate?, originalLanguage: String?, onDone: () -> Unit, onEnded: () -> Unit, onFiles: () -> Unit, onSettings: () -> Unit, settleNext: suspend () -> PlayRequest?, onNext: (PlayRequest) -> Unit) {
    val library = LocalLibrary.current
    val off = remember { Playback.isOff(req.uri) }
    val resume = remember { library.resumePoint(req.key) }
    var startAt by remember { mutableStateOf(startPosition(resume, resumeDirectly, fromStart)) }
    /** For how long the start takes: the time at the question isn't the player's. */
    var openedAt by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    fun startFrom(ms: Long) { startAt = ms; openedAt = android.os.SystemClock.elapsedRealtime() }
    // The player gets the whole connection. Where it was left is read once it is gone, to go on at once the next time.
    DisposableEffect(Unit) {
        // Of an addon's, to ask it for the link again (standard B960): before any link is asked for.
        Addons.shared?.note(req.uri, FilesOf(req.card.type, req.card.tmdbId, req.season, req.episode))
        Ahead.preparer.play(req.uri)
        onDispose {
            HomePreview.filmClosed()
            Ahead.preparer.closed(library.resumePoint(req.key)?.takeUnless { NetworkAddress.isOne(req.uri) }?.let { req.wanted(library) })
            // It has a card now, which looks like what the file is of (standard B909).
            if (req.isLoose && NetworkAddress.isOne(req.uri) && library.resumePoint(req.key) != null) NetworkExplorer.shared?.played(req.uri)
        }
    }
    // Another provider's file takes the place of the one left only once it plays: until then nothing says it is as long.
    val noted = leftMs == null || startAt != null
    LaunchedEffect(noted) { if (noted) library.notePlaying(req.key, Playing(req.card, req.uri, req.season, req.episode)) }
    var link by remember { mutableStateOf<ResolvedLink?>(null) }
    var error by remember { mutableStateOf<Exception?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    // A film whose start is on the disk plays from it while its link is asked for (standard B648).
    val late = remember(attempt) { java.util.concurrent.CompletableFuture<ResolvedLink>() }
    DisposableEffect(late) { onDispose { late.cancel(false) } }
    /** Where it had got to when its link turned out dead. */
    var stoppedAt by remember { mutableStateOf<Long?>(null) }
    val context = LocalContext.current
    var measuring by remember { mutableStateOf(startAt == null && (leftMs ?: 0) > 0) }
    LaunchedEffect(Unit) {
        if (!measuring) return@LaunchedEffect
        if (sameLength(fileLengthMs(context, req), leftMs)) startAt = resume?.positionMs
        measuring = false
    }
    val origin = req.uri.startsWith("origin:")
    var choices by remember { mutableStateOf(emptyList<NzbFile>()) }
    var selected by remember { mutableStateOf(req.nzbFile) }
    val network = NetworkAddress.isOne(req.uri)
    var untrusted by remember { mutableStateOf<Pair<NetworkServer?, UntrustedServer>?>(null) }
    val waitingForResume = (origin || selected != null) && startAt == null
    LaunchedEffect(attempt, waitingForResume, selected) {
        if (off || waitingForResume) return@LaunchedEffect
        error = null
        if (network) {
            try {
                val found = runInterruptible(Dispatchers.IO) { networkLink(req.uri, Playback.secrets.networkServers) }
                // Another file is there now (standard F120): there is no place to go on from, nor to ask about.
                if (resume != null && (startAt == null || startAt == resume.positionMs) && library.resumePoint(req.key) == null) startFrom(0L)
                link = found
            } catch (e: UntrustedServer) {
                untrusted = Playback.secrets.networkServers.firstOrNull { it.id == NetworkAddress.parse(req.uri)?.server } to e
            } catch (e: java.io.IOException) {
                error = e
            }
            return@LaunchedEffect
        }
        if (origin && selected == null) {
            try {
                val options = releaseVideos(req)
                if (options.size == 1) selected = options.single() else choices = options
            } catch (e: java.io.IOException) {
                error = e
            }
            return@LaunchedEffect
        }
        val file = selected
        if (file != null) {
            val stream = UsenetStream(file, Playback.secrets.usenetAccounts, com.nubusoft.replayer.usenet.usenetBudget(context), Playback.secrets.usenetLimit)
            val found = ResolvedLink("usenet:video", file.filename, "Usenet", stream, keptAs(file))
            try {
                // Its first article may be long in coming too: what is on the disk plays meanwhile.
                if (withContext(Dispatchers.IO) { KeptFilm.find(Kept.store, keptAs(file))?.block(0) } != null) link = found
                runInterruptible(Dispatchers.IO) { stream.start() }
                link = found
                kotlinx.coroutines.awaitCancellation()
            } catch (e: java.io.IOException) {
                error = e
            } finally {
                stream.close()
            }
            return@LaunchedEffect
        }
        if (withContext(Dispatchers.IO) { KeptFilm.find(Kept.store, req.uri)?.block(0) } != null) link = ResolvedLink.awaited(req.uri, late)
        try {
            link = withContext(Dispatchers.IO) { Playback.resolveCached(req.uri) }.also(late::complete)
        } catch (e: ResolveException) {
            error = e
            late.completeExceptionally(e)
        } catch (e: DebridException) {
            error = e
            late.completeExceptionally(e)
        }
    }
    untrusted?.let { (server, asks) ->
        TrustDialog(asks, onAccept = { untrusted = null; server?.let { Playback.secrets.trust(it, asks.fingerprint) }; attempt++ }, onCancel = onDone)
    }
    val matchRate = com.nubusoft.replayer.ui.isTv() && com.nubusoft.replayer.ui.LocalPrefs.current.matchFrameRate
    // Also with the setting just turned off, when the previous episode left the screen changed.
    val matchSize = com.nubusoft.replayer.ui.isTv() && com.nubusoft.replayer.ui.LocalPrefs.current.matchResolution
    var screenReady by remember { mutableStateOf(displayRate == null || !(matchRate || matchSize || displayRate.changed)) }
    var startPaused by remember { mutableStateOf(false) }
    val opening = stringResource(if (network) R.string.network_opening else R.string.resolving)
    val l = link
    val e = error
    when {
        off -> PlaybackError(req.card, stringResource(R.string.playback_failed), stringResource(R.string.provider_off), stringResource(R.string.nav_settings), onRetry = onSettings)
        // Its server says first whether it is still the file that was left.
        measuring || network && startAt == null && link == null && error == null -> Box(Modifier.fillMaxSize()) { TitleBackdrop(req.card); Box(Modifier.safeDrawingPadding()) { LoadingView(opening) } }
        startAt == null -> Box(Modifier.fillMaxSize()) {
            TitleBackdrop(req.card)
            ResumeDialog(resume!!, onContinue = { startFrom(resume.positionMs) }, onRestart = { startFrom(0L) }, onDismiss = onDone)
        }
        choices.isNotEmpty() -> Box(Modifier.fillMaxSize()) {
            TitleBackdrop(req.card)
            VideoDialog(choices, onDone) { selected = it; choices = emptyList() }
        }
        (e as? ResolveException)?.error == ResolveError.NOT_CONFIGURED ->
            PlaybackError(req.card, stringResource(R.string.resolver_missing), stringResource(R.string.resolver_missing_detail), stringResource(R.string.all_files), onRetry = onFiles)
        (e as? DebridException)?.code == Playback.NO_DEBRID ->
            PlaybackError(req.card, stringResource(R.string.debrid_missing), stringResource(R.string.debrid_missing_detail), stringResource(R.string.all_files), onRetry = onFiles)
        e != null && insecure(e) -> PlaybackError(req.card, stringResource(R.string.playback_failed), resolveErrorText(e), stringResource(R.string.all_files), onRetry = onFiles)
        e != null -> PlaybackError(req.card, stringResource(if (stoppedAt == null) R.string.playback_failed else R.string.playback_stopped), resolveErrorText(e), onFiles = onFiles) {
            startFrom(stoppedAt ?: startAt!!)
            if (stoppedAt != null) startPaused = false
            stoppedAt = null; link = null; error = null; attempt++
        }
        l == null -> Box(Modifier.fillMaxSize()) { TitleBackdrop(req.card); Box(Modifier.safeDrawingPadding()) { LoadingView(opening) } }
        !screenReady -> ScreenRateGate(req, l, displayRate!!, matchRate, matchSize) { paused -> startPaused = paused; screenReady = true }
        else -> Player(req, originalLanguage, l, startAt!!, openedAt, startPaused, next, onDone, onEnded, onFiles, onRestart = { at ->
            startFrom(at); startPaused = false; link = null; attempt++
        }, settleNext, onNext, onLeft = { at -> if (error != null) stoppedAt = at })
    }
}

/** [Library.savePosition] unless what plays, of an addon's link that goes with [given], isn't the file (standard F168). Whether it is finished. */
internal fun Library.savePlace(req: PlayRequest, given: AddonLink?, positionMs: Long, durationMs: Long, ended: Boolean): Boolean {
    if (given?.isAnother != true) return savePosition(req.key, positionMs, durationMs, ended)
    // One kept before its length was looked at is a place in this same notice.
    if (durationMs > 0 && resumePoint(req.key)?.durationMs == durationMs) forgetPoint(req.uri)
    return false
}

/** Nothing of the system over the film on phones and tablets; a swipe from the edge brings its bars back for a moment. */
@Composable
private fun HideSystemBars() {
    if (com.nubusoft.replayer.ui.isTv()) return
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
}

/** The screen's rate for as long as the player is open, whatever plays in it; put back on leaving it or the app. */
@Composable
fun rememberDisplayRate(): DisplayRate? {
    val activity = LocalActivity.current ?: return null
    val rate = remember(activity) { DisplayRate(activity) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(rate, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) rate.suspend() else if (event == Lifecycle.Event.ON_START) rate.resume()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); rate.restore() }
    }
    return rate
}

/**
 * Before any engine exists: finds the video's rate and size and matches the screen to it, so neither picture nor audio (whose
 * HDMI output may vanish during the switch) starts until it settles. Pausing here (OK or a media key) or leaving the
 * app makes the video start paused; Back closes the player as always.
 */
@Composable
private fun ScreenRateGate(req: PlayRequest, link: ResolvedLink, rate: DisplayRate, matchRate: Boolean, matchSize: Boolean, onReady: (paused: Boolean) -> Unit) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var paused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Started again on coming back to the app, so nothing opens in the background.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val known = standardFrameRate(req.fps)
            val needRate = matchRate && rate.switchable()
            val needSize = matchSize && rate.canShowFullHd()
            val probed = if (needSize || needRate && known == null) probeVideo(link, needRate && known == null, needSize) else null
            rate.match(if (needRate) known ?: probed?.fps else null, needSize && probed?.fullHd == true)
            onReady(paused)
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) paused = true }
        lifecycle.addObserver(observer)
        PlayerKeys.handler = { e ->
            val change: Boolean? = when (e.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PAUSE -> true
                KeyEvent.KEYCODE_MEDIA_PLAY -> false
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> !paused
                else -> null
            }
            if (change != null && e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) paused = change
            change != null
        }
        onDispose { PlayerKeys.handler = null; lifecycle.removeObserver(observer) }
    }
    Box(Modifier.fillMaxSize()) {
        TitleBackdrop(req.card)
        Box(Modifier.safeDrawingPadding()) { LoadingView(stringResource(if (paused) R.string.matching_screen_paused else R.string.matching_screen)) }
    }
}

/** Which of a release's videos to play (standard B603). */
@Composable
private fun VideoDialog(videos: List<NzbFile>, onDismiss: () -> Unit, onPick: (NzbFile) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { first.requestFocus() } }
    AskDialog(onDismiss, stringResource(R.string.choose_video), confirm = {}) {
        val scroll = rememberScrollState()
        Column(Modifier.fadeCut(scroll).verticalScroll(scroll), Arrangement.spacedBy(Tokens.s1)) {
            videos.forEachIndexed { i, v ->
                TvButton({ onPick(v) }, Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier)) {
                    Text(v.filename, Modifier.weight(1f))
                    Text(diskAmount(v.approxBytes), Modifier.padding(start = Tokens.s2))
                }
            }
        }
    }
}

/** An [ErrorView] over the title's artwork, like every other screen of the player without a picture. */
@Composable
private fun PlaybackError(card: TitleCard, title: String, error: String, actionLabel: String = stringResource(R.string.retry), onFiles: (() -> Unit)? = null, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        TitleBackdrop(card)
        ErrorView(title, error, actionLabel, boxed = true, onFiles = onFiles, onRetry = onRetry)
    }
}

/** No other try would change it (standard F165). */
private fun insecure(e: Exception) = e is ResolveException && e.error == ResolveError.INSECURE

@Composable
private fun resolveErrorText(e: Exception): String = when {
    e is NetworkFailure || e is UntrustedServer -> stringResource(failureText(e))
    e is NzbUnavailable -> stringResource(R.string.nzb_unavailable)
    e is UsenetMemoryLow -> stringResource(R.string.usenet_memory)
    e is ArticleMissing -> stringResource(R.string.usenet_missing)
    e is PackedRelease -> stringResource(R.string.usenet_packed)
    e is com.nubusoft.replayer.usenet.NoUsenetAccount -> stringResource(R.string.usenet_unconfigured)
    e is com.nubusoft.replayer.usenet.NntpException -> stringResource(R.string.usenet_failed)
    e is ResolveException && e.error == ResolveError.NOT_AVAILABLE -> stringResource(R.string.link_unavailable)
    e is ResolveException && e.error == ResolveError.REJECTED -> stringResource(R.string.resolver_refused)
    e is ResolveException && e.error == ResolveError.RATE_LIMITED -> stringResource(R.string.resolver_limit)
    e is ResolveException && e.error == ResolveError.NETWORK -> stringResource(R.string.resolver_offline)
    insecure(e) -> stringResource(R.string.addon_insecure)
    e is ResolveException && e.error.noLink -> {
        LaunchedEffect(e) { android.util.Log.w("replayer.player", "no link: ${e.error}") }
        stringResource(R.string.provider_no_link)
    }
    e is DebridException && e.code in setOf("LINK_DOWN", "LINK_OFFLINE") -> stringResource(R.string.link_unavailable)
    e is DebridException && e.badKey -> stringResource(R.string.debrid_bad_key)
    // Its code: the rest of the message is the service's own words, or a library's.
    e is DebridException -> stringResource(R.string.debrid_failed, e.code)
    else -> {
        LaunchedEffect(e) { android.util.Log.w("replayer.player", "no link: ${(e as? ResolveException)?.error ?: e.javaClass.simpleName}") }
        stringResource(R.string.unknown_error)
    }
}

/** Only fixed labels and typed status fields cross into the dialog. Messages can contain the entire request. */
private fun DebridException.safeCode() = code.takeIf { it in fileCodes || it.matches(Regex("HTTP_[1-5][0-9]{2}")) }

private val fileCodes = setOf(
    "LINK_DOWN", "LINK_OFFLINE", "LINK_EMPTY", "BAD_RESPONSE", "DOWNLOAD_ERROR", "TIMEOUT", "NETWORK",
    "BAD_TOKEN", "NO_AUTH", "AUTH_BAD_APIKEY", "AUTH_BLOCKED", "LINK_HOST_NOT_SUPPORTED", "LINK_HOST_FULL",
)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun fileDetails(stage: String, uri: String, service: String?, e: Exception, facts: FileFacts?): String {
    val provider = (e as? DebridException)?.service?.label ?: com.nubusoft.replayer.addon.knownService(service) ?: when {
        uri.startsWith("nebula://") -> "Nebula"
        uri.startsWith("origin:") -> "Origin"
        else -> null
    }
    val causes = generateSequence<Throwable>(e) { it.cause }.take(16)
    val status = (e as? ResolveException)?.status
        ?: causes.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
    val code = when {
        status != null && status in 100..599 -> "HTTP $status"
        e is DebridException -> e.safeCode()
        e is kotlinx.coroutines.TimeoutCancellationException -> "timeout ${FileFactsStore.READ_TIMEOUT_MS / 1000} s"
        causes.any { it is java.net.SocketTimeoutException } -> "timeout"
        e is PlaybackException -> e.errorCodeName
        e is NetworkFailure -> e.reason.name
        else -> null
    }
    val container = when (facts?.containerMime) {
        "video/x-matroska" -> "MKV"
        "video/mp4" -> "MP4"
        "video/webm" -> "WebM"
        "video/mp2t" -> "MPEG-TS"
        "video/avi", "video/x-msvideo" -> "AVI"
        else -> null
    }
    val video = facts?.videoMime?.let { mime -> codecLongName(mime).takeIf { it != mime.substringAfter('/') } }
    return listOfNotNull(stage, provider, code, container, video).joinToString(" · ")
}

internal data class FileFailureText(val title: Int, val reason: String)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun unreadableText(e: Exception, unsupported: Boolean = false): FileFailureText {
    val format = FileFailureText(R.string.file_cannot_play, stringResource(R.string.video_unsupported))
    val reason = when {
        (e as? ResolveException)?.error == ResolveError.NOT_CONFIGURED -> stringResource(R.string.resolver_missing) + "\n" + stringResource(R.string.resolver_missing_detail)
        (e as? DebridException)?.code == Playback.NO_DEBRID -> stringResource(R.string.debrid_missing) + "\n" + stringResource(R.string.debrid_missing_detail)
        e is DebridException && !e.badKey && e.safeCode() == null -> stringResource(R.string.file_unreadable_unknown)
        e is NoVideoTrack || e is PlaybackException && e.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> return format
        e.isDeadLink() || (e is PlaybackException && e.isDeadLink()) -> stringResource(R.string.link_unavailable)
        e is kotlinx.coroutines.TimeoutCancellationException || e is java.net.SocketTimeoutException || e is java.net.ConnectException -> stringResource(R.string.network_error_unreachable)
        else -> resolveErrorText(e).takeIf { it != stringResource(R.string.unknown_error) }
            ?: if (unsupported) return format else stringResource(R.string.file_unreadable_unknown)
    }
    return FileFailureText(R.string.file_unreadable, reason)
}

/** Origin did not deliver the release's NZB, or it can't be read. */
private class NzbUnavailable : java.io.IOException()

private const val DECODER_RETRY_DELAY_MS = 1_500L

private const val NEXT_AHEAD_MS = 120_000L

// MPV's video-params appear with the first decoded frame: checked for up to a minute (slow links, long seeks).
private const val HDR_CHECK_TRIES = 120
private const val HDR_CHECK_INTERVAL_MS = 500L

/**
 * What the viewer set during this playback, kept when another engine takes over. Tracks, subtitle delay and boost
 * need no place here: the new engine reads them back from the library and the preferences.
 */
private class ViewerState {
    var fit by mutableStateOf(VideoFit.FIT)
    var showInfo by mutableStateOf(false)
    var autoplayCancelled by mutableStateOf(false)
    /** What was picked, though it plays at 1 while the sound goes out untouched ([HoldSpeed]). */
    var speed by mutableStateOf(1f)
    /** Paused, by the viewer or by leaving the app: an engine taking over must not start playing. */
    var paused = false
}

/** The speed a playback starts at: the last one picked in the series, and 1 in a film (standard B651). */
internal fun startSpeed(library: Library, req: PlayRequest): Float = if (req.season == null) 1f else library.seriesTracksFor(req.card)?.speed ?: 1f

/**
 * The engine chosen in Settings, except HDR/Dolby Vision, which always plays on ExoPlayer (see [startEngine],
 * [hdrHandover]); falling back once to the other one if it can't start this file (see [fallbackEngine]).
 */
@Composable
private fun Player(req: PlayRequest, originalLanguage: String?, first: ResolvedLink, startAtMs: Long, openedAt: Long, startPaused: Boolean, next: PlayRequest?, onDone: () -> Unit, onEnded: () -> Unit, onFiles: () -> Unit, onRestart: (positionMs: Long) -> Unit, settleNext: suspend () -> PlayRequest?, onNext: (PlayRequest) -> Unit, onLeft: (positionMs: Long) -> Unit) {
    val prefs = com.nubusoft.replayer.ui.LocalPrefs.current
    var choice by remember { mutableStateOf(startEngine(prefs.playerEngine, req.hdr)) }
    var fellBack by remember { mutableStateOf(false) }
    var resumeAt by remember { mutableLongStateOf(startAtMs) }
    var link by remember { mutableStateOf(first) }
    LaunchedEffect(first) { if (link.late != null) link = first }
    val library = LocalLibrary.current
    val viewer = remember { ViewerState().apply { paused = startPaused; speed = startSpeed(library, req) } }
    androidx.compose.runtime.key(choice) {
        EnginePlayer(req, originalLanguage, link, resumeAt, openedAt, choice, viewer, next, onDone, onEnded, onFiles, onRestart, settleNext, onNext, onLeft, onStartFailed = { at, current, linkFailure ->
            val other = if (!mpvAvailable) null else fallbackEngine(choice.kind, everReady = false, alreadyFellBack = fellBack, linkFailure = linkFailure)
            if (other != null) { fellBack = true; resumeAt = at; link = current; choice = EngineChoice(other, EngineReason.FALLBACK) }
            other != null
        }, onHdrStream = { at, current, paused -> viewer.paused = paused; resumeAt = at; link = current; choice = EngineChoice(EngineKind.EXO, EngineReason.HDR) })
    }
}

// Player.audioSessionId (the volume boost's effect target) is UnstableApi.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun EnginePlayer(
    req: PlayRequest, originalLanguage: String?, first: ResolvedLink, startAtMs: Long, openedAt: Long, choice: EngineChoice, viewer: ViewerState, next: PlayRequest?, onDone: () -> Unit,
    /** It played to its end and nothing follows by itself. */
    onEnded: () -> Unit, onFiles: () -> Unit,
    /** A broken Usenet download can't be prepared again: the whole playback starts over at that position. */
    onRestart: (positionMs: Long) -> Unit,
    settleNext: suspend () -> PlayRequest?,
    onNext: (PlayRequest) -> Unit,
    /** It goes away, once it had started, at that position. */
    onLeft: (positionMs: Long) -> Unit,
    /** Before the first READY: whether the caller switched engine (then this one is going away). */
    onStartFailed: (positionMs: Long, link: ResolvedLink, linkFailure: Boolean) -> Boolean,
    /** MPV found the stream is HDR (see [hdrHandover]): the caller moves it to ExoPlayer at that position. */
    onHdrStream: (positionMs: Long, link: ResolvedLink, paused: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val library = LocalLibrary.current
    val scope = rememberCoroutineScope()
    var failure by remember { mutableStateOf<PlaybackException?>(null) }
    val nextNow by rememberUpdatedState(next)
    /** Why there was no other link to go on with. */
    var notAsked by remember { mutableStateOf<Exception?>(null) }
    var recoveries by remember { mutableIntStateOf(0) }
    /** A decoder lost while playing was made again, and nothing has played since. */
    var decoderRemade by remember { mutableStateOf(false) }
    var everReady by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    /** An addon's has two: where its link led, and the link itself. */
    var keptReplaced by remember { mutableIntStateOf(0) }
    var startedClean by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf(first) }
    // What plays goes on: it was waiting for this one (B648).
    LaunchedEffect(first) { if (current.late != null) current = first }
    /** Why a link of an addon's can't be read, whoever asks for it. */
    fun refused() = current.given?.failure
    /** What plays isn't the file but, say, a service's notice: nothing of it is kept (standard F168). */
    fun isAnother() = current.given?.isAnother == true
    val savedTracks = remember { library.tracksFor(req.uri) }
    val series = req.season != null
    val seriesTracks = remember { if (series) library.seriesTracksFor(req.card) else null }
    var subtitleDelayMs by remember { mutableIntStateOf(savedTracks?.subtitleDelayMs ?: 0) }
    val assFileStyle = com.nubusoft.replayer.ui.LocalPrefs.current.assFileStyle
    val dvConvert = com.nubusoft.replayer.ui.LocalPrefs.current.dolbyVisionConvert
    val matchRate = com.nubusoft.replayer.ui.isTv() && com.nubusoft.replayer.ui.LocalPrefs.current.matchFrameRate
    val userPrefs = com.nubusoft.replayer.ui.LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val prefsRev = userPrefs.revision.intValue
    // The setting, unless this title says otherwise (its audio menu).
    var softwareHere by remember { mutableStateOf(library.softwareAudioFor(req.card, req.uri)) }
    val softwareSetting = userPrefs.audioDecoding == AudioDecoding.SOFTWARE
    val decoding = when (softwareHere) {
        true -> AudioDecoding.SOFTWARE
        false -> if (softwareSetting) AudioDecoding.AUTO else userPrefs.audioDecoding
        null -> userPrefs.audioDecoding
    }
    // libmpv can fail to start (native library, GL): that counts as a start failure too.
    val created: Result<PlaybackEngine> = remember {
        runCatching {
            when (choice.kind) {
                EngineKind.EXO -> ExoEngine(context, req, assFileStyle, dvConvert, matchRate, first.usenet?.playerBytes ?: ReadAhead.of().playerBytes, openedAt)
                EngineKind.MPV -> if (mpvAvailable) MpvEngine(context, req, assFileStyle, first.usenet?.playerBytes ?: ReadAhead.of().playerBytes, openedAt) else error("MPV requires Android 8")
            }.apply {
                setAudioDecoding(decoding)
                load(first, startAtMs)
                if (viewer.speed != 1f) player.setPlaybackSpeed(viewer.speed)
                if (viewer.paused) player.pause()
            }
        }
    }
    val engine = created.getOrNull()
    if (engine == null) {
        var switching by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) { switching = onStartFailed(startAtMs, first, false) }
        if (!switching) PlaybackError(req.card, stringResource(R.string.playback_failed), stringResource(R.string.unknown_error), onFiles = onFiles) { onRestart(startAtMs) }
        return
    }
    engine.subtitleDelayMs = subtitleDelayMs
    var headerStereo by remember { mutableStateOf(stereoOf(engine.player.currentTracks)) }
    DisposableEffect(engine) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { stereoOf(tracks)?.let { headerStereo = it } }
        }
        engine.player.addListener(listener)
        onDispose { engine.player.removeListener(listener) }
    }
    val stereo = headerStereo ?: FileFactsStore.of(req.uri)?.stereo ?: req.stereo
    engine.stereo = stereo.takeIf { userPrefs.stereo2d }
    // The catalog doesn't always say (Continue watching, untagged files): MPV reports the transfer once it has decoded
    // video. Read from the stream, never guessed from an error.
    if (mpvAvailable && engine is MpvEngine) LaunchedEffect(engine) {
        repeat(HDR_CHECK_TRIES) {
            // mpv property reads can wait on its core: off the main thread.
            val gamma = withContext(Dispatchers.Default) { engine.player.property("video-params/gamma") }
            if (gamma != null) {
                if (hdrHandover(choice, gamma)) onHdrStream(engine.player.currentPosition.coerceAtLeast(startAtMs), current, !engine.player.playWhenReady)
                return@LaunchedEffect
            }
            delay(HDR_CHECK_INTERVAL_MS)
        }
    }
    val player = engine.player
    // Volume boost (decoded audio only, see VolumeBoost.kt): a LoudnessEnhancer on the player's audio session, released with the player.
    val booster = remember { VolumeBooster() }
    DisposableEffect(player) {
        booster.attach(player.audioSessionId)
        val listener = object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) { booster.attach(audioSessionId) }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    var savedAt by remember { mutableLongStateOf(-1L) }
    var ended by remember { mutableStateOf(false) }
    var fromItsStart by remember { mutableStateOf(false) }
    val trakt = LocalTraktPlayback.current
    /** Only when it moved: a player left paused has not been watched any further, so its time stays too. */
    fun rememberPosition() {
        if (player.currentPosition == savedAt) return
        savedAt = player.currentPosition
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        if (isAnother()) Playback.forget(req.uri) // The next time the link may open the file.
        val finished = player.currentPosition > 0 && library.savePlace(req, current.given, player.currentPosition, duration, ended)
        if (!isAnother()) trakt?.saved(player.currentPosition, duration, finished)
        // Finished here (not just marked watched earlier): the next episode takes its place in Continue watching.
        val n = nextNow
        if (n != null && finished) {
            library.upNext(n.key, Playing(n.card, n.uri, n.season, n.episode))
        }
    }
    // Until the first frame: the title's backdrop instead of black, and nothing moves where it starts (B649).
    var rendered by remember { mutableStateOf(false) }
    var away by remember { mutableStateOf(false) }
    // Leaving the app (home, another app, screen off) pauses: nothing plays in the background. The position is
    // saved before the TV's home rows are published (MainActivity.onStop). The decoders are for whoever is in front.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                player.pause()
                rememberPosition()
                engine.letGo()
                away = true
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_START && away) {
                away = false
                decoderRemade = false
                if (engine.takeBack()) rendered = false // Its picture went with the decoder.
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    /** The same place again, paused if it was. */
    fun goOn(link: ResolvedLink, at: Long) {
        val paused = viewer.paused
        engine.load(link, at)
        if (paused) player.pause()
        if (away) engine.letGo()
    }
    /** Hands this file to the other engine; false when there is none left to try. */
    fun startFailed(linkFailure: Boolean) = onStartFailed(player.currentPosition.coerceAtLeast(startAtMs), current, linkFailure)
    /** Playing reached what its file lacks (standard F125): neither a new link nor the other engine has it. */
    var reachedCut by remember { mutableStateOf(false) }
    fun tellTrakt() { if (!isAnother()) trakt?.playing(player.playWhenReady, player.currentPosition, player.duration) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = failed(error, engine.cutShort(error))

            /** [cut] null: to be asked of the file itself. */
            private fun failed(error: PlaybackException, cut: Boolean?) {
                if (current.usenet?.failure != null || current.network?.failure != null || refused() != null) {
                    failure = error
                    return
                }
                if (current.late?.isDone == true && runCatching { current.late?.get() }.isFailure) return // The link was dead: this player goes.
                if (cut == null) {
                    scope.launch { failed(error, isCut(context, current)) }
                    return
                }
                // Before its first picture, parts kept of another file may be what says so: once more without them.
                if (cut && (everReady || startedClean || !engine.isOtherFile(error))) {
                    if (!isAnother()) FileFactsStore.putCut(req.uri)
                    reachedCut = true
                    failure = error
                    return
                }
                val linkFailure = current.usenet == null && current.network == null && engine.isLinkFailure(error)
                val clean = !startedClean && current.usenet == null && current.network == null && engine.isOtherFile(error)
                // Links expire: ask for a fresh one and carry on from the same place, silently, at most twice.
                // A kept one that gives no picture doesn't count (B809).
                val kept = (runCatching { current.late?.takeIf { it.isDone }?.get() }.getOrNull() ?: current).kept
                val replaces = linkFailure && !everReady && keptReplaced < 2 && kept
                if (clean || linkFailure && (replaces || recoveries < MAX_RECOVERIES)) {
                    if (clean) startedClean = true else if (replaces) keptReplaced++ else recoveries++
                    val at = player.currentPosition
                    scope.launch {
                        // One just given is right, and what was on disk wrong; an old one may be what changed.
                        if (linkFailure || kept) Playback.forget(req.uri)
                        val fresh = try {
                            withContext(Dispatchers.IO) { Playback.resolveCached(req.uri) }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            notAsked = e; failure = error
                            return@launch
                        }
                        current = fresh
                        goOn(fresh, at)
                    }
                } else if (recoveries < MAX_RECOVERIES && engine.isDecoderInitFailure(error)) {
                    recoveries++
                    val at = player.currentPosition
                    scope.launch {
                        delay(DECODER_RETRY_DELAY_MS)
                        goOn(current, at)
                    }
                } else if (everReady && !decoderRemade && engine.isDecoderLost(error)) {
                    decoderRemade = true
                    val paused = viewer.paused
                    player.prepare()
                    if (!paused) player.play() // MPV stops on an error.
                    if (away) engine.letGo()
                } else if (!everReady && startFailed(linkFailure)) {
                    Unit // The other engine takes over.
                } else {
                    // Retry asks for another.
                    if (linkFailure) Playback.forget(req.uri)
                    failure = error
                }
            }
            // A video format this device can't decode is no error to ExoPlayer: it would play the sound alone.
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (engine.kind == EngineKind.EXO && !everReady && tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO)) {
                    val small = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                        .all { g -> (0 until g.length).all { softwareDecodable(g.getTrackFormat(it).width, g.getTrackFormat(it).height) } }
                    if (!small || !startFailed(linkFailure = false)) {
                        player.stop() // Or the sound would go on under the error.
                        failure = PlaybackException("Unsupported video format", null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
                    }
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // MPV also stops on an error, which is not the viewer pausing.
                if (player.playerError == null) { viewer.paused = !playWhenReady; tellTrakt() }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { moving = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) { everReady = true; tellTrakt() }
                if (state != Player.STATE_ENDED) return
                // Now, though its last position may be saved already: only here is it known that it ended (B681).
                ended = true
                savedAt = -1
                rememberPosition()
                if (isAnother()) {
                    // Left at a place that it doesn't reach, it hasn't been seen; and nothing follows what wasn't the film.
                    if (startAtMs > 0 && !fromItsStart) { fromItsStart = true; ended = false; player.seekTo(0) } else onDone()
                    return
                }
                fun follow(n: PlayRequest?) = if (n != null && !viewer.autoplayCancelled) onNext(n) else if (n == null) onEnded() else onDone()
                val n = nextNow
                // It got here before its last minutes did.
                if (n?.uri == Addons.UNASKED && !viewer.autoplayCancelled) scope.launch { follow(settleNext()?.takeIf { it.uri != Addons.UNASKED }) } else follow(n)
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    // It plays again: whatever fails from here on is another failure (B610).
    LaunchedEffect(moving) { if (moving) { if (!isAnother()) FileFactsStore.opened(req.uri, player.currentTracks, engine.kind); delay(RECOVERED_MS); recoveries = 0; decoderRemade = false } }
    HoldSpeed(player, viewer.speed) { engine.outputBitstream }
    // Panel open or not, so its averages are ready when it opens.
    LaunchedEffect(engine, current) {
        while (true) {
            engine.traffic.sample(current)
            engine.sample()
            delay(1000)
        }
    }
    // Every 30 s, so a crash or a killed app loses little; and on leaving.
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            rememberPosition()
        }
    }
    // The screen stays on while the film plays, loading included. Paused, ended or failed it is let go, so the device's
    // own screen saver starts at its usual time and nothing stays fixed on the TV.
    var watching by remember(player) { mutableStateOf(player.playWhenReady) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) { watching = keepsScreenOn(p.playWhenReady, p.playbackState, p.playerError != null) }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    DisposableEffect(watching && failure == null) {
        if (watching && failure == null) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    DisposableEffect(Unit) {
        onDispose {
            rememberPosition()
            if (everReady) onLeft(player.currentPosition)
            booster.release()
            engine.release()
        }
    }
    // The next episode is got ready in the last two minutes of this one, so autoplay starts without the wait.
    // From its beginning, where autoplay starts it (B665). Of an addon only its list of files is asked for (B663).
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(player, next) {
        // Nothing of a file of the user's own servers is got ready (B911).
        val n = next?.takeUnless { NetworkAddress.isOne(it.uri) } ?: return@LaunchedEffect
        while (true) {
            val left = player.duration - player.currentPosition
            if (player.duration > 0 && left < NEXT_AHEAD_MS) { if (!settled) { settled = true; if (settleNext() != n) break }; Ahead.preparer.next(n.wanted(library).copy(fromMs = 0)); break }
            delay(10_000)
        }
    }
    // Wraps whichever engine's Player is active; a fallback to the other engine recreates it with the new player.
    /** The file has no picture (standard B906), as its own header says. */
    var soundOnly by remember { mutableStateOf(false) }
    PlayerSession(player, started = { rendered })
    val f = failure
    if (f != null) {
        val title = stringResource(if (everReady) R.string.playback_stopped else R.string.playback_failed)
        val restart = { onRestart(if (everReady) player.currentPosition.coerceAtLeast(0) else startAtMs) }
        if (reachedCut) {
            PlaybackError(req.card, stringResource(R.string.playback_stopped), stringResource(R.string.file_incomplete_detail), stringResource(R.string.all_files), onRetry = onFiles)
            return
        }
        val downloadError = current.usenet?.failure ?: current.network?.failure ?: refused()
        if (downloadError != null && insecure(downloadError)) {
            PlaybackError(req.card, title, resolveErrorText(downloadError), stringResource(R.string.all_files), onRetry = onFiles)
            return
        }
        if (downloadError != null) {
            PlaybackError(req.card, title, resolveErrorText(downloadError), onFiles = onFiles, onRetry = restart)
            return
        }
        if (f.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) {
            PlaybackError(req.card, stringResource(R.string.playback_failed), stringResource(R.string.video_unsupported), stringResource(R.string.all_files), onRetry = onFiles)
            return
        }
        if (f.errorCode == PlaybackException.ERROR_CODE_TIMEOUT && engine.kind == EngineKind.MPV) {
            // This player is lost: Retry needs a new one.
            PlaybackError(req.card, title, stringResource(R.string.mpv_stuck), onFiles = onFiles, onRetry = restart)
            return
        }
        val why = notAsked?.let { resolveErrorText(it) }
            // Never the player's own message: it is the library's, for whoever writes it (B608).
            ?: if (engine.isLinkFailure(f)) stringResource(R.string.link_unavailable) else stringResource(R.string.unknown_error)
        if (!everReady) {
            PlaybackError(req.card, title, why, onFiles = onFiles, onRetry = restart)
            return
        }
        PlaybackError(req.card, title, why, onFiles = onFiles) {
            failure = null; notAsked = null; recoveries = 0; decoderRemade = false; rendered = false; player.prepare(); player.play()
        }
        return
    }
    var buffering by remember { mutableStateOf(true) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { rendered = true }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
                if (state != Player.STATE_READY || player.currentTracks.run { isEmpty || containsType(C.TRACK_TYPE_VIDEO) }) return
                // There won't be a first frame.
                soundOnly = true
                rendered = true
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    var controlsVisible by remember { mutableStateOf(true) }
    val nextCard = remember { NextCard() }
    val subtitleStyle = userPrefs.subtitleStyle
    val boost = userPrefs.volumeBoost
    booster.setLevel(boost)
    engine.setBoost(boostGain(boost))
    val boostWorks = booster.working || engine.converts
    engine.setAudioDecoding(decoding)
    val info = if (viewer.showInfo) remember { InfoState() } else null
    val about = InfoAbout(req.title, req.uri, current, choice.reason, viewer.fit, if (engine.boostable && boostWorks) boostGain(boost) else 1f, stereo, oneEye = engine.stereo != null)
    Box(Modifier.fillMaxSize().background(Tokens.videoBlack)) {
        engine.Video(viewer.fit, controlsVisible, subtitleStyle, Modifier.fillMaxSize())
        if (!rendered) TitleBackdrop(req.card)
        if (soundOnly) SoundCover(current)
        if (buffering) LoadingView()
        PlayerControls(
            player, req.title, info,
            onToggleInfo = { viewer.showInfo = !viewer.showInfo },
            onVisibleChange = { controlsVisible = it },
            infoPanel = { if (info != null) engine.Info(about, info, Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(if (com.nubusoft.replayer.ui.isPhoneSideways()) Tokens.s1 else Tokens.s4)) },
            onBack = onDone,
            fit = viewer.fit,
            onCycleResize = { viewer.fit = VideoFit.entries[(viewer.fit.ordinal + 1) % VideoFit.entries.size] },
            boosted = boost > 100,
            boostLabel = stringResource(R.string.volume_boost_short) + " " + when {
                !engine.boostable || !boostWorks -> stringResource(R.string.volume_boost_unsupported)
                engine.outputBitstream == true -> stringResource(R.string.volume_boost_bitstream)
                else -> "$boost %"
            },
            boostAvailable = engine.boostable && boostAvailable(engine.outputBitstream, boostWorks),
            onCycleBoost = { userPrefs.volumeBoost = nextBoost(boost) },
            speedOffered = speedOffered(engine.outputBitstream),
            onSpeedPicked = { speed ->
                viewer.speed = speed
                if (series) library.saveSeriesTracks(req.card) { it.copy(speed = speed) }
            },
            softwareAudio = if (engine.choosesDecoder) decoding == AudioDecoding.SOFTWARE else null,
            onSoftwareAudio = { on ->
                softwareHere = on.takeIf { it != softwareSetting }
                library.saveSoftwareAudio(req.card, req.uri, softwareHere)
            },
            savedTracks = savedTracks,
            seriesTracks = seriesTracks,
            defaults = TrackDefaults(userPrefs.trackCombos, userPrefs.forcedSubtitles, originalLanguage),
            subtitleDelayMs = subtitleDelayMs,
            onSubtitleDelay = { subtitleDelayMs = it; library.saveTracks(req.uri, subtitleDelayMs = it) },
            onTracksConverted = { library.convertTracks(req.uri, it) },
            onTracksPicked = { a, s, traits ->
                library.saveTracks(req.uri, a, s)
                if (series) library.saveSeriesTracks(req.card) {
                    if (a != null) it.copy(audio = traits) else it.copy(subtitle = traits, subtitleOff = traits == null)
                }
            },
            bitstreams = engine::bitstreams,
            nextCard = nextCard,
            started = rendered,
            audioNote = { f, supported, selected -> engine.audioNote(context, f, supported, selected) },
        )
        if (next != null && next.uri != Addons.UNASKED && !isAnother() && !viewer.autoplayCancelled) NextEpisodeCard(player, next, nextCard, controlsVisible, onPlay = { onNext(next) }, onCancel = { viewer.autoplayCancelled = true })
    }
}

/** What an audio file shows (standard B906): the picture it carries or, without one, a note. */
@Composable
private fun SoundCover(link: ResolvedLink) {
    val context = LocalContext.current
    val cover by androidx.compose.runtime.produceState<ByteArray?>(null) { value = coverOf(context, link) }
    Box(Modifier.fillMaxSize().background(Tokens.background), contentAlignment = Alignment.Center) {
        val picture = cover
        if (picture != null) coil3.compose.AsyncImage(picture, null, Modifier.heightIn(max = Specs.Network.coverMax))
        else Icon(Icons.Rounded.MusicNote, null, Modifier.size(Specs.Network.note), Tokens.textMuted)
    }
}

private const val MAX_RECOVERIES = 2
/** Of playing without a stop, after which the count starts again (standard B610). */
private const val RECOVERED_MS = 10_000L

/** Whether the viewer is watching, or waiting to: not paused, finished or stopped by an error. */
internal fun keepsScreenOn(playWhenReady: Boolean, state: Int, failed: Boolean) = playWhenReady && !failed && state != Player.STATE_ENDED

@Composable
private fun ResumeDialog(resume: ResumePoint, onContinue: () -> Unit, onRestart: () -> Unit, onDismiss: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AskDialog(
        onDismiss, stringResource(R.string.resume_title),
        confirm = {
            TvButton(onClick = onContinue, modifier = Modifier.focusRequester(focus)) { Text(stringResource(R.string.continue_from, formatPosition(resume.positionMs))) }
        },
        dismiss = { TvOutlinedButton(onClick = onRestart) { Text(stringResource(R.string.from_beginning)) } },
    ) {
        Text(
            if (resume.durationMs > 0) stringResource(R.string.resume_stopped_at_of, formatPosition(resume.positionMs), formatPosition(resume.durationMs))
            else stringResource(R.string.resume_stopped_at, formatPosition(resume.positionMs)),
        )
    }
}

internal fun formatPosition(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

/** In the last [NEXT_CARD_MS] of an episode: what plays next and when, with Play now (focused) and Cancel. */
@Composable
internal fun BoxScope.NextEpisodeCard(player: Player, next: PlayRequest, card: NextCard, controlsVisible: Boolean, onPlay: () -> Unit, onCancel: () -> Unit) {
    var remainingMs by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(player) {
        while (true) {
            val duration = player.duration
            val settled = player.playbackState == Player.STATE_READY && duration != C.TIME_UNSET && duration > NEXT_CARD_MS * 2 && player.currentPosition > 0
            remainingMs = if (!settled) null else (duration - player.currentPosition).coerceAtLeast(0)
            delay(250)
        }
    }
    val left = remainingMs ?: return
    if (left > NEXT_CARD_MS) return
    DisposableEffect(card) {
        card.cancel = onCancel
        card.shown = true
        onDispose { card.shown = false; card.focused = false }
    }
    LaunchedEffect(Unit) { runCatching { card.play.requestFocus() } }
    val episode = if (next.season != null && next.episode != null) "S%02dE%02d".format(next.season, next.episode) else next.title
    Column(
        Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(Tokens.s4)
            .padding(bottom = if (controlsVisible) Specs.Player.cardAboveControls else 0.dp)
            .background(Tokens.videoScrim, Tokens.shapePanel).padding(Tokens.s3),
    ) {
        Text(stringResource(R.string.next_episode), color = Tokens.onVideo, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.next_in, episode, ((left + 999) / 1000).toInt()), color = Tokens.onVideoSoft)
        Row(
            Modifier.padding(top = Tokens.s2).onFocusChanged { card.focused = it.hasFocus }
                // An arrow never leaves for the controls behind it.
                .focusProperties { onExit = { if (requestedFocusDirection != FocusDirection.Exit) cancelFocusChange() } }.focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(Tokens.s1),
        ) {
            TvButton(onClick = onPlay, modifier = Modifier.focusRequester(card.play)) { Text(stringResource(R.string.play_now)) }
            TvOutlinedButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
        }
    }
}

private const val NEXT_CARD_MS = 15_000L
