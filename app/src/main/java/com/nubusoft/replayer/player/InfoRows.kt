// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaRouter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import com.nubusoft.replayer.BuildConfig
import com.nubusoft.replayer.R
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.dayText
import com.nubusoft.replayer.data.decimal
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.ui.countText
import com.nubusoft.replayer.ui.diskAmount
import com.nubusoft.replayer.ui.isTv
import com.nubusoft.replayer.ui.languageName
import java.io.File
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The info panel's rows that both engines tell the same way (standard B676). Those a device can't tell are left out: docs/differences.md.

// ---- Summary ----

/** Eight lines at most: the title, the picture, the sound, three changes, how it goes, and where it comes from. */
private const val MOST_CHANGES = 3

/** [picture] and [sound] in one line each; [ahead] seconds loaded, null if unknown. */
internal fun summary(
    ctx: Context, about: InfoAbout, picture: String?, sound: String?, changes: List<String>, dropped: Int, dropouts: Int, ahead: Int?, traffic: Traffic, durationMs: Long,
): InfoSection {
    val needs = neededMbps(traffic.fileBytes, durationMs)
    val health = listOfNotNull(
        countText(ctx, R.string.info_frames_dropped, dropped),
        if (dropouts > 0) countText(ctx, R.string.info_dropouts, dropouts) else null,
        ahead?.let { ctx.getString(R.string.info_buffer_value, it) },
        ctx.getString(R.string.info_speed) + ": " + mbpsLabel(traffic.mbps(5)),
        needs?.let { ctx.getString(R.string.info_needs) + ": " + mbpsLabel(it) },
    )
    return InfoSection(
        R.string.info_summary,
        listOfNotNull(
            picture?.let { ctx.getString(R.string.info_video) to it },
            sound?.let { ctx.getString(R.string.info_audio) to it },
            if (changes.isEmpty()) null else ctx.getString(R.string.info_changes) to changes.take(MOST_CHANGES).joinToString("\n"),
            ctx.getString(R.string.info_health) to health.joinToString(" · "),
        ),
        heading = about.title,
        foot = listOfNotNull(giver(about) ?: host(about.link), traffic.fileBytes.takeIf { it > 0 }?.let(::diskAmount)).joinToString(" · ").ifEmpty { null },
    )
}

internal fun pictureLine(width: Int, height: Int, transfer: String?, codec: String?, fps: Double, threeD: Boolean = false): String =
    listOfNotNull(if (width >= UHD_WIDTH || height >= UHD_HEIGHT) "4K" else "$width × $height", if (threeD) "3D" else null, transfer, codec, if (fps > 0) frameRate(fps) else null).joinToString(" · ")

/** Narrower than 3840 or lower than 2160: a film without its bars. */
private const val UHD_WIDTH = 3200
private const val UHD_HEIGHT = 2000

@OptIn(UnstableApi::class)
internal fun soundLine(ctx: Context, track: Format, codec: String?, channels: Int, out: String?): String = listOfNotNull(
    languageName(ctx, track.language, track.label), codec, if (channels > 0) countText(ctx, R.string.info_channels, channels) else null, out,
).joinToString(" · ")

// ---- Video ----

/** "HEVC", "Dolby Vision": its profile has a row of its own. */
internal fun videoName(codecs: String?, mime: String?): String = if (DvCodec.parse(codecs) != null) "Dolby Vision" else codecLongName(mime)

/** The profile and level in an RFC 6381 codecs string: `hvc1.2.4.L153.B0` → "Main 10 · 5.1", `dvhe.08.06` → "8.6"; null if it says neither. */
internal fun videoProfile(codecs: String?): String? {
    dolbyVisionProfile(codecs.orEmpty())?.let { return it }
    val parts = codecs?.split('.') ?: return null
    fun level(tenths: Int?) = tenths?.takeIf { it > 0 }?.let { "${it / 10}.${it % 10}" }
    val (profile, level) = when (parts[0]) {
        "hvc1", "hev1" -> hevcProfile(parts)?.let(HEVC::get) to
            level(parts.firstOrNull { it.matches(Regex("[LH]\\d+")) }?.drop(1)?.toIntOrNull()?.let { it / 3 })
        "avc1", "avc3" -> parts.getOrNull(1)?.takeIf { it.length == 6 }.let { hex -> hex?.take(2)?.toIntOrNull(16)?.let(AVC::get) to level(hex?.takeLast(2)?.toIntOrNull(16)) }
        "av01" -> parts.getOrNull(1)?.toIntOrNull()?.let(AV1::get) to parts.getOrNull(2)?.take(2)?.toIntOrNull()?.let { "${2 + it / 4}.${it % 4}" }
        "vp09" -> parts.getOrNull(1)?.toIntOrNull()?.let { "Profile $it" } to level(parts.getOrNull(2)?.toIntOrNull())
        else -> null to null
    }
    return listOfNotNull(profile, level).joinToString(" · ").ifEmpty { null }
}

