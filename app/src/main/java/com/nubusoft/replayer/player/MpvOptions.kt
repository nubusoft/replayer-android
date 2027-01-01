// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import com.nubusoft.replayer.data.SubtitleStyle
import kotlin.math.roundToInt

/*
 * Pure mappings from Replayer's settings and mpv's property values, kept apart from libmpv so they are unit-tested.
 * mpv sizes subtitles in "scaled pixels": the window is 720 of them tall whatever its real size.
 */

private const val MPV_SCALED_HEIGHT = 720f

/** Bottom margin of plain-text subtitles, as `SubtitleView.setBottomPaddingFraction` uses in the ExoPlayer path. */
const val SUBTITLE_BOTTOM_FRACTION = 0.08f
const val SUBTITLE_BOTTOM_FRACTION_CONTROLS = 0.3f

/** `#AARRGGBB`, the colour format mpv's options take. */
fun mpvColour(argb: Int): String = "#%08X".format(argb)

/**
 * The user's [SubtitleStyle] as mpv properties, for the subtitles that mpv draws; those of [MPV_PLAIN_SUBTITLES] the app draws
 * itself, as on ExoPlayer. [controlsVisible] raises SSA/ASS in the user's style above the controls.
 *
 * The rule (docs/ui.md, Player → Subtitle style): SSA/ASS keep the file's own fonts, colours, positions and effects, and only the size
 * applies to them (`sub-ass-override=scale` scales them by `sub-scale`). Bitmap subtitles (PGS, VobSub) are
 * pictures: only their position and size can change, and mpv leaves those to the file.
 */
fun mpvSubtitleProperties(style: SubtitleStyle, controlsVisible: Boolean, fontFamily: String, assFileStyle: Boolean = true): List<Pair<String, String>> {
    val bottom = if (controlsVisible) SUBTITLE_BOTTOM_FRACTION_CONTROLS else SUBTITLE_BOTTOM_FRACTION
    return listOf(
        // Same text height as ExoPlayer's SubtitleView at 100 % (a fraction of the picture height); the user's size is
        // sub-scale, which also scales SSA/ASS under sub-ass-override=scale.
        "sub-font-size" to (MPV_SCALED_HEIGHT * SubtitleStyle.DEFAULT_FRACTION).roundToInt().toString(),
        "sub-scale" to "%.2f".format(java.util.Locale.ROOT, style.size / 100f),
        "sub-font" to fontFamily,
        "sub-color" to mpvColour(style.textArgb),
        // A box behind each line, no outline or shadow: what CaptionStyleCompat(EDGE_TYPE_NONE, box colour) draws.
        "sub-border-style" to "background-box",
        "sub-back-color" to mpvColour(style.backgroundArgb),
        "sub-outline-size" to "0",
        "sub-shadow-offset" to "0",
        "sub-align-y" to "bottom",
        "sub-margin-y" to (MPV_SCALED_HEIGHT * bottom).roundToInt().toString(),
        // UserPrefs.assFileStyle, the same rule as on ExoPlayer: the file's styles (scaled), or the user's style forced.
        "sub-ass-override" to if (assFileStyle) "scale" else "force",
    )
}

/**
 * [VideoFit] as mpv properties (one mode list for both engines). mpv has no laid-out frame to scale, so Cinema is a
 * fixed zoom of the fitted picture: ×[MPV_CINEMA_SCALE] (2.39 / (16/9)), which on a 16:9 screen crops the bars of a
 * scope film baked into a 16:9 file and fills the screen with a real 2.39:1 file, exactly as ExoPlayer does there.
 * On wider phone screens it is close, not identical, to ExoPlayer's [videoScale].
 */
fun mpvFitProperties(fit: VideoFit): List<Pair<String, String>> = when (fit) {
    VideoFit.FIT -> listOf("keepaspect" to "yes", "panscan" to "0.0", "video-zoom" to "0")
    VideoFit.ZOOM -> listOf("keepaspect" to "yes", "panscan" to "1.0", "video-zoom" to "0")
    VideoFit.CINEMA -> listOf("keepaspect" to "yes", "panscan" to "0.0",
        "video-zoom" to "%.4f".format(java.util.Locale.ROOT, kotlin.math.log2(MPV_CINEMA_SCALE)))
    VideoFit.STRETCH -> listOf("keepaspect" to "no", "panscan" to "0.0", "video-zoom" to "0")
}

