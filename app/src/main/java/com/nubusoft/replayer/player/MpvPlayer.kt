// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.nubusoft.replayer.BuildConfig
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.net.USER_AGENT
import dev.jdtech.mpv.MPVLib
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64

/**
 * libmpv behind Media3's [Player] interface, so the controls, the next-episode card and (later) a MediaSession drive
 * it exactly as they drive ExoPlayer. mpv reads the video through the app's own data source ([MpvStream], `replayer://`:
 * parallel ranges, the same HTTP rules as ExoPlayer), demuxes with FFmpeg into its RAM cache, renders subtitles with
 * libass, and outputs audio through AudioTrack.
 *
 * Threading: Media3 calls arrive on the main looper and reach mpv through [MpvCore]'s thread, because every mpv call
 * waits for mpv's core; mpv's events arrive on its own thread and are posted back.
 */
@OptIn(UnstableApi::class)
@androidx.annotation.RequiresApi(26)
class MpvPlayer(private val context: Context, bufferBytes: Int? = null) : SimpleBasePlayer(Looper.getMainLooper()), MPVLib.EventObserver, SurfaceHolder.Callback {
    private val main = Handler(Looper.getMainLooper())
    private val mpv = MPVLib.create(context.applicationContext) ?: throw IllegalStateException("libmpv failed to start")

    private val core = MpvCore()

    // Audio focus and unplugged headphones: what ExoPlayer does with setAudioAttributes(…, true) and
    // setHandleAudioBecomingNoisy(true).
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener({ change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
        }, main)
        .build()