private fun hevcProfile(parts: List<String>) = parts.getOrNull(1)?.trimStart('A', 'B', 'C')?.toIntOrNull()
private val HEVC = mapOf(1 to "Main", 2 to "Main 10", 3 to "Main Still Picture", 4 to "Range Extensions")
private val AVC = mapOf(0x42 to "Baseline", 0x4D to "Main", 0x58 to "Extended", 0x64 to "High", 0x6E to "High 10", 0x7A to "High 4:2:2", 0xF4 to "High 4:4:4")
private val AV1 = mapOf(0 to "Main", 1 to "High", 2 to "Professional")

/** Only where the profile allows no other: Media3 doesn't say it. */
internal fun chromaOf(codecs: String?): String? {
    val parts = codecs?.split('.') ?: return null
    val number = parts.getOrNull(1)
    val only420 = when (parts[0]) {
        "hvc1", "hev1" -> hevcProfile(parts) in 1..3
        "avc1", "avc3" -> number?.take(2)?.toIntOrNull(16) in setOf(0x42, 0x4D, 0x58, 0x64, 0x6E)
        "av01" -> number?.toIntOrNull() == 0
        "vp09" -> number?.toIntOrNull() in setOf(0, 2)
        else -> DvCodec.parse(codecs) != null
    }
    return if (only420) "4:2:0" else null
}

internal fun colourRow(ctx: Context, bits: Int?, chroma: String?, space: String?, range: String?): Pair<String, String>? =
    listOfNotNull(bits?.let { "$it bit" }, chroma, space, range).takeIf { it.isNotEmpty() }?.let { ctx.getString(R.string.info_colour) to it.joinToString(" · ") }

/** The size, the shape, the rate, and what the screen does with them. [pixel]: the width of one of its pixels, over its height. */
internal fun shapeRows(ctx: Context, width: Int, height: Int, pixel: Double, fps: Double, about: InfoAbout): List<Pair<String, String>> {
    val mode = screen(ctx)?.mode
    val shape = if (width > 0 && height > 0) width * pixel / height else 0.0
    return listOfNotNull(
        if (width > 0 && height > 0) ctx.getString(R.string.info_resolution) to "$width × $height" else null,
        if (width > 0 && height > 0) about.stereo?.let { ctx.getString(R.string.info_3d) to stereoText(ctx, it, about.oneEye, width, height) } else null,
        if (shape <= 0) null else ctx.getString(R.string.info_aspect) to decimal(shape, 2) + ":1" + if (cropped(ctx, shape, about.fit)) " · " + ctx.getString(R.string.info_aspect_cropped) else "",
        if (fps > 0) ctx.getString(R.string.info_frame_rate) to frameRate(fps) else null,
        mode?.let { ctx.getString(R.string.info_display_mode) to modeText(it) + if (fps > 0 && !evenly(fps, it)) " · " + ctx.getString(R.string.info_display_mode_other) else "" },
    )
}

/** Whether [fit] leaves part of a picture of this [shape] outside the screen. Stretching it leaves nothing out. */
/** A film in 3D (standard B328): how it keeps its eyes, and what is shown of a frame of [width] x [height]. */
private fun stereoText(ctx: Context, stereo: Stereo, oneEye: Boolean, width: Int, height: Int): String {
    val layout = ctx.getString(if (stereo.layout == StereoLayout.SIDE_BY_SIDE) R.string.info_3d_sbs else R.string.info_3d_ou)
    val eye = stereo.cut(width, height)
    val size = "${(width * (eye.right - eye.left)).toInt()} × ${(height * (eye.bottom - eye.top)).toInt()}"
    return layout + " · " + if (oneEye) ctx.getString(R.string.info_3d_one_eye, size) else ctx.getString(R.string.info_3d_both)
}

/** What the summary says of a film in 3D that is shown in 2D. */
internal fun stereoChange(ctx: Context, about: InfoAbout): String? = if (about.stereo != null && about.oneEye) ctx.getString(R.string.info_3d_change) else null