/** Cinema on mpv: a 2.39:1 film inside a 16:9 picture, enlarged to fill a 16:9 screen. */
const val MPV_CINEMA_SCALE = CINEMA_ASPECT / (16f / 9f)

/**
 * One eye of a 3D file (standard B328) as mpv properties; the whole picture for null. `video-crop` and the aspect are applied where mpv
 * draws, so the decoder stays the one any file gets. mpv's aspect is of the whole frame, before the crop. Until the frame's size is known
 * ([width] and [height]) only the cut is made, which needs no size.
 */
internal fun mpvStereoProperties(stereo: Stereo?, width: Int?, height: Int?): List<Pair<String, String>> {
    if (stereo == null) return listOf("video-crop" to "", "video-aspect-override" to "no")
    val sized = width != null && height != null && width > 0 && height > 0
    val cut = if (sized) stereo.cut(width!!, height!!) else stereo.cut(1, 1)
    val w = cut.right - cut.left
    val h = cut.bottom - cut.top
    // An offset in % is of the room the cut leaves, as in CSS: 100% is the far half.
    fun offset(start: Float, size: Float) = if (size < 1f) (start / (1f - size) * 100).roundToInt() else 0
    return listOf(
        "video-crop" to "${(w * 100).roundToInt()}%x${(h * 100).roundToInt()}%+${offset(cut.left, w)}%+${offset(cut.top, h)}%",
        "video-aspect-override" to if (sized) "%.6f".format(java.util.Locale.ROOT, cut.aspect * h / w) else "no",
    )
}

/** The shape of what is shown, from that of the [frame] as `video-params` tells it: before the cut. */
internal fun mpvShownAspect(stereo: Stereo?, frame: Float): Float =
    stereo?.cut(1, 1)?.let { frame * (it.right - it.left) / (it.bottom - it.top) } ?: frame

/** mpv codec name → the Media3 mime type the controls and info panel already know. */
fun mpvCodecMime(type: String, codec: String?, profile: String? = null): String? = when (type) {
    "audio" -> when (codec) {
        "ac3" -> "audio/ac3"
        "eac3" -> if (profile != null && profile.contains("Atmos")) "audio/eac3-joc" else "audio/eac3"
        "truehd", "mlp" -> "audio/true-hd"
        "dts" -> if (profile != null && profile.contains("HD")) "audio/vnd.dts.hd" else "audio/vnd.dts"
        "aac" -> "audio/mp4a-latm"
        "opus" -> "audio/opus"
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "mp2" -> "audio/mpeg-L2"
        "vorbis" -> "audio/vorbis"
        null -> null
        else -> "audio/x-$codec"
    }
    "video" -> when (codec) {
        "hevc" -> "video/hevc"
        "h264" -> "video/avc"
        "av1" -> "video/av01"
        "vp9" -> "video/x-vnd.on2.vp9"
        "mpeg2video" -> "video/mpeg2"
        null -> null
        else -> "video/x-$codec"
    }
    "sub" -> when (codec) {
        "subrip" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        "webvtt" -> "text/vtt"
        "mov_text" -> "application/x-quicktime-tx3g"
        "hdmv_pgs_subtitle" -> "application/pgs"
        "dvd_subtitle" -> "application/vobsub"
        "dvb_subtitle" -> "application/dvbsubs"
        null -> null
        else -> "text/x-$codec"
    }
    else -> null
}

/** One entry of mpv's `track-list`. [srcId]: the container's own id (MKV TrackNumber), as ExoPlayer's Format.id. */
data class MpvTrack(
    val id: Int,
    val type: String,
    val srcId: Int?,
    val lang: String?,
    val title: String?,
    val codec: String?,
    val profile: String?,
    val selected: Boolean,
    val forced: Boolean,
    val default: Boolean,
    val channels: Int?,
    val sampleRate: Int?,
    val width: Int?,
    val height: Int?,
    val fps: Double?,
    /** A commentary, or a described picture. */
    val commentary: Boolean = false,
    /** For the hard of hearing. */
    val hearing: Boolean = false,
    /** Of a file beside the video ([BesideSubtitle.id]), in place of [srcId]. */
    val beside: String? = null,
)

