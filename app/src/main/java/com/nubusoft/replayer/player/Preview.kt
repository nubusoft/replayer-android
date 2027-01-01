// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.os.SystemClock
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.nubusoft.replayer.BuildConfig
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.FilesOf
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.PlaybackPrefs
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.catalog.SourcePicker
import com.nubusoft.replayer.data.Kept
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.data.Watching
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.namedFacts
import com.nubusoft.replayer.ui.LocalLibrary
import com.nubusoft.replayer.ui.LocalPrefs
import com.nubusoft.replayer.ui.Tokens
import com.nubusoft.replayer.ui.filesOf
import com.nubusoft.replayer.usenet.PackedRelease
import com.nubusoft.replayer.usenet.usenetBudget
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/*
 * What is half watched plays behind a TV's Home while the focus rests on its card: rules B225 to B233 of the shared standard.
 */

private const val REST_MS = 1_000L
private const val LASTS_MS = 30_000L
private const val FADES_MS = 1_500
/** Without a picture by then, the artwork stays. */
private const val GIVE_UP_MS = 10_000L
/** When its memory is looked at for the log. */
private const val SETTLED_MS = 5_000L

/** What a preview holds of its file. The film's own is [ReadAhead]. */
internal object PreviewBuffer {
    /** Its player's, ahead of the picture: for half a minute. */
    const val BYTES = 24 shl 20
    /** The whole allowance of its Usenet stream, which works with half of it (8 MB of parts) and leaves the rest for a player. */
    const val USENET_BYTES = 16 shl 20
}

/** Which card of Continue watching has the focus, if one has it. Main thread. */
object HomePreview {
    /** A new one each time the focus arrives, so that it plays again on coming back. */
    class Rest(val watching: Watching)

    var rest by mutableStateOf<Rest?>(null)
        private set
    /** A film has just closed: the focus coming back to its card isn't the user choosing it. */
    private var waiting = false

    fun rest(w: Watching) { rest = if (waiting) null else Rest(w) }
    fun leave() { rest = null }
    fun filmClosed() { waiting = true; rest = null }
    /** An arrow of the remote. */
    fun moved() { waiting = false }
}

private val String.usenet get() = startsWith("origin:")

/**
 * [files], with the one that was [left] when no title lists it: a release that Origin hasn't, which can still be there and whose
 * header tells what it is, or a plain file of a server (B909), which has nothing but its name.
 */
internal fun withLeft(left: String, files: List<Source>): List<Source> {
    if (files.any { it.uri == left }) return files
    val name = NetworkAddress.parse(left)?.name?.text
    if (name == null && !left.usenet) return files
    val said = namedFacts(name.orEmpty())
    return files + Source(0, left, said.quality, said.hdr, false, emptyList(), emptyList(), false, 0)
}

/**
 * The file to show of what was left at [left], among all the [files] of that film or episode, never one in HDR or Dolby Vision (B227):
 * the same if it isn't above 1080p; else one of 1080p, in the user's language if there is; else the lightest, and one above 1080p only
 * if there is nothing else. Another one from Usenet comes after all of the rest, whatever they are (B228). Null: none. [unfit]: files
 * that won't do, whatever the catalog says. One in 3D only if there is no other (B328).
 */
internal fun previewFile(left: String, files: List<Source>, prefs: PlaybackPrefs, ahead: Boolean = false, unfit: (String) -> Boolean = { false }): Source? {
    val fit = files.filter {
        // Nothing of an addon's is opened before Play (B811), unless [ahead], and never what isn't ready (B812).
        (!Addons.isOne(it.uri) || ahead && it.ready) && it.plays(prefs.stereo2d) && !it.hdr && it.hdrFormat == null && !unfit(it.uri) && (it.uri == left || it.uri.startsWith("nebula://") || it.uri.usenet || Addons.isOne(it.uri))
    }
    return fit.firstOrNull { it.uri == left && it.quality != Quality.UHD && !it.threeD } ?: fit.minWithOrNull(
        compareBy<Source> { it.threeD }.thenBy { it.uri != left && it.uri.usenet }
            .thenBy { when (it.quality) { Quality.FHD -> 0; Quality.HD, Quality.SD -> 1; Quality.UNKNOWN -> 2; Quality.UHD -> 3 } }
            // Those of 1080p are alike whatever they weigh.
            .thenBy { if (it.quality == Quality.FHD) SourcePicker.language(it, prefs) else 0 }
            .thenBy { if (it.sizeBytes > 0) it.sizeBytes else Long.MAX_VALUE }.thenBy { SourcePicker.language(it, prefs) }.thenBy { it.uri },
    )
}

