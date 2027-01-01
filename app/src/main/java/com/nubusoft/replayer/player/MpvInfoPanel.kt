// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.nubusoft.replayer.R
import com.nubusoft.replayer.ui.countText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The info panel for the MPV engine: the same table as ExoPlayer's, filled from mpv's own properties (what it
 * decodes and outputs now), refreshed every second. Shows the host only, never the URL.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
@androidx.annotation.RequiresApi(26)
internal fun MpvInfoPanel(player: MpvPlayer, picture: PictureRate, stops: LoadingStops, lost: LostFrames, about: InfoAbout, state: InfoState, modifier: Modifier) {
    val ctx = LocalContext.current
    val now by rememberUpdatedState(about)
    var sections by remember { mutableStateOf<List<InfoSection>>(emptyList()) }
    LaunchedEffect(player) {
        // Only while it is looked at.
        val meter = SoundMeter()
        val device = DeviceFacts(ctx)
        launch { device.look() }
        while (true) {
            val groups = player.currentTracks.groups
            val tracks = trackRows(ctx, groups, player.subtitleDelayMs)
            val start = startRow(ctx, stops)
            lost.look()
            val dropped = lost.count
            val asked = now
            // mpv property reads can wait on its core: off the main thread.
            sections = withContext(Dispatchers.Default) { mpvSections(ctx, player::property, player.traffic, picture, groups, tracks, start, dropped, meter, MpvStream.nativeUnderruns(), asked) } + deviceSection(ctx, device)
            repeat(4) {
                delay(250)
                if (player.isPlaying) withContext(Dispatchers.Default) { astatsPeak(player.property(MpvPlayer.LEVEL)) }?.let { meter.add(it, 250_000) }
            }
        }
    }
    InfoFrame(sections, player, state, modifier)
}

/** All but the device's own. */
@androidx.annotation.OptIn(UnstableApi::class)
@androidx.annotation.RequiresApi(26)
internal fun mpvSections(
    ctx: android.content.Context, property: (String) -> String?, traffic: Traffic, picture: PictureRate, groups: List<Tracks.Group>, tracks: List<Pair<String, String>>, start: Pair<String, String>?, lost: Int,
    meter: SoundMeter, dropouts: Int, about: InfoAbout,
): List<InfoSection> {
    fun p(name: String) = property(name)?.takeIf { it.isNotBlank() }
    fun n(name: String) = p(name)?.toDoubleOrNull()
    // As the file says it: in `video-params` mpv fills what is missing with a guess.
    val light = Light(n("video-dec-params/max-cll"), n("video-dec-params/max-fall"), n("video-dec-params/min-luma"), n("video-dec-params/max-luma"))
    val width = n("video-params/w")?.toInt() ?: 0
    val height = n("video-params/h")?.toInt() ?: 0
    val fps = n("container-fps") ?: 0.0
    val hardware = p("hwdec-current")?.takeIf { it != "no" }
    val pixels = p("video-params/pixelformat")
    val dvProfile = p("current-tracks/video/dolby-vision-profile")
    val hdr = p("video-params/gamma")?.let { mpvHdr(ctx, it, dvProfile, p("current-tracks/video/dolby-vision-level")) }
    // Its output knows nothing of Dolby Vision: only the base is used, where there is one.
    val dolbyVision = dvProfile?.let { mpvDvBase(it, p("video-params/gamma")) }?.let { ctx.getString(R.string.info_engine_why, ctx.getString(it), ctx.getString(R.string.info_dv_why_player)) }
    val video = listOfNotNull(
        ctx.getString(R.string.info_engine) to engineLabel(ctx, "MPV ${p("mpv-version")?.removePrefix("mpv ") ?: ""}".trim(), about.reason),
        p("video-codec")?.let { ctx.getString(R.string.info_codec) to it },
        p("current-tracks/video/codec-profile")?.let { ctx.getString(R.string.info_profile) to it },
        dolbyVision?.let { ctx.getString(R.string.info_dv_change) to it },
        *shapeRows(ctx, width, height, n("video-params/par") ?: 1.0, fps, about).toTypedArray(),
        hdr?.let { "HDR" to it },
        colourRow(ctx, pixelBits(pixels), pixelChroma(pixels), p("video-dec-params/colormatrix")?.let(::colourSpace), when (p("video-dec-params/colorlevels")) { "limited" -> ctx.getString(R.string.info_range_limited); "full" -> ctx.getString(R.string.info_range_full); else -> null }),
        *lightRows(ctx, light).toTypedArray(),
        bitrateRow(ctx, n("current-tracks/video/demux-bitrate")?.takeIf { it > 0 }, picture),
        ctx.getString(R.string.info_decoder) to decoderText(ctx, hardware ?: p("current-tracks/video/decoder"), hardware != null),
        // mpv counts neither the ones it has shown nor those it was given: only the ones it drops, none included.
        p(MpvPlayer.DROPPED)?.let { ctx.getString(R.string.info_frames) to countText(ctx, R.string.info_frames_dropped_player, lost) },
    )
    val spdif = p("audio-out-params/format")?.startsWith("spdif") == true
    val audios = groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    val heard = audios.indexOfFirst { it.isSelected }
    val playing = if (heard >= 0) audios[heard].getTrackFormat(0) else null
    val surround = isSurroundCodec(playing?.sampleMimeType)
    val outChannels = n("audio-out-params/channel-count")?.toInt()
    // By what the film has: where the app mixes it, only two go out.
    val stereo = stereoNote(ctx, n("audio-params/channel-count")?.toInt() ?: outChannels ?: 0)
    val objects = if (spdif) null else objectSound(null, p("current-tracks/audio/codec-profile"))
    fun channels(of: String) = n("$of/channel-count")?.let { " · " + countText(ctx, R.string.info_channels, it.toInt()) }.orEmpty()
    val sent = p("audio-out-params/format")?.let { (if (spdif) codecLongName(playing?.sampleMimeType) else "PCM") + channels(if (stereo.isEmpty()) "audio-out-params" else "audio-params") + stereo }
    val audio = listOfNotNull(
        if (heard >= 0) ctx.getString(R.string.info_track) to trackLabel(ctx, audios, heard) else null,
        playing?.let { ctx.getString(R.string.info_format) to audioLine(it.buildUpon().setAverageBitrate(n("audio-bitrate")?.toInt() ?: Format.NO_VALUE).build()) },
        playing?.let { samplingRow(ctx, it.sampleRate, null, if (spdif) null else n("audio-out-params/samplerate")?.toInt(), SAMPLE_BITS[p("audio-out-params/format")]) },
        playing?.let { layoutRow(ctx, it.channelCount, if (spdif) null else if (stereo.isNotEmpty()) 2 else outChannels) },
        ctx.getString(R.string.info_decoded) to if (spdif) ctx.getString(R.string.info_out_bitstream)
            else ctx.getString(R.string.info_out_mpv) + channels("audio-params"),
        if (surround && !spdif) ctx.getString(R.string.info_why) to withLoss(ctx, ctx.getString(R.string.info_why_player), objects) else null,
        ctx.getString(R.string.info_level) to levelText(ctx, meter.takeUnless { spdif }, about.boost),
        sent?.let { ctx.getString(R.string.info_sent) to it + if (dropouts > 0) " · " + countText(ctx, R.string.info_dropouts, dropouts) else "" },
        ctx.getString(R.string.info_volume) to deviceVolume(ctx),
        if (spdif) null else p("current-tracks/audio/decoder")?.let { ctx.getString(R.string.info_decoder) to it },
    )
    val ahead = n("demuxer-cache-duration")?.toInt()
    val durationMs = n("duration")?.let { (it * 1000).toLong() } ?: 0
    return listOf(
        summary(
            ctx, about,
            picture = if (width > 0) pictureLine(width, height, hdr, p("current-tracks/video/codec")?.let { codecLongName(MPV_CODECS[it] ?: "video/$it") }, fps, about.stereo != null) else null,
            sound = playing?.let { soundLine(ctx, it, audioCodecName(it.sampleMimeType, it.soundKind ?: it.codecs), it.channelCount, if (spdif) ctx.getString(R.string.info_out_bitstream) else sent) },
            changes = listOfNotNull(
                stereoChange(ctx, about),
                dolbyVision,
                objects?.let { ctx.getString(R.string.info_engine_why, ctx.getString(R.string.info_lost, it), ctx.getString(R.string.info_why_player)) },
                sent?.takeIf { stereo.isNotEmpty() },
                if (width > 0 && hardware == null) ctx.getString(R.string.info_decoder) + ": " + ctx.getString(R.string.info_software) else null,
            ),
            dropped = lost, dropouts = dropouts, ahead = ahead, traffic = traffic, durationMs = durationMs,
        ),
        InfoSection(R.string.info_video, video),
        InfoSection(R.string.info_audio, audio),
        fileSection(ctx, about, p("file-format"), durationMs, tracks, start, traffic, ahead),
    )
}

