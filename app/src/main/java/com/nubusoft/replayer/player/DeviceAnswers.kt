// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Display
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioCapabilitiesReceiver
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatConfig
import androidx.media3.exoplayer.audio.AudioOutputProvider.FormatSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.extractor.DtsUtil
import java.nio.ByteBuffer
import java.util.Optional
import java.util.concurrent.CopyOnWriteArrayList

/** What was last answered to [ask]: asked the first time it is needed, and then only [again]. */
internal class Answer<T : Any>(private val ask: () -> T) {
    @Volatile private var last: T? = null

    /** Without asking. */
    val known: T? get() = last

    fun get(): T = last ?: synchronized(this) { last ?: again() }

    @Synchronized fun again(): T = ask().also { last = it }
}

/**
 * The one place that holds what this device said of itself and of what is connected to it (standard B640): asked when the app
 * opens and when the system says that the output changed, never before each film.
 */
@UnstableApi
internal class DeviceAnswers(askSound: () -> SoundOutput, askHdr: () -> Set<Int>, askDolbyVision: () -> Set<Int>) {
    constructor(context: Context) : this({ SoundOutput.ask(context) }, { screenHdr(context) }, DolbyVisionDevice::decoderProfiles)

    val sound = Answer(askSound)

    /** The screen's `Display.HdrCapabilities.HDR_TYPE_…`. */
    val hdr = Answer(askHdr)
    private val decoders = Answer(askDolbyVision)

    val dolbyVision: DolbyVisionDevice get() = DolbyVisionDevice.of(decoders.get(), hdr.get())

    private val onSound = CopyOnWriteArrayList<() -> Unit>()

    /** Calls [changed] on a thread of its own after each new answer about the sound. */
    fun follow(changed: () -> Unit) { onSound += changed }
    fun unfollow(changed: () -> Unit) { onSound -= changed }

    fun soundChanged() {
        sound.again()
        onSound.forEach { it() }
    }

    /** Asks now, off the main thread, and again at each change for as long as the app lives. */
    fun listen(context: Context) {
        val handler = Handler(HandlerThread("replayer.device").apply { start() }.looper)
        // A device that fails to answer leaves the last answer, or is asked by whoever needs it.
        fun ask(what: () -> Unit) { runCatching(what).onFailure { Log.w(TAG, "no answer: ${it.javaClass.simpleName}") } }
        handler.post {
            // Media3's: the system's audio devices, the HDMI audio plug and, on the makers that have it, the surround sound setting.
            ask { AudioCapabilitiesReceiver(context, { ask(::soundChanged) }, FILM, null).register() }
            ask { sound.again() }
            // The receiver is silent about one that takes the same formats and another number of channels.
            context.getSystemService(AudioManager::class.java).registerAudioDeviceCallback(object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) = look()
                override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) = look()
                private fun look() = ask { if (SoundOutput.twoChannels(context) != sound.known?.twoChannels) soundChanged() }
            }, handler)
            ask {
                context.getSystemService(DisplayManager::class.java).registerDisplayListener(object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) = ask { hdr.again() }
                    override fun onDisplayRemoved(displayId: Int) = ask { hdr.again() }
                    override fun onDisplayChanged(displayId: Int) = ask { hdr.again() }
                }, handler)
            }
            ask { hdr.again() }
            ask { decoders.get() }
        }
    }

    internal companion object {
        const val TAG = "replayer.device"
        val FILM: AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()

        private fun screenHdr(context: Context): Set<Int> {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            @Suppress("DEPRECATION")
            return display?.hdrCapabilities?.supportedHdrTypes?.toSet().orEmpty()
        }
    }
}

