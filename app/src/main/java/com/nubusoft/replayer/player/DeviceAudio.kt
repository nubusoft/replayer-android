// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.util.Log
import java.nio.ByteBuffer
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import com.nubusoft.replayer.data.Playback
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * How much of each channel, in Android's order for [channels] of them, goes to the left and to the right (standard B643): the centre
 * and the ones behind at −3 dB (ITU-R BS.775), the bass channel at −6 dB. What passes full scale is [PeakLimiter]'s.
 */
@UnstableApi
internal fun stereoMix(channels: Int): ChannelMixingMatrix {
    val side = 0.7071f
    val left = 1f to 0f
    val right = 0f to 1f
    val both = side to side
    val bass = 0.5f to 0.5f
    val behindLeft = side to 0f
    val behindRight = 0f to side
    val each = when (channels) {
        1 -> listOf(1f to 1f)
        2 -> listOf(left, right)
        3 -> listOf(left, right, both)
        4 -> listOf(left, right, behindLeft, behindRight)
        5 -> listOf(left, right, both, behindLeft, behindRight)
        6 -> listOf(left, right, both, bass, behindLeft, behindRight)
        7 -> listOf(left, right, both, bass, 0.5f to 0.5f, behindLeft, behindRight)
        8 -> listOf(left, right, both, bass, behindLeft, behindRight, behindLeft, behindRight)
        else -> throw IllegalArgumentException("$channels channels")
    }
    return ChannelMixingMatrix(channels, 2, each.flatMap { listOf(it.first, it.second) }.toFloatArray())
}

/** Holds loud moments at full scale without turning the rest down: down at once, and back up over [RELEASE_S]. */
internal class PeakLimiter(sampleRate: Int) {
    private val back = 1 - exp(-1 / (RELEASE_S * sampleRate))
    private var gain = 1f

    /** What to multiply a moment by, whose loudest channel is [peak] (1: full scale). */
    fun gain(peak: Float): Float {
        gain += (1 - gain) * back
        if (peak * gain > 1) gain = 1 / peak
        return gain
    }

    private companion object {
        /** As FFmpeg's `alimiter`. */
        const val RELEASE_S = 0.05f
    }
}

/** [stereoMix] with its limiter: Media3's own mixer cuts what doesn't fit. While [on]: read on each configure. */
@UnstableApi
internal class StereoMixer(var on: Boolean = true) : BaseAudioProcessor() {
    private var mix = stereoMix(2)
    private var limiter = PeakLimiter(48_000)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (!on) return AudioProcessor.AudioFormat.NOT_SET
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..8) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return if (inputAudioFormat.channelCount == 2) AudioProcessor.AudioFormat.NOT_SET else AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_16BIT)
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        if (!isActive) return
        mix = stereoMix(inputAudioFormat.channelCount)
        limiter = PeakLimiter(inputAudioFormat.sampleRate)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        val out = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame)
        repeat(frames) {
            var left = 0f
            var right = 0f
            for (c in 0 until inputAudioFormat.channelCount) {
                val sample = inputBuffer.getShort() / FULL
                left += sample * mix.getMixingCoefficient(c, 0)
                right += sample * mix.getMixingCoefficient(c, 1)
            }
            val gain = limiter.gain(maxOf(abs(left), abs(right)))
            out.putShort((left * gain * FULL).roundToInt().toShort())
            out.putShort((right * gain * FULL).roundToInt().toShort())
        }
        out.flip()
    }

    private companion object { const val FULL = 32767f }
}

/** Takes nothing but decoded sound, so nothing goes out as Dolby or DTS. */
@UnstableApi
private class StereoSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatSupport(format: Format) =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format) else AudioSink.SINK_FORMAT_UNSUPPORTED
}

/** What the audio output receives now, for the info panel and the audio menu. */
data class AudioRoute(
    val input: Format, val bitstream: Boolean,
    /** What [input], decoded, goes on as in 5.1; null as it is ([SurroundConverter]). */
    val converted: String? = null,
    /** Whether the app mixes it down to stereo ([StereoMixer]). */
    val mixed: Boolean = false,
)

/**
 * Renderers with the FFmpeg audio decoder after the platform ones, and an audio output that goes by what the device last
 * said it takes ([DeviceAnswers]).
 */
