// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import com.nubusoft.replayer.data.decimal
import com.nubusoft.replayer.ui.Label
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import android.content.Context
import androidx.annotation.OptIn
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.nubusoft.replayer.ui.fadeMore
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.Player
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.nubusoft.replayer.BuildConfig
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.ui.Specs
import com.nubusoft.replayer.ui.Tokens
import com.nubusoft.replayer.ui.countText
import com.nubusoft.replayer.ui.languageName
import kotlinx.coroutines.delay

/**
 * What the player found and picked, kept from the start so the panel can show it later. Also logs every track's
 * Format, and which are selected, whenever either changes ("replayer.tracks"): diagnose formats from this, never from an error message.
 */
@UnstableApi
class PlaybackFacts : AnalyticsListener {
    var video by mutableStateOf<String?>(null)
    var audio by mutableStateOf<String?>(null)

    /** Times the output ran out of sound data. */
    var audioDropouts by mutableStateOf(0)
    override fun onAudioUnderrun(e: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) { audioDropouts++ }
    override fun onVideoDecoderInitialized(e: AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) { video = name }
    override fun onAudioDecoderInitialized(e: AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) { audio = name }
    /** A PCM track plays without a decoder: the last one's name must not stay. */
    override fun onAudioDecoderReleased(e: AnalyticsListener.EventTime, decoderName: String) { if (audio == decoderName) audio = null }

    private var logged: List<Pair<Format, Boolean>> = emptyList()

    /** The file's Dolby Vision profile 7 track, if it has one; set from the loading thread. */
    @Volatile internal var dolbyVision: DvTrack? = null

    override fun onTracksChanged(e: AnalyticsListener.EventTime, tracks: androidx.media3.common.Tracks) {
        val formats = tracks.groups.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) to g.isTrackSelected(it) } }
        if (formats.isEmpty() || formats == logged) return
        logged = formats
        tracks.groups.forEach { g ->
            (0 until g.length).forEach { i ->
                val f = g.getTrackFormat(i)
                Log.i("replayer.tracks", "${if (g.isTrackSelected(i)) "*" else " "} ${f.facts()} supported=${g.isTrackSupported(i)}" +
                    if (BuildConfig.DEBUG) " label=${f.label}" else "")
            }
        }
    }
}

/** One of the panel's five. [heading] above its rows and [foot] below them, in soft white, have no name. */
internal data class InfoSection(val title: Int, val rows: List<Pair<String, String>>, val heading: String? = null, val foot: String? = null)

/** What the panel tells that isn't the engine's own. */
internal class InfoAbout(
    val title: String, val uri: String, val link: ResolvedLink, val reason: EngineReason, val fit: VideoFit,
    /** What the volume boost multiplies the sound by, after it was measured; 1: nothing. */
    val boost: Float,
    /** How a film in 3D keeps its two eyes, null for any other, and whether only one of them is shown (standard B328). */
    val stereo: Stereo? = null, val oneEye: Boolean = false,
)

/** Which section is shown and how far it is scrolled: a new one each time the panel opens. */
internal class InfoState {
    var section by mutableIntStateOf(0)
        private set
    private val scrolls = List(SECTIONS) { ScrollState(0) }
    val scroll get() = scrolls[section]
    fun show(n: Int) { section = n.coerceIn(0, SECTIONS - 1) }
    /** Half of what is seen, as other texts that scroll. */
    suspend fun scrollBy(step: Int) { scroll.animateScrollBy(step * scroll.viewportSize / 2f) }

    companion object { const val SECTIONS = 5 }
}

/**
 * Everything about what is playing and how, in the app's language, refreshed every second. Values come from the stream and the
 * hardware as they are now, never from the catalog.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun InfoPanel(player: ExoPlayer, renderers: ReplayerRenderersFactory, decoders: PlaybackFacts, picture: PictureRate, traffic: Traffic, stops: LoadingStops, lost: LostFrames, about: InfoAbout, state: InfoState, modifier: Modifier) {
    val ctx = LocalContext.current
    val now by rememberUpdatedState(about)
    var sections by remember { mutableStateOf<List<InfoSection>>(emptyList()) }
    LaunchedEffect(player) {
        val device = DeviceFacts(ctx)
        launch { device.look() }
        while (true) {
            lost.look()
            sections = exoSections(ctx, player, renderers, decoders, picture, lost.count, traffic, stops, device, now)
            delay(1000)
        }
    }
    InfoFrame(sections, player, state, modifier)
}

/** The Engine row: the engine and, when it isn't simply the chosen one, why. */
internal fun engineLabel(ctx: Context, engine: String, reason: EngineReason): String = when (reason) {
    EngineReason.CHOSEN -> engine
    EngineReason.HDR -> ctx.getString(R.string.info_engine_why, engine, ctx.getString(R.string.info_engine_hdr))
    EngineReason.FALLBACK -> ctx.getString(R.string.info_engine_why, engine, ctx.getString(R.string.info_engine_fallback))
}