/** mpv's error codes worth telling apart; mpv_error_string values. */
fun mpvErrorName(code: Int): String = when (code) {
    -13 -> "loading failed"
    -14 -> "audio output init failed"
    -15 -> "video output init failed"
    -16 -> "nothing to play"
    -17 -> "unrecognized file format"
    -18 -> "not supported"
    else -> "error $code"
}

/**
 * As ExoPlayer would name it, for PlayScreen: not opening the stream (expired link, HTTP error, unreachable) asks for another link, and an
 * output or a decoder that doesn't start is tried again (standard B610). mpv says "nothing to play" when none of its decoders did.
 */
fun mpvErrorCode(code: Int): Int = when (code) {
    -13 -> androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
    -14, -15, -16 -> androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
    else -> androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED
}

/** What `loadfile` takes to start with [tracks]' selection again: mpv numbers a file's tracks the same way each time. */
fun mpvTrackOptions(tracks: List<MpvTrack>): String {
    fun chosen(type: String) = tracks.firstOrNull { it.type == type && it.selected }?.id
    return (chosen("audio")?.let { ",aid=$it" } ?: "") + ",sid=${chosen("sub") ?: "no"}"
}

/** Follows mpv's `hwdec-current`, which goes to `no` when the device's decoder stops working in the middle of a film. */
internal class MpvDecoder {
    private var hardware = false

    /** Whether the device's decoder was lost just now. [showing]: there was a picture; before it, mpv is still choosing. */
    fun lost(now: String?, showing: Boolean): Boolean {
        val lost = hardware && showing && now == "no"
        hardware = now != null && now != "no"
        return lost
    }

    fun forget() { hardware = false }
}

/**
 * When the tracks are read from mpv, and told. mpv says that its list changed as soon as it has found them, before it selects any, and doesn't say
 * it again after selecting: that list can look like a film whose picture was dropped. What it chose is only known once the file is loaded, so they
 * are always read again then. Of mpv's thread, which gives its events in order.
 */
internal class MpvTrackList(private val beside: () -> Boolean, private val read: () -> List<MpvTrack>, private val tell: (List<MpvTrack>) -> Unit) {
    private var loaded = false

    fun started() { loaded = false }

    /** Those beside the video come after its own, and what plays first is chosen once, among all: they are told together. */
    fun changed() { if (loaded || !beside()) tell(read()) }

    fun loaded() { loaded = true; tell(read()) }
}

/**
 * Whether mpv plays on without the film's picture (standard B609). It deselects a video whose decoder or output can't start and goes on with
 * the sound; nothing here ever deselects one. [soundOnly]: playback began, and no picture had been decoded.
 * [tracks] has no picture of an audio file, so one of those is never taken for a film.
 */
internal fun mpvLostPicture(tracks: List<MpvTrack>, loaded: Boolean, soundOnly: Boolean = false): Boolean {
    val videos = tracks.filter { it.type == "video" }
    return loaded && videos.isNotEmpty() && (soundOnly || videos.none { it.selected })
}

/**
 * Whether mpv is ready to play. Until it has [started] it isn't, though it says that it doesn't wait for its cache: taken as ready there, a
 * decoder that then gives nothing would be a playback that stopped, and the other engine wouldn't take over.
 */
internal fun mpvReady(loaded: Boolean, started: Boolean, buffering: Boolean, seeking: Boolean): Boolean = loaded && started && !buffering && !seeking

/** Whether the app mixes the sound down (standard B643): surround, and an [output] that takes two channels. mpv's own mix and Android's have no limiter. */
internal fun mpvMixes(channels: Int?, output: String?, onlyStereo: Boolean): Boolean = channels != null && channels > 2 && (onlyStereo || output == "opensles")

/** [stereoMix] and its limiter for mpv's `af`. FFmpeg leaves out the channels that the sound doesn't have, so it serves every layout above two. */
internal const val MPV_STEREO = "lavfi=[pan=stereo" +
    "|FL=FL+0.7071*FC+0.5*LFE+0.5*BC+0.7071*BL+0.7071*SL" +
    "|FR=FR+0.7071*FC+0.5*LFE+0.5*BC+0.7071*BR+0.7071*SR,alimiter=level=0:latency=1]"

/** Only http(s) reaches mpv: FFmpeg would otherwise open file://, pipes and other protocols. */
fun isPlayableUrl(url: String): Boolean = url.startsWith("https://") || url.startsWith("http://")
