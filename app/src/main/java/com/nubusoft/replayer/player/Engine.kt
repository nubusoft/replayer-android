// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.SubtitleStyle
import com.nubusoft.replayer.nebula.ResolvedLink
import io.github.peerless2012.ass.media.widget.AssSubtitleView

/** Which library plays: ExoPlayer (Media3, the default) or MPV (libmpv). A setting; see docs/ui.md, Player. */
enum class EngineKind { EXO, MPV }

@get:androidx.annotation.ChecksSdkIntAtLeast(api = 26)
val mpvAvailable: Boolean get() = android.os.Build.VERSION.SDK_INT >= 26

/**
 * Startup failover: when [current] fails before ever getting ready, try the other engine once, at the same position.
 * Not for link failures (expired or dead links fail on either engine: those are re-resolved or shown), and not
 * after a fallback already happened or after playback had started.
 */
fun fallbackEngine(current: EngineKind, everReady: Boolean, alreadyFellBack: Boolean, linkFailure: Boolean): EngineKind? =
    if (everReady || alreadyFellBack || linkFailure) null else if (current == EngineKind.EXO) EngineKind.MPV else EngineKind.EXO

/** Whether MPV may try in software what the hardware can't decode. 4K is too much for the CPUs in these devices: it hangs. */
fun softwareDecodable(width: Int, height: Int): Boolean = maxOf(width, height) <= 1920

/**
 * What PlayScreen needs from an engine beyond Media3's [Player], which both expose (controls, next-episode card and a
 * future MediaSession only see [player]): loading a link, telling failures apart, the video view and the info panel.
 */
internal interface PlaybackEngine {
    val kind: EngineKind
    val player: Player
    /** What this playback downloads, for the info panel. */
    val traffic: Traffic
    /** How long this playback took to start, and its stops to load, for the info panel. */
    val stops: LoadingStops
    /** Plays [link] from [positionMs], replacing what was playing. */
    fun load(link: ResolvedLink, positionMs: Long)
    /** Expired or broken link: worth asking the resolver for a fresh one. */
    fun isLinkFailure(e: PlaybackException): Boolean
    /** The file isn't the one that was kept: worth opening it once more, without those parts. */
    fun isOtherFile(e: PlaybackException): Boolean = false
    /** Whether playing got to where the file stops though its header promises more: true, false, or null when this engine can't tell why. */
    fun cutShort(e: PlaybackException): Boolean?
    /** A hardware decoder held by another process: worth one retry. */
    fun isDecoderInitFailure(e: PlaybackException): Boolean
    /** A decoder that was working went: another app took it, or the device's codec service died. Worth making it again. */
    fun isDecoderLost(e: PlaybackException): Boolean = false
    /** The app goes to the back: what the device has few of, its decoders, is freed. The place, the tracks and the pause stay. */
    fun letGo() {}
    /** The app is back: whether it has to load again what [letGo] freed. */
    fun takeBack(): Boolean = false
    var subtitleDelayMs: Int
    /** How the file keeps two eyes, to show one of them (standard B328); null: nothing is cut. The player sets it, and again when the header says. */
    var stereo: Stereo?
    /** Whether the volume boost can act on this engine at all (it still can't on a bitstreamed track). */
    val boostable: Boolean
    /** The volume boost as a factor, for sound that the app encodes itself. */
    fun setBoost(gain: Float) {}
    /** Whether it encodes the sound now. Compose state. */
    val converts: Boolean get() = false
    /** Whether [setAudioDecoding] changes anything: mpv decodes everything itself. */
    val choosesDecoder: Boolean get() = false
    fun setAudioDecoding(mode: AudioDecoding) {}
    /** The audio output's configuration: true when bitstreaming, false for PCM, null before it is known. Compose state. */
    val outputBitstream: Boolean?
    /** Whether [f] would go out untouched (bitstream) on this device. */
    fun bitstreams(f: Format): Boolean
    /** A line under an audio track in the menu. */
    fun audioNote(ctx: Context, f: Format, supported: Boolean, selected: Boolean): String
    @Composable fun Video(fit: VideoFit, controlsVisible: Boolean, style: SubtitleStyle, modifier: Modifier)
    /** Once a second while the film is open, for what the info panel tells of a while: it may not be open yet. */
    fun sample()
    /** The info panel. */
    @Composable fun Info(about: InfoAbout, state: InfoState, modifier: Modifier)
    fun release()
}