/** Its picture covers the view, as the still one does (B225): Media3 counts pixels that aren't square. */
@OptIn(UnstableApi::class)
internal fun previewView(context: Context) = EyeView(context).apply {
    useController = false
    isFocusable = false
    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
    // Android makes the picture's surface when the window next draws, and a page that stands still doesn't.
    addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.post { v.rootView.invalidate() } }
}

/** The film behind Home. */
class PreviewFilm {
    internal var player by mutableStateOf<ExoPlayer?>(null)
    /** Those of the film that plays. */
    internal var bars by mutableStateOf(Bars.NONE)
    internal var stereo by mutableStateOf<Stereo?>(null)
    internal var surface: SurfaceView? = null
        private set
    private val seeing = Animatable(0f)
    /** From 0, the still picture, to 1. */
    val seen get() = seeing.value

    internal suspend fun appear() { seeing.animateTo(1f, tween(Tokens.BACKDROP_FADE_MS)) }
    internal suspend fun vanish() { seeing.animateTo(0f, tween(FADES_MS)) }
    internal suspend fun hide() = seeing.snapTo(0f)

    @OptIn(UnstableApi::class)
    @Composable
    fun Picture() {
        val now = player ?: return
        AndroidView(
            factory = { previewView(it).apply { surface = videoSurfaceView as? SurfaceView } },
            update = { it.stereo = stereo; it.player = now },
            onRelease = { it.player = null; surface = null },
            // Larger than the screen, about its centre, for the bars of the picture to fall outside.
            modifier = Modifier.fillMaxSize().layout { view, screen ->
                val (w, h) = screen.maxWidth to screen.maxHeight
                val size = now.videoSize
                val zoom = if (bars == Bars.NONE || size.width == 0 || size.height == 0) 1f
                else (size.width * size.pixelWidthHeightRatio / size.height).let { coverZoom(w.toFloat() / h, stereo?.cutOf(it)?.aspect ?: it, bars) }
                val placed = view.measure(Constraints.fixed((w * zoom).roundToInt(), (h * zoom).roundToInt()))
                layout(w, h) { placed.place((w - placed.width) / 2, (h - placed.height) / 2) }
            },
        )
    }
}

/** Plays what the focus rests on, while this window has the remote and the setting is on. */
@Composable
fun rememberPreview(repo: CatalogRepository): PreviewFilm {
    val context = LocalContext.current.applicationContext
    val library = LocalLibrary.current
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val film = remember { PreviewFilm() }
    // Without it there is a dialog on top, the screen saver or another app.
    val rest = HomePreview.rest.takeIf { prefs.preview && LocalWindowInfo.current.isWindowFocused }
    LaunchedEffect(rest, prefs.addonAhead) {
        film.hide()
        if (rest == null) return@LaunchedEffect
        delay(REST_MS)
        try {
            whileMemoryLasts(context) { play(context, film, repo, rest.watching, library, prefs) }
        } catch (e: ShortOfMemory) {
            // The still picture at once: its film is gone.
            film.hide()
            android.util.Log.i("replayer.preview", "not shown, or stopped: too little memory, ${e.free}")
        } catch (_: TimeoutCancellationException) {
            android.util.Log.i("replayer.preview", "not shown: too slow")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Silent: OK plays the real file, and says what is wrong. The message may carry an address.
            android.util.Log.i("replayer.preview", "not shown: ${(e.cause ?: e).javaClass.simpleName} ${(e as? PlaybackException)?.errorCodeName.orEmpty()}")
        }
    }
    return film
}