    private fun requestFocus() { audio.requestAudioFocus(focusRequest) }
    private fun abandonFocus() { audio.abandonAudioFocusRequest(focusRequest) }

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) { if (!released) pause() }
    }



    /** The system font files linked for libass (see [prepareFonts]). */
    private val fontFiles: List<String>

    /** The family name mpv knows Replayer's subtitle font [id] by. */
    fun fontFamily(id: String): String = MpvFonts.family(id, fontFiles)

    // Written from mpv's thread, read from the main one.
    @Volatile private var positionMs = 0L
    @Volatile private var cacheMs = 0L

    private var mediaItem: MediaItem? = null
    private var usenet: com.nubusoft.replayer.usenet.UsenetStream? = null
    private var lastLink: com.nubusoft.replayer.nebula.ResolvedLink? = null
    private var pending: com.nubusoft.replayer.nebula.ResolvedLink? = null
    /** The `replayer://` URI mpv is playing (see [MpvStream]); never the real URL. */
    private var streamUri: String? = null
    /** The same of the subtitles beside it. */
    @Volatile private var besideUris = emptyMap<String, BesideSubtitle>()
    private var startMs = 0L
    private var surfaceReady = false
    private var surfaceLost = false
    private var loaded = false
    private var durationMs = C.TIME_UNSET
    private var playWhenReady = false
    private var buffering = true
    private var seeking = false
    private var ended = false
    /** It ended well before its duration, and nothing failed on the way: the file is cut short, or the server gave less. */
    var endedEarly = false
        private set
    @Volatile private var released = false
    /** Held by property reads, so [handleRelease] never frees mpv's core under one. */
    private val coreLock = Any()
    private var firstFrame = false
    private var tracks = emptyList<MpvTrack>()
    // Before init: mpv speaks as soon as it is listened to.
    private val told = MpvTrackList({ besideUris.isNotEmpty() }, ::readTracks) { list ->
        main.post { tracks = list; video = list.firstOrNull { it.type == "video" && it.selected }; if (stereo != null) showEye(); showSubtitles(); logTracks(list); checkPicture(); invalidateIfAlive() }
    }
    private var trackParams = TrackSelectionParameters.DEFAULT
    private var speed = 1f
    val traffic = Traffic()
    private var error: PlaybackException? = null
    private val session = context.getSystemService(AudioManager::class.java).generateAudioSessionId()
    /** The output changed: what it takes may have too. */
    private val soundChanged: () -> Unit = { main.post(::mix) }

    init {
        fun opt(name: String, value: String) { mpv.setOptionString(name, value) }
        // libmpv-android copies mpv's log to Android's, with the film's and the tracks' titles in it: a released app keeps its errors only.
        if (!BuildConfig.DEBUG) mpv.requestLogMessages("error")
        // Nothing from outside the app: no config files, scripts, youtube-dl hook or default key bindings.
        opt("config", "no"); opt("load-scripts", "no"); opt("ytdl", "no"); opt("input-default-bindings", "no")
        // Nor what a file names: a playlist's entries, or its segments, would be opened by mpv itself (standard F175).
        opt("access-references", "no")
        opt("idle", "yes"); opt("keep-open", "yes")
        opt("vo", "gpu"); opt("gpu-context", "android"); opt("opengl-es", "yes"); opt("force-window", "no")
        opt("hwdec", "mediacodec,mediacodec-copy"); opt("hwdec-codecs", "all")
        // audio-spdif stays off: with it this libmpv shows one frame and waits for audio that never comes (docs/ui.md).
        opt("ao", "audiotrack,opensles")
        // AudioTrack takes surround whole; where only two channels come out, [mix].
        // The app draws the picture an audio file carries.
        opt("audio-display", "no")
        opt("af", METER)
        // The volume boost is an effect on it, as on ExoPlayer: mpv's own volume has no limiter.
        if (session > 0) opt("audiotrack-session-id", "$session")
        // Network: TLS verified against Android's system CAs; Replayer's own User-Agent; a RAM cache, nothing on disk.
        opt("tls-verify", "yes"); opt("tls-ca-file", writeSystemCas(context).path)
        opt("user-agent", USER_AGENT)
        opt("network-timeout", "30"); opt("cache", "yes"); opt("cache-on-disk", "no")
        val backBytes = bufferBytes?.div(3) ?: (32 * 1024 * 1024)
        opt("demuxer-max-bytes", (bufferBytes?.minus(backBytes) ?: (64 * 1024 * 1024)).toString())
        opt("demuxer-max-back-bytes", backBytes.toString())
        // Subtitles: libass with the fonts in the file (MKV attachments) and a few system ones (no fontconfig scan).
        val fonts = prepareFonts(context)
        fontFiles = fonts.list()?.toList().orEmpty()
        opt("sub-font-provider", "none"); opt("sub-fonts-dir", fonts.path); opt("embeddedfonts", "yes")
        opt("sub-codepage", "auto")
        // On only for what mpv draws itself (see [showSubtitles]).
        opt("sub-visibility", "no")
        mpv.init()
        // Fail closed: without the protocol mpv would have to open the URL itself, outside the app's HTTP rules.
        if (!MpvStream.register(mpv)) {
            mpv.destroy()
            throw IllegalStateException("replayer:// stream protocol unavailable")
        }
        mpv.addObserver(this)
        for ((name, format) in OBSERVED) mpv.observeProperty(name, format)
        main.postDelayed(::checkCore, CORE_CHECK_MS)
        Playback.device.follow(soundChanged)
        ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** A core that stopped answering is an error of its own: the other engine takes over, or the viewer is told. */
    private fun checkCore() {
        if (released) return
        if (core.check { mpv.getPropertyBoolean("pause") }) {
            Log.w("replayer.mpv", "not responding")
            fail(PlaybackException("mpv: not responding", null, PlaybackException.ERROR_CODE_TIMEOUT))
        } else main.postDelayed(::checkCore, CORE_CHECK_MS)
    }

    /** The file's two eyes, when only one of them is to be shown (standard B328); null shows the whole picture. Each [load] sets it. */
    var stereo: Stereo? = null
        set(v) { field = v; showEye() }

    /** What mpv was last told of it. */
    private var eye = mpvStereoProperties(null, null, null)

    /** When a file starts, and again when its size is known. */
    private fun showEye() {
        // The list comes before mpv selects anything, and waiting for that would show the first picture in the wrong shape.
        val videos = tracks.filter { it.type == "video" }
        val frame = videos.firstOrNull { it.selected } ?: videos.firstOrNull()
        val properties = mpvStereoProperties(stereo, frame?.width, frame?.height)
        if (properties != eye) { eye = properties; setProperties(properties) }
    }

    /** Plays [link] from [positionMs]; replaces whatever was playing. Waits for the surface if it isn't there yet. */
    fun load(link: com.nubusoft.replayer.nebula.ResolvedLink, positionMs: Long, item: MediaItem, paused: Boolean = false, stereo: Stereo? = null) {
        require(if (link.usenet != null) link.url == "usenet:video" else if (link.network != null) link.url == NETWORK_URL else isPlayableUrl(link.url))
        usenet = link.usenet
        keepTracks()
        away = false; decoder.forget()
        mediaItem = item; startMs = positionMs; this.positionMs = positionMs
        loaded = false; ended = false; endedEarly = false; error = null; buffering = true; firstFrame = false; tracks = emptyList(); subtitles = ""; showSubtitles(); durationMs = C.TIME_UNSET
        pending = link; lastLink = link
        this.stereo = stereo
        playWhenReady = !paused
        if (!paused) requestFocus()
        if (surfaceReady) startPending()
        invalidateState()
    }

    /** The tracks playing, for when the same file is loaded again: a player plays one title. */
    private var trackOptions = ""
    private fun keepTracks() { if (tracks.any { it.selected }) trackOptions = mpvTrackOptions(tracks) }

    /** Between [letGo] and [takeBack]: nothing is loaded. */
    private var away = false

    /** Frees the file and its decoder; the place, the tracks and the pause stay for [takeBack]. */
    fun letGo() {
        if (released || away || mediaItem == null || error != null || ended) return
        keepTracks()
        away = true; loaded = false; pending = null
        core.send { mpv.command(arrayOf("stop")) }
        invalidateState()
    }

    /** Loads again what [letGo] freed; false when it freed nothing. */
    fun takeBack(): Boolean {
        if (!away) return false
        load(lastLink!!, positionMs, mediaItem!!, paused = !playWhenReady, stereo = stereo)
        return true
    }

    private val decoder = MpvDecoder()
    private var decoderLost = false

    /**
     * mpv goes on in software by itself when the device's decoder dies. It is told as an error, for PlayScreen to make it again (standard
     * B653); a second time, only for what software can't follow.
     */
    private fun onDecoder(now: String?) {
        if (!decoder.lost(now, showing = loaded && firstFrame && surfaceReady && !away && error == null)) return
        if (decoderLost && softwareDecodable(video?.width ?: 0, video?.height ?: 0)) return
        decoderLost = true
        Log.w("replayer.mpv", "hardware decoder lost")
        // Its sound would go on under an error, and load() comes after.
        keepTracks()
        core.send { mpv.command(arrayOf("stop")) }
        fail(PlaybackException("mpv: hardware decoder lost", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
    }

    /** Stops with ExoPlayer's error when mpv goes on without the picture; whether it did. */
    private fun checkPicture(soundOnly: Boolean = false): Boolean {
        if (released || away || error != null || !mpvLostPicture(tracks, loaded, soundOnly)) return false
        Log.w("replayer.mpv", "video can't be shown")
        keepTracks()
        core.send { mpv.command(arrayOf("stop")) }
        fail(PlaybackException("mpv: video can't be shown", null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        return true
    }

    private fun startPending() {
        val link = pending ?: return
        pending = null
        MpvStream.forget(streamUri)
        val uri = MpvStream.uriFor(link, traffic).also { streamUri = it }
        besideUris.keys.forEach(MpvStream::forget)
        val beside = link.beside.associateBy(MpvStream::uriFor).also { besideUris = it }.keys.toList()
        val paused = !playWhenReady
        val start = "start=%.3f".format(java.util.Locale.ROOT, startMs / 1000.0) + trackOptions
        core.send {
            mpv.command(arrayOf("change-list", "sub-files", "clr", ""))
            for (b in beside) mpv.command(arrayOf("change-list", "sub-files", "append", b))
            mpv.setPropertyBoolean("pause", paused)
            mpv.command(arrayOf("loadfile", uri, "replace", "-1", start))
        }
    }

    /** Applies mpv properties (subtitle style, fit); bad values are mpv's to refuse, so failures are ignored. */
    fun setProperties(props: List<Pair<String, String>>) {
        core.send { for ((k, v) in props) runCatching { mpv.setPropertyString(k, v) } }
    }

    var subtitleDelayMs: Int = 0
        set(v) { field = v; core.send { mpv.setPropertyDouble("sub-delay", v / 1000.0) } }

    /** For the info panel: a property as mpv formats it, or null. */
    fun property(name: String): String? = synchronized(coreLock) {
        if (released) null else runCatching { mpv.getPropertyString(name) }.getOrNull()
    }

    /** How many frames mpv has dropped of the file it plays: told on the main thread, in the order asked; not at all when mpv doesn't know. */
    /** What the video takes now, by mpv's own count, in bits a second. */
    fun videoBitRate(then: (Double) -> Unit) = core.send { property("video-bitrate")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { main.post { then(it) } } }

    fun dropped(then: (Int) -> Unit) = core.send { property(DROPPED)?.toIntOrNull()?.let { main.post { then(it) } } }

    // Surface (SurfaceView in [MpvVideo]).
    override fun surfaceCreated(holder: SurfaceHolder) {
        if (released) return
        val surface = holder.surface
        core.send { mpv.attachSurface(surface); mpv.setOptionString("force-window", "yes") }
        surfaceReady = true
        // It went with the surface before, if there was one.
        if (pending == null || surfaceLost) core.send { mpv.setPropertyString("vo", "gpu") }
        surfaceLost = false
        startPending()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        core.send { mpv.setPropertyString("android-surface-size", "${width}x$height") }
        // Paused, mpv draws nothing new, and the last frame stayed cut or stretched on a turned screen. A picture setting
        // moved by nothing makes it draw again, once the surface has really changed.
        main.removeCallbacks(redraw)
        main.postDelayed(redraw, REDRAW_MS)
    }

    private val redraw = Runnable {
        if (!released && !playWhenReady) core.send {
            mpv.setPropertyDouble("video-pan-x", 0.0001)
            mpv.setPropertyDouble("video-pan-x", 0.0)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        surfaceLost = true
        decoder.forget()
        // Android takes the surface back when this returns.
        core.sendAndWait {
            mpv.setPropertyString("vo", "null")
            mpv.setOptionString("force-window", "no")
            mpv.detachSurface()
        }
    }

    // mpv → state (mpv's thread).
    override fun eventProperty(property: String, value: Double) {
        when (property) {
            "time-pos" -> { positionMs = (value * 1000).toLong(); return }
            "demuxer-cache-duration" -> { cacheMs = (value * 1000).toLong(); return }
        }
        main.post {
            when (property) {
                "duration" -> durationMs = (value * 1000).toLong()
                "speed" -> speed = value.toFloat()
                ASPECT -> frameAspect = value.toFloat()
            }
            invalidateIfAlive()
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        main.post {
            when (property) {
                "paused-for-cache" -> buffering = value
                "seeking" -> seeking = value
                "eof-reached" -> if (value) onEof()
            }
            invalidateIfAlive()
        }
    }

    override fun eventProperty(property: String) {
        // A string property with no value (audio not started, or stopped) arrives here.
        if (property == AUDIO_OUT_FORMAT) { main.post { outputBitstream = null }; return }
        if (property == SUBTITLES) { main.post { subtitles = ""; showSubtitles() }; return }
        if (property == DECODER) { main.post { onDecoder(null) }; return }
        if (property != "track-list") return
        told.changed()
    }

    override fun eventProperty(property: String, value: Long) {}
    override fun eventProperty(property: String, value: String) {
        when (property) {
            AUDIO_OUT_FORMAT -> main.post { outputBitstream = mpvOutputBitstream(value) }
            AUDIO_OUTPUT -> main.post { output = value; mix() }
            CHANNELS -> main.post { channels = value.toIntOrNull(); mix() }
            SUBTITLES -> main.post { subtitles = value; showSubtitles() }
            DECODER -> main.post { onDecoder(value) }
        }
    }

    /** Of the decoded sound, before any filter. */
    private var channels: Int? = null
    private var mixed = false

    /** Mixes surround down before the meter, so that it measures what goes out. */
    private fun mix() {
        val wanted = mpvMixes(channels, output, Playback.device.sound.known?.twoChannels == true)
        if (released || wanted == mixed) return
        mixed = wanted
        core.send { mpv.command(if (wanted) arrayOf("af", "pre", "@stereo:$MPV_STEREO") else arrayOf("af", "remove", "@stereo")) }
    }

    /** What mpv would draw now, drawn or not, as ASS. */
    private var subtitles = ""
    private var drawsSubtitles = false

    /** The lines of a plain text track, for the app to draw (standard B647); mpv draws the other kinds. Compose state. */
    var plainCues by mutableStateOf<List<Cue>>(emptyList())
        private set

    /** The shape of the picture as it is shown. Compose state. */
    val aspect get() = mpvShownAspect(stereo, frameAspect)
    private var frameAspect by mutableStateOf(0f)

    private fun showSubtitles() {
        val track = tracks.firstOrNull { it.type == "sub" && it.selected }
        val plain = track != null && track.codec in MPV_PLAIN_SUBTITLES
        plainCues = if (plain) mpvCues(subtitles) else emptyList()
        val draws = track != null && !plain
        if (draws != drawsSubtitles) { drawsSubtitles = draws; core.send { mpv.setPropertyBoolean("sub-visibility", draws) } }
    }

    /**
     * Whether mpv's audio output is passthrough (`spdif-*`) rather than PCM, from mpv's own `audio-out-params`;
     * null before audio starts. Compose state.
     */
    var outputBitstream by mutableStateOf<Boolean?>(null)
        private set

    /** The video track playing, for the size of its surface. Compose state. */
    var video by mutableStateOf<MpvTrack?>(null)
        private set

    /** The volume boost's effect goes on its audio session, which only AudioTrack is given. Compose state. */
    private var output by mutableStateOf<String?>(null)
    val boostable get() = session > 0 && output != "opensles"

    override fun event(eventId: Int) {
        if (eventId == MPVLib.MpvEvent.MPV_EVENT_START_FILE) {
            told.started()
            if (mpv.getPropertyString("path").let { it != null && MpvStream.idOf(it) == null }) return turnedElsewhere()
        }
        if (eventId == MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED) told.loaded()
        // mpv holds the sound until the first picture is there, or until it knows that none comes.
        val soundOnly = eventId == MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART && mpv.getPropertyString(PIXELS) == null
        main.post {
            when (eventId) {
                // Its tracks were told just before.
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> { loaded = true; ended = false; checkPicture() }
                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> if (!checkPicture(soundOnly && !firstFrame && surfaceReady)) { buffering = false; if (loaded && !firstFrame) { firstFrame = true; newFrame = true } }
            }
            invalidateIfAlive()
        }
    }

    /** What is loaded isn't what it was told, but something that this names: it isn't followed (standard F175). Of mpv's thread. */
    private fun turnedElsewhere() {
        core.send { mpv.command(arrayOf("stop")) }
        main.post { fail(PlaybackException("mpv: a playlist", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)) }
    }

    override fun eventEndFile(reason: Int, error: Int) {
        if (reason != MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) return
        main.post {
            fail(PlaybackException("mpv: ${mpvErrorName(error)}", null, mpvErrorCode(error)))
        }
    }

    /**
     * With keep-open, mpv stops on the last frame. A read that failed (expired link, server error), or an end far from
     * the duration, means the stream broke: a network error, so PlayScreen re-resolves; otherwise it is the end.
     */
    private fun onEof() {
        val d = durationMs
        val broke = MpvStream.entry(streamUri)?.failed == true
        if (broke || (d > 0 && positionMs < d - EARLY_EOF_MS)) {
            endedEarly = !broke
            fail(PlaybackException("mpv: stream ended early", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        } else ended = true
    }

    private fun fail(e: PlaybackException) {
        error = e; playWhenReady = false
        invalidateIfAlive()
    }

    private var newFrame = false

    private fun invalidateIfAlive() { if (!released) invalidateState() }

    override fun getState(): State {
        val item = mediaItem
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            // As far as the on-screen buttons jump, as on ExoPlayer.
            .setSeekBackIncrementMs(SEEK_STEP_MS).setSeekForwardIncrementMs(SEEK_STEP_MS)
            .setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(speed))
            .setTrackSelectionParameters(trackParams)
            .setPlayerError(error)
            .setAudioSessionId(session.coerceAtLeast(C.AUDIO_SESSION_ID_UNSET))
            .setNewlyRenderedFirstFrame(newFrame.also { newFrame = false })
        if (item == null) return builder.setPlaybackState(STATE_IDLE).build()
        val state = when {
            error != null || released || away -> STATE_IDLE
            ended -> STATE_ENDED
            mpvReady(loaded, started = firstFrame, buffering, seeking) -> STATE_READY
            else -> STATE_BUFFERING
        }
        return builder
            .setPlaylist(listOf(
                MediaItemData.Builder("mpv").setMediaItem(item).setTracks(mediaTracks(tracks))
                    .setDurationUs(if (durationMs > 0) durationMs * 1000 else C.TIME_UNSET).setIsSeekable(true).build(),
            ))
            .setPlaybackState(state)
            .setIsLoading(state == STATE_BUFFERING)
            .setContentPositionMs { positionMs }
            .setContentBufferedPositionMs { positionMs + cacheMs }
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        this.playWhenReady = playWhenReady
        if (playWhenReady) requestFocus()
        core.send { mpv.setPropertyBoolean("pause", !playWhenReady) }
        return Futures.immediateVoidFuture()
    }

    /** After an error: load the same URL again where it stopped, paused until it is told to play. */
    override fun handlePrepare(): ListenableFuture<*> {
        lastLink?.let { if (error != null) load(it, positionMs, mediaItem!!, paused = !playWhenReady, stereo = stereo) }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (positionMs == C.TIME_UNSET) return Futures.immediateVoidFuture()
        this.positionMs = positionMs
        ended = false
        if (loaded) core.send { mpv.command(arrayOf("seek", "%.3f".format(java.util.Locale.ROOT, positionMs / 1000.0), "absolute")) }
        else startMs = positionMs
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        speed = playbackParameters.speed
        val value = speed.toDouble()
        core.send { mpv.setPropertyDouble("speed", value) }
        return Futures.immediateVoidFuture()
    }

    /** The controls pick a track with an override on its group (id "mpv:<type>:<id>"), or turn subtitles off. */
    override fun handleSetTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters): ListenableFuture<*> {
        trackParams = trackSelectionParameters
        fun pick(type: Int, prop: String, prefix: String) {
            if (trackSelectionParameters.disabledTrackTypes.contains(type)) { core.send { mpv.setPropertyString(prop, "no") }; return }
            val id = trackSelectionParameters.overrides.values.firstOrNull { it.mediaTrackGroup.id.startsWith(prefix) }
                ?.mediaTrackGroup?.id?.removePrefix(prefix)?.toIntOrNull() ?: return
            core.send { mpv.setPropertyInt(prop, id) }
        }
        pick(C.TRACK_TYPE_AUDIO, "aid", "mpv:audio:")
        pick(C.TRACK_TYPE_TEXT, "sid", "mpv:sub:")
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        core.send { mpv.command(arrayOf("stop")) }
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        if (!released) {
            released = true
            runCatching { context.unregisterReceiver(noisy) }
            Playback.device.unfollow(soundChanged)
            abandonFocus()
            main.removeCallbacksAndMessages(null)
            // First, so a connection still being opened can't hold up destroy, which waits for mpv's threads.
            MpvStream.release(streamUri)
            besideUris.keys.forEach(MpvStream::release)
            // A stuck core is never freed: its thread keeps it, and the decoder it waits for, until the app closes.
            core.close {
                mpv.removeObserver(this)
                synchronized(coreLock) { mpv.destroy() }
            }
        }
        return Futures.immediateVoidFuture()
    }

    private fun readTracks(): List<MpvTrack> {
        val n = mpv.getPropertyInt("track-list/count") ?: return emptyList()
        return (0 until n).mapNotNull { i ->
            fun s(k: String) = mpv.getPropertyString("track-list/$i/$k")
            fun int(k: String) = mpv.getPropertyInt("track-list/$i/$k")
            fun flag(k: String) = mpv.getPropertyBoolean("track-list/$i/$k") == true
            // The picture of an audio file is no video (B906).
            if (flag("albumart")) return@mapNotNull null
            val beside = if (flag("external")) besideUris[s("external-filename")] else null
            MpvTrack(
                id = int("id") ?: return@mapNotNull null, type = s("type") ?: return@mapNotNull null, srcId = int("src-id"),
                beside = beside?.id, lang = if (beside != null) beside.file.language else s("lang"), title = if (beside != null) beside.label else s("title"), codec = s("codec"), profile = s("codec-profile"),
                selected = flag("selected"), forced = beside?.file?.forced ?: flag("forced"), default = flag("default"),
                commentary = flag("commentary") || flag("visual-impaired"), hearing = beside?.file?.hearing ?: flag("hearing-impaired"),
                channels = int("demux-channel-count"), sampleRate = int("demux-samplerate"),
                width = int("demux-w"), height = int("demux-h"), fps = mpv.getPropertyDouble("track-list/$i/demux-fps"),
            )
        }
    }

    private fun logTracks(list: List<MpvTrack>) = list.forEach {
        Log.i("replayer.tracks", "mpv ${if (it.selected) "*" else " "} ${it.type} ${it.codec} ${it.profile ?: ""} " +
            "${it.width ?: 0}x${it.height ?: 0} ${it.channels ?: 0}ch ${it.sampleRate ?: 0}Hz lang=${it.lang}" +
            if (BuildConfig.DEBUG) " title=${it.title}" else "")
    }

    companion object {
        private const val EARLY_EOF_MS = 30_000L
        private const val CORE_CHECK_MS = 4_000L
        private const val REDRAW_MS = 300L

        private const val AUDIO_OUT_FORMAT = "audio-out-params/format"
        private const val AUDIO_OUTPUT = "current-ao"
        private const val CHANNELS = "audio-params/channel-count"
        private const val DECODER = "hwdec-current"
        private const val SUBTITLES = "sub-text/ass-full"
        /** Known once a picture was decoded. */
        private const val PIXELS = "video-params/pixelformat"
        private const val ASPECT = "video-params/aspect"
        internal const val DROPPED = "frame-drop-count"
        /** Measures the decoded sound for the info panel (standard B678): the peak since the last whole second, ten times in each. */
        private const val METER = "@meter:lavfi=[asetnsamples=n=4800:p=0,astats=metadata=1:reset=10:measure_perchannel=none:measure_overall=Peak_level]"
        internal const val LEVEL = "af-metadata/meter/lavfi.astats.Overall.Peak_level"

        private val OBSERVED = listOf(
            "time-pos" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE,
            "duration" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE,
            "demuxer-cache-duration" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE,
            "speed" to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE,
            "paused-for-cache" to MPVLib.MpvFormat.MPV_FORMAT_FLAG,
            "seeking" to MPVLib.MpvFormat.MPV_FORMAT_FLAG,
            "eof-reached" to MPVLib.MpvFormat.MPV_FORMAT_FLAG,
            "track-list" to MPVLib.MpvFormat.MPV_FORMAT_NONE,
            AUDIO_OUT_FORMAT to MPVLib.MpvFormat.MPV_FORMAT_STRING,
            AUDIO_OUTPUT to MPVLib.MpvFormat.MPV_FORMAT_STRING,
            CHANNELS to MPVLib.MpvFormat.MPV_FORMAT_STRING,
            DECODER to MPVLib.MpvFormat.MPV_FORMAT_STRING,
            SUBTITLES to MPVLib.MpvFormat.MPV_FORMAT_STRING,
            ASPECT to MPVLib.MpvFormat.MPV_FORMAT_DOUBLE,
        )

        private val COMMANDS = Player.Commands.Builder().addAll(
            COMMAND_PLAY_PAUSE, COMMAND_PREPARE, COMMAND_STOP, COMMAND_RELEASE, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            COMMAND_SET_SPEED_AND_PITCH, COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE, COMMAND_GET_TRACKS,
            COMMAND_SET_TRACK_SELECTION_PARAMETERS, COMMAND_GET_METADATA,
            // MediaSession "skip back/forward" (Assistant, system controls); SimpleBasePlayer turns them into handleSeek.
            COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD,
        ).build()

        /** mpv's tracks as Media3 [Tracks]: one group per track, every one playable (mpv decodes them all). */
        fun mediaTracks(list: List<MpvTrack>): Tracks = Tracks(list.mapNotNull { t ->
            val type = when (t.type) { "video" -> C.TRACK_TYPE_VIDEO; "audio" -> C.TRACK_TYPE_AUDIO; "sub" -> C.TRACK_TYPE_TEXT; else -> return@mapNotNull null }
            val format = Format.Builder()
                // The container's id (MKV TrackNumber), as ExoPlayer's: a pick saved on one engine is found on the other.
                .setId(t.beside ?: t.srcId?.toString() ?: "mpv${t.id}")
                .setSampleMimeType(mpvCodecMime(t.type, t.codec, t.profile))
                .setCodecs(t.profile.takeIf { t.type == "audio" })
                .setLanguage(t.lang).setLabel(t.title)
                .setChannelCount(t.channels ?: Format.NO_VALUE).setSampleRate(t.sampleRate ?: Format.NO_VALUE)
                .setWidth(t.width ?: Format.NO_VALUE).setHeight(t.height ?: Format.NO_VALUE)
                .setFrameRate(t.fps?.toFloat() ?: Format.NO_VALUE.toFloat())
                .setSelectionFlags((if (t.forced) C.SELECTION_FLAG_FORCED else 0) or (if (t.default) C.SELECTION_FLAG_DEFAULT else 0))
                .setRoleFlags((if (t.commentary) C.ROLE_FLAG_COMMENTARY else 0) or (if (t.hearing) C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND else 0))
                .build()
            Tracks.Group(TrackGroup("mpv:${t.type}:${t.id}", format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(t.selected))
        })

        /** Android's system CAs as one PEM file, for mpv's TLS (mbedTLS can't read Android's store). User CAs are left out. */
        private fun writeSystemCas(context: Context): File {
            val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            val pem = StringBuilder()
            val encoder = Base64.getMimeEncoder(64, "\n".toByteArray())
            for (alias in store.aliases()) {
                if (!alias.startsWith("system:")) continue
                val cert = store.getCertificate(alias) as? X509Certificate ?: continue
                pem.append("-----BEGIN CERTIFICATE-----\n").append(encoder.encodeToString(cert.encoded)).append("\n-----END CERTIFICATE-----\n")
            }
            return File(context.noBackupFilesDir, "mpv-cacert.pem").apply { writeText(pem.toString()) }
        }

        /**
         * A folder of links to a few system fonts, given to libass: loading /system/fonts whole would read hundreds of
         * MB. Returns the folder; [MpvFonts] picks the files and names their families.
         */
        private fun prepareFonts(context: Context): File {
            val dir = File(context.noBackupFilesDir, "mpv-fonts")
            dir.deleteRecursively(); dir.mkdirs()
            val available = if (android.os.Build.VERSION.SDK_INT >= 29) {
                runCatching { android.graphics.fonts.SystemFonts.getAvailableFonts().mapNotNull { it.file } }.getOrDefault(emptyList())
            } else File("/system/fonts").listFiles().orEmpty().toList()
            for (file in MpvFonts.pick(available.map { it.name }).mapNotNull { n -> available.firstOrNull { it.name == n } }) {
                runCatching { android.system.Os.symlink(file.path, File(dir, file.name).path) }
            }
            return dir
        }
    }
}