private fun cropped(ctx: Context, shape: Double, fit: VideoFit): Boolean {
    if (fit != VideoFit.ZOOM && fit != VideoFit.CINEMA) return false
    val (w, h) = ctx.resources.displayMetrics.run { widthPixels to heightPixels }
    val fitted = if (shape >= w.toDouble() / h) w to (w / shape).toInt() else (h * shape).toInt() to h
    val (sx, sy) = videoScale(fit, fitted.first, fitted.second, w, h)
    return fitted.first * sx > w * 1.01 || fitted.second * sy > h * 1.01
}

/** Whether each picture is shown the same number of times. */
private fun evenly(fps: Double, m: Display.Mode): Boolean =
    modeFor(standardFrameRate(fps) ?: fps, ScreenMode(m.modeId, m.physicalWidth, m.physicalHeight, m.refreshRate.toDouble()), emptyList()) != null

private fun modeText(m: Display.Mode) = "${m.physicalWidth} × ${m.physicalHeight} · ${decimal(m.refreshRate.toDouble(), 3).trimEnd('0').trimEnd('.', ',')} Hz"

private fun screen(ctx: Context): Display? = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

/** The file's [average], which some don't say, then what is on screen now and the most there has been. */
internal fun bitrateRow(ctx: Context, average: Double?, picture: PictureRate): Pair<String, String>? {
    val now = picture.now?.let { ctx.getString(R.string.info_bitrate_now, bitRate(it)) }
    val peak = picture.peak?.let { ctx.getString(R.string.info_bitrate_peak, bitRate(it)) }
    if (average == null && now == null && peak == null) return null
    return ctx.getString(R.string.info_bitrate) to listOfNotNull(average?.let(::bitRate) ?: "—", now, peak).joinToString(" · ")
}

internal fun decoderText(ctx: Context, name: String?, hardware: Boolean): String =
    listOfNotNull(ctx.getString(if (hardware) R.string.info_hardware else R.string.info_software), name).joinToString(" · ")

// ---- Audio ----

/** The bits of a sample, by Media3's encoding; null for a sound that isn't PCM. */
@OptIn(UnstableApi::class)
internal fun pcmBits(encoding: Int): Int? = when (encoding) {
    C.ENCODING_PCM_8BIT -> 8
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 32
    else -> null
}

/** The track's, then those of what is sent if they differ. Few files say the bits. */
internal fun samplingRow(ctx: Context, rate: Int, bits: Int?, sentRate: Int?, sentBits: Int?): Pair<String, String>? {
    if (rate <= 0) return null
    fun text(rate: Int, bits: Int?) = listOfNotNull(decimal(rate / 1000.0) + " kHz", bits?.let { "$it bit" }).joinToString(" · ")
    val differs = sentRate != null && sentRate > 0 && (sentRate != rate || bits != null && sentBits != null && sentBits != bits)
    return ctx.getString(R.string.info_sampling) to text(rate, bits) + if (differs) " → " + text(sentRate, sentBits) else ""
}

/** The channels by name, in Android's meaning for each count, as they are played ([stereoMix]); then those that go out if they differ. */
internal fun layoutRow(ctx: Context, channels: Int, sent: Int?): Pair<String, String>? {
    val track = LAYOUTS[channels] ?: return null
    return ctx.getString(R.string.info_layout) to track + if (sent != null && sent != channels) LAYOUTS[sent]?.let { " → $it" }.orEmpty() else ""
}

private val LAYOUTS = mapOf(
    1 to "C", 2 to "L R", 3 to "L R C", 4 to "L R Ls Rs", 5 to "L R C Ls Rs", 6 to "L R C LFE Ls Rs", 7 to "L R C LFE Cb Ls Rs", 8 to "L R C LFE Ls Rs Lb Rb",
)

// ---- File and network ----

/** Of an addon's only what it says: any part of its address can be a key. */
internal fun fileName(link: ResolvedLink): String? = (link.filename ?: if (link.addon != null) null else runCatching { URI(link.url).path.substringAfterLast('/') }.getOrNull())?.takeIf { it.isNotBlank() }

/** The host only: the full URL may carry a token. */
private fun host(link: ResolvedLink): String? = runCatching { URI(link.url).host }.getOrNull()

private fun addonOf(about: InfoAbout) = Addons.of(about.uri, Playback.secrets.addons)