/** How a track goes out, or that it can't play here (standard B628). */
internal fun outputNote(ctx: Context, supported: Boolean, bitstream: Boolean): String =
    ctx.getString(if (!supported) R.string.track_unsupported else if (bitstream) R.string.audio_out_bitstream else R.string.audio_out_pcm)

/** The playing item: catalog key and session metadata (title, artwork; never the file URL, see PlayerSession.kt). */
internal fun mediaItem(link: ResolvedLink, req: PlayRequest): MediaItem =
    MediaItem.Builder().setUri(link.url).setMediaId(req.key).setMediaMetadata(sessionMetadata(sessionInfo(req))).build()

/** ExoPlayer with the parallel-range data source, Replayer's renderers (audio route, DTS, subtitle delay) and PlayerView. */
@OptIn(UnstableApi::class)
internal class ExoEngine(
    context: Context, private val req: PlayRequest, assFileStyle: Boolean, dolbyVisionConvert: Boolean,
    /** [DisplayRate] sets the screen's rate, so Media3 must not ask for one of its own (Surface.setFrameRate). */
    screenRateMatched: Boolean,
    bufferBytes: Int?, openedAt: Long,
) : PlaybackEngine {
    override val kind = EngineKind.EXO
    // SSA/ASS keep the file's styling through libass unless the user asked for their own style (read once per player).
    private val styled = if (assFileStyle) StyledSubtitles.createOrNull() else null
    private val renderers = ReplayerRenderersFactory(context, styled)
    private val facts = PlaybackFacts()
    override val traffic = Traffic()
    private val picture = PictureRate()
    override val stops = LoadingStops(openedAt)
    private val http = videoHttp(parallel = true, traffic)

    /**
     * MKV/MP4 extraction: libass's MKV support when styled ASS is on, wrapped by what makes Dolby Vision profile 7
     * playable where the hardware doesn't take it: 8.1 if the setting allows it, else its HDR10 base (docs/dolby-vision.md). ExoPlayer only: MPV
     * demuxes with FFmpeg and gets neither.
     */
    @Volatile private var cut = false
    private val extractors: androidx.media3.extractor.ExtractorsFactory = run {
        val base = styled?.extractors() ?: plainExtractors()
        val device = Playback.device.dolbyVision
        android.util.Log.i("replayer.dv", "$device")
        DolbyVisionExtractorsFactory({ base.createExtractors().readWhole { cut = true } }, Dovi.converter, onTrack = { facts.dolbyVision = it }, onSample = picture::read) { codecs ->
            dolbyVisionDecision(codecs, device, dolbyVisionConvert, Dovi.converter != null)
        }
    }

    /** Lets the decoder be chosen again while playing. */
    private class Selector(context: Context) : androidx.media3.exoplayer.trackselection.DefaultTrackSelector(context) {
        fun chooseAgain() = invalidate(null)
    }
    // No tunneling (brief freezes on a TV box). Never pick a track the device can't play (it
    // would stall): with none playable for a type, that type stays off.
    private val selector = Selector(context).apply {
        setParameters(buildUponParameters().setExceedRendererCapabilitiesIfNecessary(false))
    }

    override val player: ExoPlayer = run {
        // As any video app: take audio focus (pauses for a call, other media stops), and pause when headphones are
        // unplugged instead of carrying on through the speaker.
        val attributes = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
        ExoPlayer.Builder(context, renderers).setTrackSelector(selector)
            .apply {
                if (bufferBytes != null) setLoadControl(
                    androidx.media3.exoplayer.DefaultLoadControl.Builder()
                        .setTargetBufferBytes(bufferBytes).build(),
                )
            }
            .setVideoChangeFrameRateStrategy(if (screenRateMatched) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .setAudioAttributes(attributes, true).setHandleAudioBecomingNoisy(true)
            // Session "skip back/forward" (Assistant, system controls) jumps as far as the on-screen buttons.
            .setSeekBackIncrementMs(SEEK_STEP_MS).setSeekForwardIncrementMs(SEEK_STEP_MS).build()
            .apply { styled?.bind(this); addAnalyticsListener(facts); addListener(stops) }
    }

    private val main = android.os.Handler(player.applicationLooper)
    private val lost = LostFrames({ ms, then -> main.postDelayed(then, ms) }) { then -> player.videoDecoderCounters?.let { it.ensureUpdated(); then(it.droppedBufferCount) } }
        .also(player::addListener)

    init {
        renderers.record.newPlayback()
        renderers.onSound = { heard, atUs -> main.post { onSound(heard, atUs) } }
    }

    /** Learns which device decoders work; one that has only ever given silence is dropped for FFmpeg ([DecoderRecord]). */
    private fun onSound(heard: Boolean, atUs: Long) {
        val name = facts.audio ?: return
        val mime = player.audioFormat?.sampleMimeType ?: return
        if (inAppDecoder(name)) { if (heard) renderers.record.heardInApp(mime, atUs); return }
        if (heard) { renderers.record.heard(name, mime); return }
        if (renderers.decoding != AudioDecoding.AUTO || !androidx.media3.decoder.ffmpeg.FfmpegLibrary.supportsFormat(mime)) return
        if (!renderers.record.silence(name, mime)) return
        android.util.Log.w("replayer.audio", "$name gives only silence for $mime: decoding in the app")
        selector.chooseAgain()
    }

    override val choosesDecoder = true
    override fun setAudioDecoding(mode: AudioDecoding) {
        if (renderers.decoding == mode) return
        renderers.decoding = mode
        selector.chooseAgain()
    }

    override fun load(link: ResolvedLink, positionMs: Long) {
        val source = videoSource(link, http)
        cut = false
        val item = mediaItem(link, req)
        player.setMediaSource(
            if (link.beside.isEmpty()) ProgressiveMediaSource.Factory(source, extractors).createMediaSource(item)
            else DefaultMediaSourceFactory({ BesideDataSource(source, link.beside) }, extractors)
                .setSubtitleParserFactory(styled?.subtitles ?: CleanSubripFactory(DefaultSubtitleParserFactory())).createMediaSource(item.with(link.beside)),
        )
        if (positionMs > 0) player.seekTo(positionMs)
        player.prepare()
        player.play()
    }

    override fun isLinkFailure(e: PlaybackException) = e.isDeadLink()
    override fun isOtherFile(e: PlaybackException) = e.isOtherFile()
    override fun cutShort(e: PlaybackException) = cut && (e.isOtherFile() || generateSequence<Throwable>(e) { it.cause }.any { it is java.io.EOFException })

    override fun isDecoderInitFailure(e: PlaybackException) = e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
    override fun isDecoderLost(e: PlaybackException) =
        e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED || e.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED

    // Kept through another app's film, a TV box's H.264 decoder took its whole codec service down at the next seek.
    private var letGo = false
    override fun letGo() {
        if (player.playbackState != Player.STATE_BUFFERING && player.playbackState != Player.STATE_READY) return
        letGo = true
        player.stop()
    }
    override fun takeBack(): Boolean {
        if (!letGo) return false
        letGo = false
        stops.viewerAsked()
        player.prepare()
        return true
    }

    override var subtitleDelayMs: Int
        get() = renderers.subtitleDelayMs
        set(v) { renderers.subtitleDelayMs = v }

    override var stereo: Stereo? by mutableStateOf(null)

    override val boostable = true
    override fun setBoost(gain: Float) { renderers.boost = gain }
    override val converts: Boolean get() = renderers.route.value?.converted != null
    override val outputBitstream: Boolean? get() = renderers.route.value?.bitstream

    override fun bitstreams(f: Format) = renderers.decoding != AudioDecoding.SOFTWARE && Playback.device.sound.get().untouched(f) != null

    override fun audioNote(ctx: Context, f: Format, supported: Boolean, selected: Boolean): String {
        // The output itself says how the one playing goes out.
        val route = if (selected) renderers.route.value else null
        return outputNote(ctx, supported, route?.bitstream ?: bitstreams(f))
    }

    @Composable
    override fun Video(fit: VideoFit, controlsVisible: Boolean, style: SubtitleStyle, modifier: Modifier) {
        AndroidView(
            factory = {
                EyeView(it).apply {
                    this.player = this@ExoEngine.player
                    useController = false
                    isFocusable = false
                    descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    subtitleView?.let { styled?.attach(it) }
                    // The scale depends on the laid-out sizes, which change with the video size and rotation.
                    findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame)
                        ?.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.post { applyFit(this, currentFit) } }
                }
            },
            update = { view ->
                currentFit = fit
                view.stereo = stereo
                applyFit(view, fit)
                view.subtitleView?.follow(style, controlsVisible)
                styled?.setSizePercent(style.size)
            },
            modifier = modifier,
        )
    }

    /** The mode last applied, for re-applying it after a layout change. */
    private var currentFit = VideoFit.FIT

    @Composable
    override fun Info(about: InfoAbout, state: InfoState, modifier: Modifier) = InfoPanel(player, renderers, facts, picture, traffic, stops, lost, about, state, modifier)

    override fun sample() = picture.showing(player.currentPosition)

    override fun release() = player.release()
}