/** To measure on a device what [PREVIEW_START_BYTES] and [PREVIEW_STOP_BYTES] rest on. */
private fun logMemory(context: Context, at: String, app: AppMemory = appMemory()) {
    if (BuildConfig.DEBUG) android.util.Log.d("replayer.preview", "memory $at: ${freeMemory(context)}; $app")
}

/** Whether the device keeps up. */
@OptIn(UnstableApi::class)
private fun logFrames(at: String, player: ExoPlayer) {
    val c = player.videoDecoderCounters ?: return
    if (BuildConfig.DEBUG) android.util.Log.d("replayer.preview", "frames $at: ${c.apply { ensureUpdated() }.renderedOutputBufferCount} drawn, ${c.droppedBufferCount} dropped")
}

/** Files that were asked for and won't do, as their own header or their release said: not asked for again. */
private val refused: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

/** Files above 1080p by their own header, whatever the catalog says. */
private val tall: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

/** Files in 3D by their own header, whatever the catalog says. */
private val inStereo: MutableMap<String, Stereo> = java.util.concurrent.ConcurrentHashMap()

/** What bars the files shown have. */
private val barred: MutableMap<String, Bars> = java.util.concurrent.ConcurrentHashMap()

/** How long the files opened for a preview are, by their own header, in ms. */
internal val lengths: MutableMap<String, Long> = java.util.concurrent.ConcurrentHashMap()

/**
 * [previewFile] of what was left, which was [leftMs] long (0: not known): another file known to be another cut isn't taken. Origin's files are only known once it is asked for them: when none of the others will do, or to know
 * what the release that was left is before spending its NZB. With its provider switched off, the file that OK would play from one that
 * is on takes the place of the one left (F7). Blocking.
 */
internal fun choose(repo: CatalogRepository, p: Playing, prefs: PlaybackPrefs, leftMs: Long): Source? {
    val off = Playback.isOff(p.uri)
    if (off) runCatching { repo.lookUp(p.card) }
    val ahead = Addons.ahead()
    // Its addon's list says whether it is there, and ready.
    if (ahead && !off && Addons.isOne(p.uri)) runCatching { repo.addons?.isGone(p.uri, FilesOf(p.card.type, p.card.tmdbId, p.season, p.episode)) }
    val listed = repo.filesOf(p)
    val left = if (off || p.uri.isEmpty()) SourcePicker.best(listed, prefs, Playback.deviceCaps())?.uri ?: return null else p.uri
    fun chosen(files: List<Source>) = previewFile(
        left, withLeft(left, files).map(FileFactsStore::apply).map { if (it.uri in tall) it.copy(quality = Quality.UHD) else it }
            .map { f -> inStereo[f.uri]?.let { f.copy(threeD = true, stereo = it) } ?: f }, prefs, ahead,
    ) { it in refused || Playback.isOff(it) || (it != p.uri && otherCut(lengths[it], leftMs)) }
    val first = chosen(listed)
    val known = first != null && !(first.uri.usenet && first.quality == Quality.UNKNOWN)
    if (off || known || listed.any { it.uri.usenet } || Playback.secrets.origin() == null) return first
    // Without an answer, those of the others.
    runCatching { repo.lookUp(p.card) }
    return chosen(repo.filesOf(p))
}