/** What the audio output takes untouched, for each format and number of channels. */
@UnstableApi
internal class SoundOutput(
    val capabilities: AudioCapabilities,
    /**
     * Whether DTS and DTS-HD go out as they are. Without it every DTS is decoded in the app (FFmpeg) to multichannel PCM, whatever the
     * device says of plain DTS. E.g. a TV box whose HAL refuses DTS, and Android's S/PDIF wrapper only fits DTS frames up to
     * 2040 bytes, so full-rate DTS (1536 kbps, 2048-byte frames) and DTS-HD can't go out at all. FFmpeg also decodes DTS-HD MA losslessly.
     */
    val dtsHd: Boolean,
    /** Decoded surround comes out in two channels: it goes by an optical link, or what is on the HDMI takes no more of them as PCM ([takesOnlyStereo]). */
    val stereoPcm: Boolean = false,
    /** How many channels it says it takes as PCM: 2, 6 or 8; 2 if it doesn't say. */
    val pcmChannels: Int = 2,
    /** Whatever it is, only two channels of decoded sound come out, so the app mixes (standard B643): [stereoPcm], a phone's speakers, headphones ([takesTwo]). */
    val twoChannels: Boolean = stereoPcm,
) {
    /** Kept because some answers (E-AC-3 JOC before Android 13) are a question to the device each time. */
    private val answers = HashMap<List<Any?>, Optional<android.util.Pair<Int, Int>>>()

    /** The encoding and channel mask with which [format] goes out untouched, or null if it doesn't. */
    fun untouched(format: Format): android.util.Pair<Int, Int>? {
        val mime = format.sampleMimeType
        if (mime == null || mime == MimeTypes.AUDIO_RAW || (mime in DTS && !dtsHd)) return null
        return synchronized(answers) {
            answers.getOrPut(listOf(mime, format.codecs, format.channelCount, format.channelMask, format.sampleRate)) {
                Optional.ofNullable(capabilities.getEncodingAndChannelConfigForPassthrough(format, DeviceAnswers.FILM))
            }
        }.orElse(null)
    }

    companion object {
        private val DTS = setOf(MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_DTS_X)

        fun ask(context: Context): SoundOutput {
            val stereo = stereoPcm(context)
            val output = SoundOutput(
                AudioCapabilities.getCapabilities(context, DeviceAnswers.FILM, null, emptyList()), direct(AudioFormat.ENCODING_DTS_HD, AudioFormat.CHANNEL_OUT_STEREO),
                stereo, pcmChannels(context), stereo || takesTwo(context),
            )
            Log.i("replayer.audio", "DTS untouched: ${output.dtsHd}, only stereo as PCM: ${output.stereoPcm}, two channels: ${output.twoChannels}, PCM channels: ${output.pcmChannels}, ${output.capabilities}, HDMI takes: ${hdmiFormats(context)}")
            // The answers that would otherwise wait for the first film: how many channels of JOC, as every film has it.
            output.untouched(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC).setChannelCount(6).setSampleRate(48_000).build())
            return output
        }

        @Suppress("DEPRECATION") // getDirectPlaybackSupport (API 33) answers the same question.
        private fun direct(encoding: Int, channels: Int): Boolean = android.os.Build.VERSION.SDK_INT >= 29 && runCatching {
            AudioTrack.isDirectPlaybackSupported(
                AudioFormat.Builder().setEncoding(encoding).setSampleRate(48_000)
                    .setChannelMask(channels).build(),
                DeviceAnswers.FILM.platformAudioAttributes,
            )
        }.getOrDefault(false)

        private fun stereoPcm(context: Context): Boolean {
            if (optical(context)) return true
            return takesOnlyStereo(mostPcm(context), direct(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_5POINT1))
        }

        fun twoChannels(context: Context): Boolean = stereoPcm(context) || takesTwo(context)

        private fun takesTwo(context: Context): Boolean {
            val manager = context.getSystemService(AudioManager::class.java)
            // Which one is in use, only since Android 13: before, all that are there.
            val outputs = if (android.os.Build.VERSION.SDK_INT >= 33) manager.getAudioDevicesForAttributes(DeviceAnswers.FILM.platformAudioAttributes)
                else manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
            return takesTwo(outputs.map { it.type to it.channelCounts.toList() }, direct(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_5POINT1) || spatial(manager))
        }

        /** Android makes surround sound around whoever listens by headphones, if it is given all of it. */
        private fun spatial(manager: AudioManager): Boolean = android.os.Build.VERSION.SDK_INT >= 32 && manager.spatializer.run {
            isAvailable && isEnabled && canBeSpatialized(
                DeviceAnswers.FILM.platformAudioAttributes,
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1).build(),
            )
        }

        private fun pcmChannels(context: Context): Int = if (optical(context)) 2 else
            pcmChannels(mostPcm(context), direct(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_5POINT1), direct(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND))

        /** An optical link has no room for more than two. A box with both says which one is in use only since Android 13. */
        private fun optical(context: Context): Boolean {
            val manager = context.getSystemService(AudioManager::class.java)
            val optical = if (android.os.Build.VERSION.SDK_INT >= 33) manager.getAudioDevicesForAttributes(DeviceAnswers.FILM.platformAudioAttributes)
                else if (hdmiOutputs(context).isEmpty()) manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() else emptyList()
            return optical.any { it.type == AudioDeviceInfo.TYPE_LINE_DIGITAL }
        }

        private fun mostPcm(context: Context): Int? {
            val hdmi = hdmiOutputs(context)
            // Since Android 12 it says what it takes for each encoding; the channels of them all are also those of its Dolby.
            val pcm = if (android.os.Build.VERSION.SDK_INT < 31) emptyList() else hdmi.flatMap { it.audioProfiles }
                .filter { it.format in PCM }.flatMap { it.channelMasks.toList() }.map(Integer::bitCount)
            return pcm.maxOrNull() ?: hdmiMaxChannels(hdmi)
        }

        private val PCM = setOf(
            AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT,
        )
    }
}

/** By the most channels HDMI says it takes as PCM, null if it doesn't say, and whether Android says 5.1 goes out as it is. Only a plain no counts. */
internal fun takesOnlyStereo(most: Int?, surround: Boolean) = most != null && most <= 2 && !surround