/** How plain subtitles are drawn (standard B655), on both engines. */
@OptIn(UnstableApi::class)
private fun SubtitleView.follow(style: SubtitleStyle, controlsVisible: Boolean) {
    setBottomPaddingFraction(if (controlsVisible) SUBTITLE_BOTTOM_FRACTION_CONTROLS else SUBTITLE_BOTTOM_FRACTION)
    setFractionalTextSize(style.fraction)
    setStyle(style.toCaptionStyle())
}

/** How many real pixels of the screen one of the app's covers, across: 2 on a 4K TV with a 1080p interface, 1 on phones. */
private fun screenPixelsPerPixel(view: android.view.View): Float {
    val display = view.display ?: return 1f
    val app = android.graphics.Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }
    // The mode is in the panel's own orientation: long side against long side.
    val real = maxOf(display.mode.physicalWidth, display.mode.physicalHeight)
    return real.toFloat() / maxOf(app.x, app.y).coerceAtLeast(1)
}

/**
 * TVs lay the app out at 1080p on a 4K screen. MediaCodec draws at the video's size whatever the view's; mpv draws at the
 * surface's, so a 4K video lost its detail. A smaller one keeps the view's size: mpv enlarging it to 4K itself showed
 * 8 frames a second on a TV box, and the screen's hardware does it for free.
 */