/** The provider's name, or the server's; null for a loose link. */
private fun giver(about: InfoAbout): String? = about.link.network?.server?.name ?: when {
    about.uri.startsWith("nebula://") -> "Nebula"
    about.uri.startsWith("origin:") -> "Origin"
    Addons.isOne(about.uri) -> addonOf(about)?.manifest?.name
    else -> null
}

/** [ahead] seconds loaded, null if unknown. */
internal fun fileSection(
    ctx: Context, about: InfoAbout, container: String?, durationMs: Long, tracks: List<Pair<String, String>>, start: Pair<String, String>?, traffic: Traffic, ahead: Int?,
): InfoSection {
    val link = about.link
    val server = link.network?.server
    val reached = listOfNotNull(
        server?.protocol?.label, giver(about), if (server == null) link.via else null,
        // The host only (standard B959).
        if (Addons.isOne(about.uri)) addonOf(about)?.host else null,
        traffic.connections?.takeIf { it > 0 }?.let { countText(ctx, R.string.info_connections, it) },
        // Of what a service gives, which dies: not the user's own servers, nor Usenet, which has none.
        if (server != null || link.usenet != null || link.keptAs == null) null else ctx.getString(if (link.kept) R.string.info_link_kept else R.string.info_link_fresh),
    )
    return InfoSection(R.string.info_file, listOfNotNull(
        fileName(link)?.let { ctx.getString(R.string.info_file_name) to it },
        container?.let { ctx.getString(R.string.info_container) to it },
        traffic.fileBytes.takeIf { it > 0 }?.let { ctx.getString(R.string.info_size) to diskAmount(it) },
        durationMs.takeIf { it > 0 }?.let { ctx.getString(R.string.info_length) to formatPosition(it) },
        link.network?.changed?.let { ctx.getString(R.string.info_modified) to dayText(ctx, it * 1000) },
        *tracks.toTypedArray(),
        ctx.getString(R.string.info_source) to listOfNotNull(link.via, host(link)).joinToString(" · ").ifEmpty { "—" },
        reached.takeIf { it.isNotEmpty() }?.let { ctx.getString(R.string.info_reached) to it.joinToString(" · ") },
        start,
        *trafficRows(ctx, traffic, durationMs).toTypedArray(),
        ctx.getString(R.string.info_buffer) to (ahead?.let { ctx.getString(R.string.info_buffer_value, it) } ?: "—"),
        networkText(ctx)?.let { ctx.getString(R.string.info_network) to it },
    ))
}

/** The device's own link. Android doesn't tell a cable's speed, nor Wi-Fi's before 12, nor its signal before 10. */
private fun networkText(ctx: Context): String? {
    val manager = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
    val link = runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull() ?: return null
    if (link.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet"
    if (!link.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
    val speed = if (Build.VERSION.SDK_INT >= 31) (link.transportInfo as? WifiInfo)?.linkSpeed?.takeIf { it > 0 } else null
    val signal = if (Build.VERSION.SDK_INT >= 29) link.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED } else null
    return listOfNotNull("Wi-Fi", speed?.let { mbpsLabel(it.toDouble()) }, signal?.let { "$it dBm" }).joinToString(" · ")
}

// ---- Device ----

/** What is asked of the device while the panel is open. [processor] is told between two calls, a second apart. */
internal class DeviceFacts(private val ctx: Context) {
    /** Null until [look] is done. */
    var decoders: List<String>? = null
        private set

    suspend fun look() { decoders = withContext(Dispatchers.IO) { runCatching { hardwareDecoders() }.getOrDefault(emptyList()) } }

    private var cpuMs = Process.getElapsedCpuTime()
    private var atMs = SystemClock.elapsedRealtime()

    /** The app's share of one core since the last call, in %; null too soon. */
    fun processor(): Int? {
        val cpu = Process.getElapsedCpuTime()
        val at = SystemClock.elapsedRealtime()
        if (at - atMs < 500) return null
        return ((cpu - cpuMs) * 100 / (at - atMs)).toInt().also { cpuMs = cpu; atMs = at }
    }

    /** The app's memory that is in use, all kinds together. */
    fun memoryBytes(): Long? = runCatching { File("/proc/self/statm").readText().split(' ')[1].toLong() * Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrNull()?.takeIf { it > 0 }

    /** Which output is in use and, where it isn't the device's own, its name. */
    @OptIn(UnstableApi::class)
    fun soundOutput(): String? {
        val used = if (Build.VERSION.SDK_INT < 33) null else
            ctx.getSystemService(AudioManager::class.java).getAudioDevicesForAttributes(DeviceAnswers.FILM.platformAudioAttributes).firstOrNull()
        val kind = when (used?.type) {
            AudioDeviceInfo.TYPE_HDMI -> "HDMI"
            AudioDeviceInfo.TYPE_HDMI_ARC -> ctx.getString(R.string.info_out_arc)
            AudioDeviceInfo.TYPE_HDMI_EARC -> ctx.getString(R.string.info_out_earc)
            AudioDeviceInfo.TYPE_LINE_DIGITAL -> ctx.getString(R.string.info_out_optical)
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> ctx.getString(R.string.info_out_bluetooth)
            // Android's own name for it, in the device's language. A phone's speaker isn't a TV's.
            else -> if (used?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && isTv(ctx)) ctx.getString(R.string.info_out_tv) else ctx.getSystemService(MediaRouter::class.java)?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)?.getName(ctx)?.toString()
        }
        val name = used?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != Build.MODEL }
        return listOfNotNull(kind, name).distinct().joinToString(" · ").ifEmpty { null }
    }
}