/**
 * Whether two channels are all that [outputs] have, each with its type and how many channels it says it takes (none: it doesn't say).
 * [surround]: Android has a use for 5.1. HDMI is [takesOnlyStereo]'s; what may have more and doesn't say is left to Android.
 */
internal fun takesTwo(outputs: List<Pair<Int, List<Int>>>, surround: Boolean): Boolean = !surround && outputs.isNotEmpty() && outputs.none { (type, channels) ->
    type in MAY_BE_WIDE && (channels.isEmpty() || type !in USB) || channels.any { it > 2 }
}

private val USB = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_HEADSET)
private val MAY_BE_WIDE = USB + setOf(
    AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_IP, AudioDeviceInfo.TYPE_BUS,
)

/** 8, 6 or 2: [most], what HDMI says, null if nothing, or what Android says goes out as it is in 5.1 and in 7.1. */
internal fun pcmChannels(most: Int?, five: Boolean, seven: Boolean): Int = when {
    seven || most != null && most >= 8 -> 8
    five || most != null && most >= 6 -> 6
    else -> 2
}

/**
 * Media3's audio output, told by [device] what goes out untouched: on its own it asks the hardware in every playback. One per sink,
 * used on its playback thread. A change while playing makes the player choose again, as Media3's own does.
 */
@UnstableApi
internal class KnownOutputProvider(private val device: DeviceAnswers) : ForwardingAudioOutputProvider(
    // Without a context it asks nothing, and by itself takes only decoded sound. The app never offloads.
    AudioTrackAudioOutputProvider.Builder(null).setAudioOffloadSupportProvider { _, _ -> AudioOffloadSupport.DEFAULT_UNSUPPORTED }.build(),
) {
    private val listeners = CopyOnWriteArrayList<AudioOutputProvider.Listener>()
    private var thread: Handler? = null
    private var known: SoundOutput? = null

    /** The output died while it played: only decoded sound until the next change, as whatever took the rest may be gone. */
    private var lost = false

    private val changed: () -> Unit = {
        thread?.post {
            known = device.sound.get()
            lost = false
            tell()
        }
    }

    private fun tell() = listeners.forEach { it.onFormatSupportChanged() }

    private fun untouched(format: Format): android.util.Pair<Int, Int>? {
        if (thread == null) {
            thread = Handler(checkNotNull(Looper.myLooper()))
            device.follow(changed)
        }
        val now = known ?: device.sound.get().also { known = it }
        return if (lost) null else now.untouched(format)
    }

    override fun getFormatSupport(formatConfig: FormatConfig): FormatSupport {
        val support = super.getFormatSupport(formatConfig)
        return if (untouched(formatConfig.format) == null) support
            else support.buildUpon().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()
    }

    override fun getOutputConfig(formatConfig: FormatConfig): OutputConfig {
        val format = formatConfig.format
        // Decoded sound, or nothing: then it is refused there.
        val (encoding, channels) = untouched(format)?.let { it.first to it.second } ?: return super.getOutputConfig(formatConfig)
        val size = formatConfig.preferredBufferSize.takeIf { it != C.LENGTH_UNSET } ?: run {
            val least = AudioTrack.getMinBufferSize(format.sampleRate, channels, encoding)
            if (least <= 0) throw AudioOutputProvider.ConfigurationException("No buffer for: $format")
            val rate = if (format.sampleMimeType == MimeTypes.AUDIO_DTS_EXPRESS && format.bitrate == Format.NO_VALUE) DtsUtil.DTS_EXPRESS_MAX_RATE_BITS_PER_SECOND else format.bitrate
            DefaultAudioSink.AudioTrackBufferSizeProvider.DEFAULT.getBufferSizeInBytes(
                least, encoding, DefaultAudioSink.OUTPUT_MODE_PASSTHROUGH, 1, format.sampleRate, rate,
                if (formatConfig.enablePlaybackParameters) DefaultAudioSink.MAX_PLAYBACK_SPEED.toDouble() else 1.0,
            )
        }
        return OutputConfig.Builder().setSampleRate(format.sampleRate).setChannelMask(channels).setEncoding(encoding).setBufferSize(size)
            .setAudioSessionId(formatConfig.audioSessionId).setAudioAttributes(formatConfig.audioAttributes)
            .setIsTunneling(formatConfig.enableTunneling).setUsePlaybackParameters(formatConfig.enablePlaybackParameters)
            .setVirtualDeviceId(formatConfig.virtualDeviceId).build()
    }

    override fun getAudioOutput(config: OutputConfig): AudioOutput = object : ForwardingAudioOutput(super.getAudioOutput(config)) {
        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean = try {
            super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        } catch (e: AudioOutput.WriteException) {
            if (e.isRecoverable) { lost = true; tell() }
            throw e
        }
    }

    override fun addListener(listener: AudioOutputProvider.Listener) { listeners += listener }
    override fun removeListener(listener: AudioOutputProvider.Listener) { listeners -= listener }

    override fun release() {
        device.unfollow(changed)
        listeners.clear()
        super.release()
    }
}