private fun sizeSurface(view: SurfaceView, video: MpvTrack?) {
    val scale = screenPixelsPerPixel(view)
    if (scale > 1f && view.width > 0 && ((video?.width ?: 0) > view.width || (video?.height ?: 0) > view.height)) {
        view.holder.setFixedSize((view.width * scale).toInt(), (view.height * scale).toInt())
    } else view.holder.setSizeFromLayout()
}

/** mpv's picture, and over it the app's own plain subtitles: in the box of the whole picture whatever the [VideoFit], as in [applyFit]. */
@OptIn(UnstableApi::class)
private class MpvView(context: Context) : android.widget.FrameLayout(context) {
    val surface = SurfaceView(context)
    val subtitles = SubtitleView(context)
    val picture = AspectRatioFrameLayout(context)

    init {
        addView(surface)
        picture.addView(subtitles)
        addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, android.view.Gravity.CENTER))
    }
}

/** libmpv ([MpvPlayer]) on a SurfaceView. mpv reads through the same parallel-range data source ([MpvStream]). */
@OptIn(UnstableApi::class)
@androidx.annotation.RequiresApi(26)
internal class MpvEngine(context: Context, private val req: PlayRequest, private val assFileStyle: Boolean, bufferBytes: Int?, openedAt: Long) : PlaybackEngine {
    override val kind = EngineKind.MPV
    override val stops = LoadingStops(openedAt)
    override val player = MpvPlayer(context, bufferBytes).apply { addListener(stops) }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val lost = LostFrames({ ms, then -> main.postDelayed(then, ms) }, player::dropped).also(player::addListener)
    override val traffic get() = player.traffic