private val codecList by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }

private fun MediaCodecInfo.hardware() = if (Build.VERSION.SDK_INT >= 29) isHardwareAccelerated else !softwareName(name)

/** Android's own decoders, all in software, and ours. */
private fun softwareName(name: String) = listOf("omx.google.", "c2.android.", "c2.google.").any { name.startsWith(it, ignoreCase = true) } || inAppDecoder(name)

internal fun hardwareDecoder(name: String): Boolean = codecList.firstOrNull { it.name == name }?.hardware() ?: !softwareName(name)

/** The formats some decoder in hardware takes, by name; Dolby Vision with its profiles. */
private fun hardwareDecoders(): List<String> {
    val profiles = DolbyVisionDevice.decoderProfiles().mapNotNull(DV_PROFILES::get).sorted()
    return codecList.filter { it.hardware() }.flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.distinct().sortedByDescending { it.startsWith("video/") }
        .filterNot { "secure" in it || it == "audio/raw" || it.startsWith("image/") }
        .map { if (it == "video/dolby-vision" && profiles.isNotEmpty()) "Dolby Vision (${profiles.joinToString(", ")})" else codecLongName(it) }.distinct()
}

private val DV_PROFILES = mapOf(
    MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheStn to 5, MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheDtb to 7,
    MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheSt to 8, MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvavSe to 9,
    MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvav110 to 10,
)

/** Main thread: Android's routes are only for it. */
internal fun deviceSection(ctx: Context, device: DeviceFacts): InfoSection {
    val none = ctx.getString(R.string.info_none)
    @Suppress("DEPRECATION")
    val hdrTypes = screen(ctx)?.hdrCapabilities?.supportedHdrTypes?.map {
        when (it) {
            Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
            Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
            Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
            Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
            else -> "#$it"
        }
    }.orEmpty()
    val hdmi = hdmiOutputs(ctx)
    return InfoSection(R.string.info_device, listOfNotNull(
        ctx.getString(R.string.info_model) to if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL else "${Build.MANUFACTURER} ${Build.MODEL}",
        ctx.getString(R.string.info_system) to "Android ${Build.VERSION.RELEASE}",
        ctx.getString(R.string.info_app) to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${ctx.getString(R.string.info_standard, BuildConfig.STANDARD)}",
        device.memoryBytes()?.let { ctx.getString(R.string.info_memory) to "${it shr 20} MB" },
        ctx.getString(R.string.info_processor) to (device.processor()?.let { "$it %" } ?: "—"),
        screen(ctx)?.mode?.let { ctx.getString(R.string.info_display) to modeText(it) },
        ctx.getString(R.string.info_display_hdr) to hdrTypes.joinToString(" · ").ifEmpty { none },
        device.soundOutput()?.let { ctx.getString(R.string.info_sound_output) to it },
        ctx.getString(R.string.info_hdmi_audio) to
            hdmiFormats(ctx).joinToString(" · ").ifEmpty { none } + (hdmiMaxChannels(hdmi)?.let { " · " + countText(ctx, R.string.info_channels_max, it) } ?: ""),
        device.decoders?.let { ctx.getString(R.string.info_decoders) to it.joinToString(" · ").ifEmpty { none } },
    ))
}