/** [again]: its link has just been replaced, and [clean]: what was on disk was of another file. Each is done once. */
@OptIn(UnstableApi::class)
private suspend fun play(
    context: Context, film: PreviewFilm, repo: CatalogRepository, w: Watching, library: Library, prefs: UserPrefs,
    end: Long = SystemClock.elapsedRealtime() + GIVE_UP_MS, again: Boolean = false, clean: Boolean = false,
) {
    val p = w.playing
    val (from, length) = library.resumePoint(w.key) ?: return
    // What came from Trakt was left in a file that nobody here knows: no other is another cut of it.
    val leftMs = if (p.uri.isEmpty()) 0 else length
    suspend fun <T> inTime(block: suspend () -> T) = withTimeout(end - SystemClock.elapsedRealtime()) { block() }
    val original = withContext(Dispatchers.IO) { repo.originalLanguage(p.card) }
    val choosing = prefs.playback(original)
    val file = inTime { runInterruptible(Dispatchers.IO) { choose(repo, p, choosing, leftMs) } }
        ?: return Unit.also { android.util.Log.i("replayer.preview", "not shown: no suitable file") }
    val uri = file.uri
    val asked = try {
        inTime { runInterruptible(Dispatchers.IO) { askAhead(uri, p.season, p.episode) } }
    } catch (e: PackedRelease) {
        // It never will: coming back to the card tries the next.
        refused += uri
        throw e
    }
    // Its server gave another file than the one that was left (standard F120).
    if (library.resumePoint(w.key) == null) return
    var anotherCut = false
    var deadLink = false
    var otherFile = false
    // Of a release with several videos, it isn't known which one it was.
    withFile(context, asked, asked.videos.singleOrNull(), minOf(usenetBudget(context), PreviewBuffer.USENET_BYTES)) { link ->
        logMemory(context, "before")
        val player = previewPlayer(context)
        val told = Told().also(player::addListener)
        val cut = java.util.concurrent.atomic.AtomicBoolean()
        try {
            player.setMediaSource(ProgressiveMediaSource.Factory(videoSource(link, videoHttp()), defaultExtractors { cut.set(true) }).createMediaSource(MediaItem.fromUri(link.url)), from)
            player.prepare()
            // Nothing is decoded before knowing what it is: the TV would already have changed.
            val tracks = inTime { told.tracks.await() }
            if (link.given?.isAnother == true) {
                refused += uri
                Playback.forget(uri)
                android.util.Log.i("replayer.preview", "not shown: its link opens another file")
                return@withFile
            }
            if (cut.get()) FileFactsStore.putCut(uri)
            if (player.duration > 0) lengths[uri] = player.duration
            if (uri != p.uri && otherCut(lengths[uri], leftMs)) {
                anotherCut = true
                return@withFile
            }
            val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
            val video = group?.getTrackFormat(0)
            if (video == null || !normalPicture(video, group.isTrackSupported(0), choosing.stereo2d)) {
                refused += uri
                android.util.Log.i("replayer.preview", "not shown: HDR, 3D or not for this device; ${video?.facts()} ${video?.colorInfo}")
                return@withFile
            }
            val stereo = video.stereo ?: file.stereo
            val untold = stereo != null && !file.threeD
            if (untold) inStereo[uri] = stereo
            val isTall = qualityOf(video.width, video.height) == Quality.UHD
            if (isTall) tall += uri
            if (isTall || untold) {
                if (inTime { runInterruptible(Dispatchers.IO) { choose(repo, p, choosing, leftMs) } }?.uri != uri) {
                    android.util.Log.i("replayer.preview", "not shown: above 1080p or in 3D, and there is a better file; ${video.facts()}")
                    return@withFile
                }
            }
            if (BuildConfig.DEBUG) android.util.Log.d(
                "replayer.preview", "picture: ${if (uri == p.uri) "the file that was left" else "another file"}, ${if (uri.usenet) "Usenet" else "link"}, ${file.sizeBytes shr 20} MB; ${video.facts()} ${video.colorInfo}",
            )
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build()
            startAudio(
                player, tracks, library.tracksFor(uri), if (p.season != null) library.seriesTracksFor(p.card) else null,
                TrackDefaults(prefs.trackCombos, prefs.forcedSubtitles, original),
            )
            film.bars = barred[uri] ?: Bars.NONE
            val eye = stereo.takeIf { choosing.stereo2d }
            film.stereo = eye
            film.player = player
            player.play()
            inTime { told.picture.await() }
            val began = SystemClock.elapsedRealtime()
            // While the still picture hides it.
            if (uri !in barred) film.surface?.let { barsOf(it, eye) }?.let { barred[uri] = it; film.bars = it }
            if (BuildConfig.DEBUG) android.util.Log.d("replayer.preview", "bars: ${barred[uri] ?: "can't be seen"}")
            coroutineScope {
                val appearing = launch { film.appear() }
                val measuring = launch {
                    delay(SETTLED_MS)
                    if (BuildConfig.DEBUG) logMemory(context, "at 5 s", withContext(Dispatchers.IO) { appMemory(whole = true) })
                    logFrames("at 5 s", player)
                }
                withTimeoutOrNull(LASTS_MS - (SystemClock.elapsedRealtime() - began)) { told.over.await() }
                appearing.cancel()
                measuring.cancel()
            }
            coroutineScope {
                val vanishing = launch { film.vanish() }
                while (vanishing.isActive) { player.volume = film.seen; delay(50) }
            }
        } catch (e: PlaybackException) {
            if (generateSequence<Throwable>(e) { it.cause }.any { it is UntoldHdr }) refused += uri
            if (asked.link == null || asked.link.network != null) throw e
            deadLink = e.isDeadLink()
            otherFile = e.isOtherFile()
            // One just given is right, and what was on disk wrong; an old one may answer with something else in place of an error.
            if (deadLink || otherFile && asked.link.kept) Playback.forget(uri)
            if (if (deadLink) again else !otherFile || clean) throw e
        } finally {
            film.player = null
            logFrames("after", player)
            player.release()
            logMemory(context, "after")
        }
    }
    if (anotherCut) {
        android.util.Log.i("replayer.preview", "another cut: the next file, if there is one")
        play(context, film, repo, w, library, prefs, end, again, clean)
    } else if (deadLink) {
        android.util.Log.i("replayer.preview", "its link had died: another one")
        play(context, film, repo, w, library, prefs, end, again = true, clean)
    } else if (otherFile) {
        android.util.Log.i("replayer.preview", "another file than the one kept: again without its parts")
        play(context, film, repo, w, library, prefs, end, again, clean = true)
    }
}

/** What the player says, for one that is waiting. */
private class Told : Player.Listener {
    val tracks = CompletableDeferred<Tracks>()
    val picture = CompletableDeferred<Unit>()
    /** It ended, or broke after it had begun. */
    val over = CompletableDeferred<Unit>()

    override fun onTracksChanged(t: Tracks) { if (!t.isEmpty) tracks.complete(t) }
    override fun onRenderedFirstFrame() { picture.complete(Unit) }
    override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) over.complete(Unit) }
    override fun onPlayerError(error: PlaybackException) {
        tracks.completeExceptionally(error); picture.completeExceptionally(error); over.complete(Unit)
    }
}

/** Media3's own times (up to 50 s ahead, nothing kept behind), with a cap. */
@OptIn(UnstableApi::class)
internal fun previewLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder().setTargetBufferBytes(PreviewBuffer.BYTES).build()

/** Picture and sound: no subtitles, images nor anything else a film may need. */
@OptIn(UnstableApi::class)
internal fun previewRenderers(context: Context) = RenderersFactory { handler, video, audio, text, metadata ->
    arrayOf<Renderer>(PreviewVideoRenderer(context, handler, video)) + ReplayerRenderersFactory(context, stereo = true).createRenderers(handler, video, audio, text, metadata)
        .filter { it.trackType == C.TRACK_TYPE_AUDIO }
}

/** Light, in stereo, and with nothing that others can see: no session, no rate of its own for the screen. */
@OptIn(UnstableApi::class)
private fun previewPlayer(context: Context): ExoPlayer = ExoPlayer.Builder(context, previewRenderers(context))
    .setLoadControl(previewLoadControl())
    .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
    .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
    .build().apply {
        // The picture waits for [normalPicture].
        trackSelectionParameters = TrackSelectionParameters.Builder().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
    }