    override fun load(link: ResolvedLink, positionMs: Long) =
        player.load(link, positionMs, mediaItem(link, req), stereo = null) // STEREO HOOK (B328): the file's [Stereo] goes here.

    override fun cutShort(e: PlaybackException) = if (player.endedEarly) null else false

    // MpvPlayer reports every failure to open or read the stream as a network error, so a fresh link is resolved.
    override fun isLinkFailure(e: PlaybackException) = e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
    override fun isDecoderInitFailure(e: PlaybackException) = e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
    override fun isDecoderLost(e: PlaybackException) = e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
    override fun letGo() = player.letGo()
    override fun takeBack() = player.takeBack().also { if (it) stops.viewerAsked() }

    override var subtitleDelayMs: Int
        get() = player.subtitleDelayMs
        set(v) { player.subtitleDelayMs = v }

    override var stereo: Stereo? by mutableStateOf(null)

    override val boostable get() = player.boostable
    override val outputBitstream: Boolean? get() = player.outputBitstream

    override fun bitstreams(f: Format) = false // mpv decodes everything

    override fun audioNote(ctx: Context, f: Format, supported: Boolean, selected: Boolean) = outputNote(ctx, supported, bitstreams(f))

    private var applied: List<Pair<String, String>>? = null

    @Composable
    override fun Video(fit: VideoFit, controlsVisible: Boolean, style: SubtitleStyle, modifier: Modifier) {
        AndroidView(
            factory = { MpvView(it).apply { surface.holder.addCallback(player) } },
            update = { view ->
                sizeSurface(view.surface, player.video)
                view.picture.setAspectRatio(player.aspect)
                view.subtitles.follow(style, controlsVisible)
                view.subtitles.setCues(player.plainCues)
                // This also runs at every subtitle.
                val properties = mpvFitProperties(fit) + mpvSubtitleProperties(style, controlsVisible, player.fontFamily(style.font), assFileStyle)
                if (properties != applied) { applied = properties; player.setProperties(properties) }
            },
            modifier = modifier,
        )
    }

    @Composable
    override fun Info(about: InfoAbout, state: InfoState, modifier: Modifier) = MpvInfoPanel(player, picture, stops, lost, about, state, modifier)

    private val picture = PictureRate()
    override fun sample() { if (player.isPlaying) player.videoBitRate(picture::second) }

    override fun release() = player.release()
}

/**
 * Media3's ZOOM resize mode makes its content frame larger than the screen, and the subtitles live inside that frame,
 * so they were cut off. The frame stays on FIT; the mode becomes a scale of the frame and the subtitles get the
 * inverse scale, which keeps them in the fitted box, on screen and undistorted.
 */
@OptIn(UnstableApi::class)
private fun applyFit(view: PlayerView, fit: VideoFit) {
    val frame = view.findViewById<androidx.media3.ui.AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return
    frame.resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
    val (sx, sy) = videoScale(fit, frame.width, frame.height, view.width, view.height)
    frame.scaleX = sx
    frame.scaleY = sy
    view.subtitleView?.apply {
        scaleX = 1f / sx
        scaleY = 1f / sy
        // libass's overlay draws in video coordinates (signs, positioned lines): it must scale with the picture, so
        // it cancels its parent's inverse scale. All of these share the same centre, so the pivots line up.
        for (i in 0 until childCount) getChildAt(i).takeIf { it is AssSubtitleView }?.apply { scaleX = sx; scaleY = sy }
    }
}