/** FFmpeg's names of the ones [codecLongName] knows. */
private val MPV_CODECS = mapOf("h264" to "video/avc", "av1" to "video/av01", "vp9" to "video/x-vnd.on2.vp9")

/** Of what mpv hands the output. */
private val SAMPLE_BITS = mapOf("u8" to 8, "s16" to 16, "s32" to 32, "float" to 32, "double" to 64)

/** mpv's `colormatrix`. */
private fun colourSpace(matrix: String): String? = when {
    matrix.startsWith("bt.2020") -> "BT.2020"
    matrix == "bt.709" -> "BT.709"
    matrix == "bt.601" -> "BT.601"
    else -> null
}

/** What a Dolby Vision picture of [profile] is without it: 5 has no base; null while the base isn't known. */
internal fun mpvDvBase(profile: String, gamma: String?): Int? = when {
    profile == "5" -> R.string.info_dv_none
    gamma == "pq" -> R.string.info_dv_base
    gamma == "hlg" -> R.string.info_dv_base_hlg
    gamma.isNullOrEmpty() -> null
    else -> R.string.info_dv_base_sdr
}

/** As ExoPlayer's row. */
private fun mpvHdr(ctx: android.content.Context, gamma: String, dvProfile: String?, dvLevel: String?): String {
    val transfer = when (gamma) { "pq" -> "HDR10 (PQ)"; "hlg" -> "HLG"; else -> "SDR" }
    return if (dvProfile == null) transfer else ctx.getString(R.string.info_dv_with_base, listOfNotNull(dvProfile, dvLevel).joinToString("."), transfer)
}

/** The bits of a picture's format; null for the device's own surface, which doesn't say. */
private fun pixelBits(pixels: String?): Int? = when {
    pixels == null -> null
    Regex("p010|p10(le|be)?$").containsMatchIn(pixels) -> 10
    Regex("p012|p12(le|be)?$").containsMatchIn(pixels) -> 12
    pixels == "nv12" || Regex("^yuvj?4\\d\\dp$").matches(pixels) -> 8
    else -> null
}

private fun pixelChroma(pixels: String?): String? = when {
    pixels == null -> null
    pixels == "nv12" || pixels.startsWith("p010") || pixels.startsWith("p012") -> "4:2:0"
    else -> Regex("^yuvj?(4)(\\d)(\\d)p").find(pixels)?.destructured?.let { (a, b, c) -> "$a:$b:$c" }
}