/** The panel itself, for either engine: the five names, and the rows of the one shown (docs/ui.md, Player). */
@Composable
internal fun InfoFrame(sections: List<InfoSection>, player: Player, state: InfoState, modifier: Modifier) {
    val shown = sections.getOrNull(state.section) ?: return
    // A phone, either way up: its panel sits over a small, often bright picture.
    val phone = com.nubusoft.replayer.ui.isPhone()
    val swipe = with(LocalDensity.current) { Specs.InfoPanel.swipe.toPx() }
    BoxWithConstraints(
        modifier
            .padding(top = Specs.InfoPanel.clearTop)
            .widthIn(max = Specs.InfoPanel.maxWidth).fillMaxWidth()
            .background(if (phone) Tokens.panel else Tokens.videoPanel, Tokens.shapePanel)
            // A tap on it is not one beside it, which closes it.
            .pointerInput(Unit) { detectTapGestures {} }
            .pointerInput(state) {
                var moved = 0f
                detectHorizontalDragGestures(
                    onDragStart = { moved = 0f },
                    onDragEnd = { if (abs(moved) >= swipe) state.show(state.section - moved.sign.toInt()) },
                ) { _, by -> moved += by }
            }
            .padding(Tokens.s3),
    ) {
        val two = maxWidth + Tokens.s3 * 2 >= Specs.InfoPanel.twoColumnsFrom && shown.rows.size > Specs.InfoPanel.ONE_COLUMN_ROWS
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.s2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Tokens.s3), verticalAlignment = Alignment.Top) {
                Names(sections, state, Modifier.weight(1f))
                Clock(player)
            }
            val scroll = state.scroll
            Column(Modifier.weight(1f, fill = false).fadeMore(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(Specs.InfoPanel.rowGap)) {
                shown.heading?.let { Text(it, color = Tokens.onVideo, style = MaterialTheme.typography.titleSmall) }
                if (!two) Rows(shown.rows)
                else Row(horizontalArrangement = Arrangement.spacedBy(Tokens.s4)) {
                    shown.rows.chunked((shown.rows.size + 1) / 2).forEach { half -> Column(Modifier.weight(1f)) { Rows(half) } }
                }
                shown.foot?.let { Text(it, color = Tokens.onVideoSoft, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/** The names, on a line that slides where they don't fit. The remote changes them from [PlayerControls]: none takes the focus. */
@Composable
private fun Names(sections: List<InfoSection>, state: InfoState, modifier: Modifier) {
    Row(modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Tokens.s3)) {
        sections.forEachIndexed { i, s ->
            val chosen = i == state.section
            val seen = remember { BringIntoViewRequester() }
            LaunchedEffect(chosen) { if (chosen) seen.bringIntoView() }
            val color = if (chosen) Tokens.accentText else Tokens.onVideoSoft
            Text(
                stringResource(s.title).uppercase(), color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                modifier = Modifier.bringIntoViewRequester(seen).focusProperties { canFocus = false }
                    .selectable(chosen, remember { MutableInteractionSource() }, indication = null, role = Role.Tab) { state.show(i) }
                    .drawBehind { if (chosen) Specs.InfoPanel.line.toPx().let { h -> drawRect(color, Offset(0f, size.height - h), Size(size.width, h)) } }
                    .padding(bottom = Specs.InfoPanel.lineGap),
            )
        }
    }
}

/** Where the film is: with the controls hidden, nothing else says so, nor that it is paused. */
@Composable
private fun Clock(player: Player) {
    fun read() = !player.playWhenReady to formatPosition(player.currentPosition)
    var now by remember(player) { mutableStateOf(read()) }
    LaunchedEffect(player) { while (true) { delay(250); now = read() } }
    val (paused, at) = now
    val style = MaterialTheme.typography.labelMedium
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.sHalf)) {
        // As high as the text, whatever its size.
        if (paused) Icon(Icons.Rounded.Pause, stringResource(R.string.pause), Modifier.size(with(LocalDensity.current) { style.lineHeight.toDp() }), tint = Tokens.onVideoSoft)
        Text(at, color = Tokens.onVideoSoft, style = style, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun Rows(rows: List<Pair<String, String>>) {
    val style = MaterialTheme.typography.bodySmall
    val measurer = rememberTextMeasurer()
    // As wide as the longest one, whatever the typeface and the system's font size.
    val labels = with(LocalDensity.current) { (rows.maxOfOrNull { measurer.measure(it.first, style).size.width } ?: 0).toDp() } + Specs.InfoPanel.labelGap
    Column(verticalArrangement = Arrangement.spacedBy(Specs.InfoPanel.rowGap)) {
        rows.forEach { (label, value) ->
            // The label column is fixed, so a long value wraps inside its own column, never under the label.
            Row {
                Label(label, Tokens.onVideoSoft, style, Modifier.width(labels))
                Text(value, color = Tokens.onVideo, style = style, modifier = Modifier.weight(1f))
            }
        }
    }
}

@OptIn(UnstableApi::class)
internal fun exoSections(
    ctx: Context, player: ExoPlayer, renderers: ReplayerRenderersFactory, decoders: PlaybackFacts, picture: PictureRate, lost: Int, traffic: Traffic, stops: LoadingStops, device: DeviceFacts, about: InfoAbout,
): List<InfoSection> {
    val video = player.videoFormat
    val route = renderers.route.value
    val groups = player.currentTracks.groups
    val heard = groups.filter { it.type == C.TRACK_TYPE_AUDIO }.firstOrNull { it.isSelected }?.getTrackFormat(0)
    val sound = player.audioFormat ?: heard
    val ahead = ((player.bufferedPosition - player.currentPosition) / 1000).coerceAtLeast(0).toInt()
    val inApp = decoders.audio?.let(::inAppDecoder) == true
    val objects = if (route?.bitstream == false && sound != null) objectSound(sound.sampleMimeType, sound.soundKind) else null
    val changes = listOfNotNull(
        stereoChange(ctx, about),
        decoders.dolbyVision?.let { dvChange(ctx, it) },
        objects?.let { ctx.getString(R.string.info_engine_why, ctx.getString(R.string.info_lost, it), decodedWhy(ctx, sound?.sampleMimeType, renderers, inApp)) },
        route?.takeIf { it.converted != null || !it.bitstream && stereoNote(ctx, it.input.channelCount).isNotEmpty() }?.let { sentText(ctx, it) },
        if (route?.bitstream == false && objects == null && inApp && isSurroundCodec(sound?.sampleMimeType) && renderers.decoding == AudioDecoding.SOFTWARE) ctx.getString(R.string.info_why_software) else null,
        decoders.video?.takeUnless(::hardwareDecoder)?.let { ctx.getString(R.string.info_decoder) + ": " + ctx.getString(R.string.info_software) },
    )
    return listOf(
        summary(
            ctx, about,
            picture = video?.let { pictureLine(it.width, it.height, transferOf(ctx, it), videoName(decoders.dolbyVision?.codecs ?: it.codecs, it.sampleMimeType), framesOf(it, picture), about.stereo != null) },
            sound = sound?.let { soundLine(ctx, heard ?: it, audioCodecName(it.sampleMimeType, it.soundKind ?: it.codecs), it.channelCount, route?.let { r -> if (r.bitstream) ctx.getString(R.string.info_out_bitstream) else sentText(ctx, r) }) },
            changes = changes, dropped = lost, dropouts = decoders.audioDropouts, ahead = ahead, traffic = traffic, durationMs = player.duration,
        ),
        videoSection(ctx, player, decoders, picture, lost, about), audioSection(ctx, player, renderers, decoders, about.boost),
        fileSection(ctx, player, renderers.subtitleDelayMs, traffic, stops, ahead, about), deviceSection(ctx, device),
    )
}

/** Many files don't say their frame rate (0 or less then). */
@OptIn(UnstableApi::class)
private fun framesOf(f: Format, picture: PictureRate): Double = f.frameRate.toDouble().takeIf { it > 0 } ?: picture.frames ?: 0.0

@OptIn(UnstableApi::class)
private fun videoSection(ctx: Context, player: ExoPlayer, decoders: PlaybackFacts, picture: PictureRate, lost: Int, about: InfoAbout): InfoSection {
    val f = player.videoFormat
    val rows = mutableListOf(ctx.getString(R.string.info_engine) to engineLabel(ctx, "ExoPlayer ${androidx.media3.common.MediaLibraryInfo.VERSION}", about.reason))
    if (f != null) {
        // What the file is; what Replayer made of it for this device goes in a row of its own.
        val dv = decoders.dolbyVision
        val codecs = dv?.codecs ?: f.codecs
        rows += ctx.getString(R.string.info_codec) to videoName(codecs, f.sampleMimeType)
        videoProfile(codecs)?.let { rows += ctx.getString(R.string.info_profile) to it + dv?.layer?.let { l -> " ($l)" }.orEmpty() }
        dv?.let { dvChange(ctx, it) }?.let { rows += ctx.getString(R.string.info_dv_change) to it }
        rows += shapeRows(ctx, f.width, f.height, f.pixelWidthHeightRatio.toDouble(), framesOf(f, picture), about)
        rows += "HDR" to transferOf(ctx, f)
        val color = f.colorInfo
        colourRow(
            ctx, color?.lumaBitdepth?.takeIf { it > 0 }, chromaOf(codecs),
            when (color?.colorSpace) { C.COLOR_SPACE_BT709 -> "BT.709"; C.COLOR_SPACE_BT601 -> "BT.601"; C.COLOR_SPACE_BT2020 -> "BT.2020"; else -> null },
            when (color?.colorRange) { C.COLOR_RANGE_LIMITED -> ctx.getString(R.string.info_range_limited); C.COLOR_RANGE_FULL -> ctx.getString(R.string.info_range_full); else -> null },
        )?.let { rows += it }
        rows += lightRows(ctx, staticLight(f.colorInfo?.hdrStaticInfo))
        bitrateRow(ctx, bitrate(f)?.toDouble(), picture)?.let { rows += it }
    }
    decoders.video?.let { rows += ctx.getString(R.string.info_decoder) to decoderText(ctx, it, hardwareDecoder(it)) }
    player.videoDecoderCounters?.let { rows += ctx.getString(R.string.info_frames) to framesText(ctx, it.renderedOutputBufferCount, lost) }
    return InfoSection(R.string.info_video, rows)
}

/**
 * The peak of what goes out (standard B678): the boost comes after the sound is measured, in the device's own effect, which can't be
 * listened to, or in the app's converter. Both hold what passes full scale there.
 */
internal fun levelOut(peak: Float, boost: Float): Float = minOf(peak * boost, maxOf(peak, 1f))

/** [meter]: null when the sound goes out untouched. */
internal fun levelText(ctx: Context, meter: SoundMeter?, boost: Float): String {
    val peak = levelOut((meter ?: return ctx.getString(R.string.info_level_unknown)).peak ?: return "—", boost)
    val silentS = meter.silentUs / 1_000_000
    return if (silentS >= 2) ctx.getString(R.string.info_level_silence, silentS) else ctx.getString(R.string.info_level_value, decibels(peak))
}

@OptIn(UnstableApi::class)
private fun audioSection(ctx: Context, player: ExoPlayer, renderers: ReplayerRenderersFactory, decoders: PlaybackFacts, boost: Float): InfoSection {
    val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    val selected = groups.indexOfFirst { it.isSelected }
    val f = player.audioFormat
    val route = renderers.route.value
    val rows = mutableListOf<Pair<String, String>>()
    if (selected >= 0) {
        rows += ctx.getString(R.string.info_track) to trackLabel(ctx, groups, selected)
    }
    if (f != null) {
        rows += ctx.getString(R.string.info_format) to audioLine(f)
        val out = route?.takeUnless { it.bitstream }
        val rate = out?.let { if (it.converted != null) ddpRate(it.input.sampleRate) else it.input.sampleRate }
        samplingRow(ctx, f.sampleRate, pcmBits(f.pcmEncoding), rate, out?.takeIf { it.converted == null }?.let { pcmBits(it.input.pcmEncoding) })?.let { rows += it }
        layoutRow(ctx, f.channelCount, out?.let { if (it.converted != null) 6 else if (it.mixed || stereoNote(ctx, it.input.channelCount).isNotEmpty()) 2 else it.input.channelCount })?.let { rows += it }
    }
    if (route != null) {
        val inApp = decoders.audio?.let(::inAppDecoder) == true
        rows += ctx.getString(R.string.info_decoded) to when {
            route.bitstream -> ctx.getString(R.string.info_out_bitstream)
            inApp -> countText(ctx, R.string.info_out_app, route.input.channelCount)
            else -> countText(ctx, R.string.info_out_device, route.input.channelCount)
        }
        if (!route.bitstream && f != null && isSurroundCodec(f.sampleMimeType)) {
            rows += ctx.getString(R.string.info_why) to withLoss(ctx, decodedWhy(ctx, f.sampleMimeType, renderers, inApp), objectSound(f.sampleMimeType, f.soundKind))
        }
        // Measured on the samples themselves: the only row that says whether there is any sound.
        rows += ctx.getString(R.string.info_level) to levelText(ctx, renderers.meter.takeUnless { route.bitstream }, boost)
        rows += ctx.getString(R.string.info_sent) to sentText(ctx, route) +
            if (decoders.audioDropouts > 0) " · " + countText(ctx, R.string.info_dropouts, decoders.audioDropouts) else ""
        rows += ctx.getString(R.string.info_volume) to deviceVolume(ctx)
    }
    decoders.audio?.takeIf { route?.bitstream != true }?.let { rows += ctx.getString(R.string.info_decoder) to it }
    // The one playing has a row of its own, above.
    val unplayable = groups.flatMap { g -> (0 until g.length).filter { !g.isTrackSupported(it) }.map { g.getTrackFormat(it) } }
    unplayable.forEach {
        rows += ctx.getString(R.string.info_unplayable) to listOfNotNull(audioLine(it), languageName(ctx, it.language, it.label)).joinToString(" · ")
    }
    if (rows.isEmpty()) rows += ctx.getString(R.string.info_format) to "—"
    return InfoSection(R.string.info_audio, rows)
}

/** Why a surround track is decoded here (standard B677). */
@OptIn(UnstableApi::class)
private fun decodedWhy(ctx: Context, mime: String?, renderers: ReplayerRenderersFactory, inApp: Boolean): String = when {
    renderers.decoding == AudioDecoding.SOFTWARE -> ctx.getString(R.string.info_why_software)
    inApp && mime?.let(renderers.record::anySilent) == true -> ctx.getString(R.string.info_why_silent)
    mime?.startsWith("audio/vnd.dts") == true && !Playback.device.sound.get().dtsHd -> ctx.getString(R.string.info_why_dts)
    else -> ctx.getString(R.string.info_why_no_bitstream, codecLongName(mime))
}

/** "1 of 3 · Spanish (Spain) · Castellano". */
internal fun trackLabel(ctx: Context, groups: List<Tracks.Group>, selected: Int): String {
    val f = groups[selected].getTrackFormat(0)
    return listOfNotNull(ctx.getString(R.string.info_n_of, selected + 1, groups.size), languageName(ctx, f.language, f.label), f.label).joinToString(" · ")
}

/** Sound made of objects, which only survives untouched. [profile] is how FFmpeg names it, or [soundKind]. */
internal fun objectSound(mime: String?, profile: String?): String? = when {
    mime == "audio/eac3-joc" || profile?.contains("Atmos") == true -> "Dolby Atmos"
    mime == "audio/vnd.dts.uhd;profile=p2" || profile?.contains("DTS:X") == true -> "DTS:X"
    else -> null
}

internal fun withLoss(ctx: Context, why: String, lost: String?): String = if (lost == null) why else why + " · " + ctx.getString(R.string.info_lost, lost)

/** By name: `ffmpeg…` is ours, whatever else is the device's. */
internal fun inAppDecoder(name: String) = name.contains("ffmpeg", ignoreCase = true)

internal fun deviceVolume(ctx: Context): String {
    val audio = ctx.getSystemService(AudioManager::class.java)
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    return if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) ctx.getString(R.string.info_muted)
    else "${audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max.coerceAtLeast(1)} %"
}

@OptIn(UnstableApi::class)
private fun fileSection(ctx: Context, player: ExoPlayer, subtitleDelayMs: Int, traffic: Traffic, stops: LoadingStops, ahead: Int, about: InfoAbout): InfoSection {
    val name = fileName(about.link)
    return fileSection(
        ctx, about, name?.substringAfterLast('.', "")?.takeIf { it.length in 2..4 }?.uppercase(), player.duration,
        trackRows(ctx, player.currentTracks.groups, subtitleDelayMs), startRow(ctx, stops), traffic, ahead,
    )
}

internal fun framesText(ctx: Context, shown: Int, dropped: Int): String =
    ctx.getString(R.string.info_frames_value, countText(ctx, R.string.info_frames_shown, shown), countText(ctx, R.string.info_frames_dropped, dropped))

/** How many tracks of each kind, and the subtitles on screen with their delay. */
internal fun trackRows(ctx: Context, groups: List<Tracks.Group>, subtitleDelayMs: Int): List<Pair<String, String>> {
    val texts = groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val shown = texts.indexOfFirst { it.isSelected }
    return listOfNotNull(
        ctx.getString(R.string.info_tracks) to ctx.getString(
            R.string.info_tracks_value,
            groups.filter { it.type == C.TRACK_TYPE_VIDEO }.sumOf { it.length },
            groups.filter { it.type == C.TRACK_TYPE_AUDIO }.sumOf { it.length },
            countText(ctx, R.string.info_subtitles_n, texts.sumOf { it.length }),
        ),
        if (shown < 0) null else ctx.getString(R.string.subtitles) to
            trackLabel(ctx, texts, shown) + if (subtitleDelayMs != 0) " · " + formatSubtitleDelay(subtitleDelayMs) else "",
    )
}

internal fun hdmiOutputs(ctx: Context): List<AudioDeviceInfo> = ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    .filter { it.type in setOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC) }

/** The most channels the HDMI side says it takes; null when it doesn't say. */
internal fun hdmiMaxChannels(hdmi: List<AudioDeviceInfo>): Int? = hdmi.flatMap { it.channelCounts.toList() }.maxOrNull()

/** " → stereo (…)" when surround goes out but HDMI only takes stereo: Android mixes it down after the player. */
internal fun stereoNote(ctx: Context, channels: Int): String =
    if (channels > 2 && Playback.device.sound.get().stereoPcm && hdmiOutputs(ctx).isNotEmpty()) " " + ctx.getString(R.string.info_hdmi_stereo) else ""

/** What leaves for the output now (standard B678). */
@OptIn(UnstableApi::class)
internal fun sentText(ctx: Context, route: AudioRoute): String = when {
    route.converted != null -> ctx.getString(R.string.info_converted, if (route.converted == MimeTypes.AUDIO_E_AC3) "Dolby Digital Plus 5.1" else "Dolby Digital 5.1")
    route.bitstream -> codecLongName(route.input.sampleMimeType) + " · " + countText(ctx, R.string.info_channels, route.input.channelCount)
    else -> stereoNote(ctx, route.input.channelCount).let { note ->
        "PCM · " + countText(ctx, R.string.info_channels, if (route.mixed && note.isEmpty()) 2 else route.input.channelCount) + note
    }
}

/** What was changed in a profile 7 file and why; null when it plays as it is. */
private fun dvChange(ctx: Context, dv: DvTrack): String? {
    val why = ctx.getString(when (dv.decision) {
        DvDecision.NOT_NEEDED -> return null
        DvDecision.CONVERT -> R.string.info_dv_why_profile7
        DvDecision.BASE_NO_DISPLAY -> R.string.info_dv_why_display
        DvDecision.BASE_NO_DECODER -> R.string.info_dv_why_decoder
        DvDecision.BASE_SWITCHED_OFF -> R.string.info_dv_why_off
        DvDecision.BASE_NO_CONVERTER -> R.string.info_dv_why_library
    })
    val what = when {
        dv.decision.base -> ctx.getString(R.string.info_dv_base)
        dv.layer != null -> ctx.getString(R.string.info_dv_converted_layer, dv.layer.name)
        else -> ctx.getString(R.string.info_dv_converted)
    }
    val failed = if (dv.failedFrames > 0) " · " + ctx.getString(R.string.info_dv_failed, dv.failedFrames) else ""
    return ctx.getString(R.string.info_engine_why, what, why) + failed
}

/** `dvhe.08.06` → "8.6". */
internal fun dolbyVisionProfile(codecs: String): String? {
    val parts = codecs.split('.')
    if (parts.size < 3 || parts[0] !in setOf("dvhe", "dvh1", "dvav", "dva1", "dav1")) return null
    return "${parts[1].toIntOrNull() ?: return null}.${parts[2].toIntOrNull() ?: return null}"
}

/** "HDR10 (PQ)", "HLG", "SDR", or Dolby Vision and what is under it. */
@OptIn(UnstableApi::class)
private fun transferOf(ctx: Context, f: Format): String {
    val transfer = when (f.colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
        C.COLOR_TRANSFER_HLG -> "HLG"
        else -> "SDR"
    }
    return dolbyVisionProfile(f.codecs.orEmpty())?.let { ctx.getString(R.string.info_dv_with_base, it, transfer) } ?: transfer
}

internal fun isSurroundCodec(mime: String?) = mime != null && (mime.startsWith("audio/vnd.dts") || mime in setOf(
    MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_AC4,
))

/** What each output that [ctx] has on its HDMI says it takes, by the system's own names, whatever this app knows of them (standard B640). */
internal fun hdmiFormats(ctx: Context): List<String> = hdmiOutputs(ctx)
    .flatMap { d -> d.encodings.toList() + if (Build.VERSION.SDK_INT >= 31) d.audioProfiles.map { it.format } else emptyList() }.distinct().map(::encodingName)

/** The system's name of an encoding, also of one that is newer than this app; its number, if it has none. */
internal fun encodingName(e: Int): String = ENCODINGS[e] ?: "#$e"

private val ENCODINGS: Map<Int, String> by lazy {
    AudioFormat::class.java.fields.filter { it.name.startsWith("ENCODING_") && it.name != "ENCODING_LEGACY_SHORT_ARRAY_THRESHOLD" && it.type == Int::class.javaPrimitiveType }.sortedBy { it.name }
        .mapNotNull { f -> runCatching { f.getInt(null) to f.name }.getOrNull() }.asReversed().toMap()
}

@OptIn(UnstableApi::class)
internal fun audioLine(f: Format) = listOfNotNull(
    audioCodecName(f.sampleMimeType, f.soundKind ?: f.codecs) ?: "?",
    if (f.channelCount > 0) "${f.channelCount} ch" else null,
    bitrate(f)?.let { bitRate(it.toDouble()) },
).joinToString(" · ")

@OptIn(UnstableApi::class)
private fun bitrate(f: Format) = (if (f.averageBitrate > 0) f.averageBitrate else f.bitrate).takeIf { it > 0 }

/** `24 fps`, `23.976 fps`. */
internal fun frameRate(fps: Double) = decimal(fps, 3).trimEnd('0').trimEnd('.', ',') + " fps"

internal fun codecLongName(mime: String?) = when (mime) {
    "video/hevc" -> "HEVC"
    "video/avc" -> "H.264"
    "video/av01" -> "AV1"
    "video/x-vnd.on2.vp9" -> "VP9"
    "video/x-vnd.on2.vp8" -> "VP8"
    "video/dolby-vision" -> "Dolby Vision"
    "video/mpeg2" -> "MPEG-2"
    "video/mp4v-es" -> "MPEG-4"
    "video/3gpp" -> "H.263"
    "audio/eac3-joc" -> "E-AC-3 JOC (Dolby Atmos)"
    "audio/eac3" -> "E-AC-3 (DD+)"
    "audio/ac3" -> "AC-3 (DD)"
    "audio/ac4" -> "AC-4"
    "audio/true-hd" -> "TrueHD"
    "audio/vnd.dts" -> "DTS"
    "audio/vnd.dts.hd" -> "DTS-HD"
    "audio/vnd.dts.uhd;profile=p2" -> "DTS:X"
    "audio/mp4a-latm" -> "AAC"
    "audio/flac" -> "FLAC"
    "audio/opus" -> "Opus"
    "audio/vorbis" -> "Vorbis"
    "audio/mpeg" -> "MP3"
    "audio/raw" -> "PCM"
    else -> mime?.substringAfter('/') ?: "?"
}