@UnstableApi
class ReplayerRenderersFactory(
    context: Context, private val styled: StyledSubtitles? = null,
    /** Everything goes out decoded and in two channels: the TV and the sound bar are never told of a format. */
    private val stereo: Boolean = false,
) : DefaultRenderersFactory(context) {
    /** Updated from the playback thread; read by the UI. */
    val route = mutableStateOf<AudioRoute?>(null)

    /** Read on the playback thread each time tracks are chosen; after changing it, choose them again. */
    @Volatile var decoding = AudioDecoding.AUTO

    /** The volume boost, for the sound that the app encodes: nothing after it can act on that. */
    @Volatile var boost = 1f

    /** The decoded sound on its way to the output; it measures nothing on a track that goes out untouched. */
    val meter = SoundMeter()

    val record = DecoderRecord.of(context)

    /** Called on the playback thread: the decoder gives sound ([atUs] after it started), or has only given silence. */
    @Volatile var onSound: (heard: Boolean, atUs: Long) -> Unit = { _, _ -> }

    init {
        // Asked only for tracks that don't go out untouched.
        setMediaCodecSelector { mime, secure, tunneling ->
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
            if (!MimeTypes.isAudio(mime)) all
            else FfmpegLibrary.supportsFormat(mime).let { inApp -> all.filterNot { skipDecoder(decoding, mime, it.name, inApp, record.silent(it.name, mime)) } }
        }
        setEnableDecoderFallback(true)
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    }

    /** Subtitle delay in ms (> 0 shows them later); read on the playback thread. */
    @Volatile var subtitleDelayMs: Int = 0

    override fun buildTextRenderers(
        context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: android.os.Looper,
        extensionRendererMode: Int, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
    ) {
        super.buildTextRenderers(context, UsersStyleOutput(output), outputLooper, extensionRendererMode, out)
        out.indices.filter { out[it] is androidx.media3.exoplayer.text.TextRenderer }.forEach { out[it] = DelayedTextRenderer(out[it]) { subtitleDelayMs } }
        styled?.let { out += DelayedTextRenderer(it.renderer()) { subtitleDelayMs } }
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
        val sink = DefaultAudioSink.Builder(context).setAudioOutputProvider(KnownOutputProvider(Playback.device))
        if (stereo) return StereoSink(sink.setAudioProcessors(arrayOf(StereoMixer())).build())
        val mixer = StereoMixer(on = false)
        val device = sink.setAudioProcessors(arrayOf(mixer)).setEnableFloatOutput(enableFloatOutput).setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams).build()
        return RouteSink(SurroundConverter(
            device,
            wanted = { decoding != AudioDecoding.SOFTWARE && Playback.device.sound.get().stereoPcm },
            told = { converted, mixed -> route.value = route.value?.copy(converted = converted, mixed = mixed) },
            boost = { boost },
            mixer = mixer,
            stereo = { Playback.device.sound.get().twoChannels },
        ))
    }

    private inner class RouteSink(sink: AudioSink) : ForwardingAudioSink(sink) {
        // The sink only knows Media3's own provider.
        override fun getAudioCapabilities() = Playback.device.sound.get().capabilities

        override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatSupport(format: Format): Int {
            if (decoding == AudioDecoding.SOFTWARE && format.sampleMimeType?.let { it != MimeTypes.AUDIO_RAW && FfmpegLibrary.supportsFormat(it) } == true) {
                return AudioSink.SINK_FORMAT_UNSUPPORTED
            }
            return super.getFormatSupport(format)
        }

        /** Set on each configure for an encoded input: log the first bytes of what really reaches the output. */
        private var headerPending: String? = null

        private var pcm: Format? = null
        private var measuredUs = C.TIME_UNSET
        private var told: Boolean? = null

        /** The sink is handed the same buffer until it takes it whole: measured once. */
        private fun measure(buffer: ByteBuffer, timeUs: Long) {
            val f = pcm ?: return
            if (timeUs == measuredUs || !buffer.hasRemaining()) return
            measuredUs = timeUs
            val float = f.pcmEncoding == C.ENCODING_PCM_FLOAT
            val frames = buffer.remaining() / ((if (float) 4 else 2) * f.channelCount.coerceAtLeast(1))
            meter.add(peakLevel(buffer, float), frames * 1_000_000L / f.sampleRate.coerceAtLeast(1))
            val heard = if (meter.silentUs == 0L) true else if (meter.silentUs >= SoundMeter.BROKEN_AFTER_US) false else return
            if (told == null || (heard && told == false)) { told = heard; onSound(heard, meter.totalUs) }
        }

        override fun flush() { measuredUs = C.TIME_UNSET; super.flush() }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            headerPending?.let { mime ->
                if (buffer.remaining() > 0) {
                    headerPending = null
                    val hex = (0 until minOf(16, buffer.remaining())).joinToString("") { "%02x".format(buffer.get(buffer.position() + it)) }
                    Log.i("replayer.audio", "first $mime frame to the output: $hex (${buffer.remaining()} bytes)")
                }
            }
            measure(buffer, presentationTimeUs)
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }

        override fun configure(config: AudioSink.AudioSinkConfig) {
            headerPending = config.format.sampleMimeType?.takeIf { it != MimeTypes.AUDIO_RAW }
            route.value = AudioRoute(config.format, bitstream = config.format.sampleMimeType != MimeTypes.AUDIO_RAW)
            meter.reset(); measuredUs = C.TIME_UNSET; told = null
            pcm = config.format.takeIf { it.pcmEncoding == C.ENCODING_PCM_16BIT || it.pcmEncoding == C.ENCODING_PCM_FLOAT }
            super.configure(config)
        }
    }
}
