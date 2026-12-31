// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Makes Dolby Digital Plus, or Dolby Digital, out of 5.1. Used on one thread at a time. */
internal interface SurroundEncoder {
    /** Takes [frames] of interleaved float; the size of the frame of the codec put in [out], 0 if there is none yet, -1 if it failed. */
    fun encode(block: ByteBuffer, frames: Int, out: ByteBuffer): Int
    fun close()
}

/** FFmpeg's encoder (native/ffmpeg/ddp.c). It isn't there before Android 8, as MPV isn't. */
internal object DolbyEncoder {
    private val loaded by lazy {
        runCatching { System.loadLibrary("replayer_ddp") }.onFailure { Log.w("replayer.audio", "no Dolby encoder on this device: $it") }.isSuccess
    }

    /** [plus]: Dolby Digital Plus. */
    fun make(plus: Boolean, rate: Int, outRate: Int): SurroundEncoder? {
        val handle = if (loaded) open(plus, rate, outRate, DDP_BIT_RATE) else 0
        if (handle == 0L) return null
        return object : SurroundEncoder {
            override fun encode(block: ByteBuffer, frames: Int, out: ByteBuffer) = encode(handle, block, frames, out)
            override fun close() = close(handle)
        }
    }

    private external fun open(plus: Boolean, rate: Int, outRate: Int, bitRate: Int): Long
    private external fun encode(handle: Long, block: ByteBuffer, frames: Int, out: ByteBuffer): Int
    private external fun close(handle: Long)
}

/** What Dolby Digital has at the most, and what every device that takes either codec takes. */
private const val DDP_BIT_RATE = 640_000
/** Samples in a frame of either codec, and how many of them late its sound comes out. */
private const val DDP_FRAME = 1536
private const val DDP_DELAY = 256
/** As long as a frame of the codec can be. */
private const val DDP_MAX_BYTES = 4096

/** The rate it goes out at: both codecs have only three. */
internal fun ddpRate(rate: Int): Int = when {
    rate == 32_000 || rate == 44_100 -> rate
    rate % 44_100 == 0 -> 44_100
    else -> 48_000
}

@UnstableApi
internal fun dolbyFormat(mime: String, rate: Int): Format = Format.Builder().setSampleMimeType(mime).setChannelCount(6)
    .setSampleRate(ddpRate(rate)).setAverageBitrate(DDP_BIT_RATE).build()

/**
 * How much of each of [channels], in Android's order, goes to each of 5.1 (left, right, centre, bass, surrounds), one row for each
 * of 5.1. 7.1 as FFmpeg folds it: the sides whole and the back at −3 dB into them; a single back centre at −3 dB into both.
 */
internal fun surroundMix(channels: Int): Array<FloatArray> {
    fun of(vararg from: Int) = FloatArray(channels) { if (it in from) 1f else 0f }
    val none = of()
    fun back(side: Int, back: Int) = of(side).also { it[back] = 0.7071f }
    return when (channels) {
        3 -> arrayOf(of(0), of(1), of(2), none, none, none)
        4 -> arrayOf(of(0), of(1), none, none, of(2), of(3))
        5 -> arrayOf(of(0), of(1), of(2), none, of(3), of(4))
        6 -> Array(6) { of(it) }
        7 -> arrayOf(of(0), of(1), of(2), of(3), back(5, 4), back(6, 4))
        8 -> arrayOf(of(0), of(1), of(2), of(3), back(6, 4), back(7, 5))
        else -> throw IllegalArgumentException("$channels channels")
    }
}

/**
 * Standard B642's steps between surround as PCM and stereo: while [wanted], decoded surround goes on to [sink] as Dolby Digital Plus 5.1,
 * or as Dolby Digital 5.1 if it only takes that. What can't be converted, or fails, goes as PCM: through [mixer], which is before [sink]'s
 * output, while that takes only [stereo] (B643). The [boost] (1: none) and the speed act
 * on the sound before it is encoded, so [sink] plays at 1 and its clock isn't the film's: [parts] says which moment of the film each of
 * its own is. [told] the format it converts to, null for none, and whether it is mixed, on each change.
 */
@UnstableApi
internal class SurroundConverter(
    sink: AudioSink,
    private val wanted: () -> Boolean,
    private val told: (converted: String?, mixed: Boolean) -> Unit,
    private val boost: () -> Float = { 1f },
    private val mixer: StereoMixer = StereoMixer(on = false),
    private val stereo: () -> Boolean = { false },
    private val encoder: (plus: Boolean, rate: Int, outRate: Int) -> SurroundEncoder? = DolbyEncoder::make,
) : ForwardingAudioSink(sink) {
    private var config: AudioSink.AudioSinkConfig? = null
    /** The format it converts to. */
    private var dolby: String? = null
    private var failed = false
    private var playback = PlaybackParameters.DEFAULT

    private var conversion: Conversion? = null
    /** How much of the start of a track isn't sound of it (an AAC's), as Media3 cuts it: once, not after a jump. */
    private var trim = 0
    /** Converted and not yet taken whole by the sink. The buffer it came from isn't given back until it is, so there is never one between two buffers. */
    private var waiting: ByteBuffer? = null
    private var waitingUs = 0L
    /** The buffer that was taken in part. */
    private var current: ByteBuffer? = null

    /** From [outUs] of the sink's clock on it plays the film from [filmUs], at [speed]: 1 if the sink itself sees to it, or nobody. */
    private class Part(val outUs: Long, val filmUs: Long, val speed: Float, val converted: Boolean)
    /** Since the last seek; empty while both clocks are the same. */
    private val parts = ArrayDeque<Part>()
    /** Where in the film the last conversion ended. */
    private var endUs = 0L

    /** When in the sink's clock what is at [filmUs] comes, after all it was given. */
    private fun outUs(filmUs: Long): Long {
        val last = parts.lastOrNull() ?: return filmUs
        if (!last.converted) return last.outUs + filmUs - last.filmUs
        return last.outUs + ((endUs - last.filmUs) / last.speed).toLong() + filmUs - endUs
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val out = super.getCurrentPositionUs(sourceEnded)
        if (out == AudioSink.CURRENT_POSITION_NOT_SET) return out
        while (parts.size > 1 && parts[1].outUs <= out) parts.removeFirst()
        val part = parts.firstOrNull()?.takeIf { it.outUs <= out } ?: return out
        return part.filmUs + ((out - part.outUs) * part.speed).toLong()
    }

    /** What it would convert to now. */
    private fun target(): String? {
        val c = config ?: return null
        val f = c.format
        if (failed || f.sampleMimeType != MimeTypes.AUDIO_RAW || f.channelCount !in 3..8 || f.pcmEncoding !in ENCODINGS || c.outputChannelMapping != null || !wanted()) return null
        return DOLBY.firstOrNull { getFormatSupport(dolbyFormat(it, f.sampleRate)) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY }
    }

    private fun mixes(to: String?): Boolean =
        to == null && config?.format?.let { it.sampleMimeType == MimeTypes.AUDIO_RAW && it.channelCount in 3..8 } == true && stereo()

    override fun configure(config: AudioSink.AudioSinkConfig) {
        this.config = config
        trim = config.format.encoderDelay
        choose()
    }

    /** Between two buffers only. */
    private fun choose() {
        val c = config ?: return
        drop()
        val before = dolby
        val to = target()
        dolby = to
        mixer.on = mixes(to)
        if (to != null) try {
            super.configure(AudioSink.AudioSinkConfig.Builder(dolbyFormat(to, c.format.sampleRate)).setTimeline(c.timeline).setMediaPeriodId(c.mediaPeriodId).build())
        } catch (e: AudioSink.ConfigurationException) {
            return giveUp(e)
        } else super.configure(c)
        if ((before == null) != (to == null)) super.setPlaybackParameters(if (to != null) PlaybackParameters.DEFAULT else playback)
        told(to, mixer.on)
    }

    private fun giveUp(why: Any) {
        Log.w("replayer.audio", "surround isn't converted: $why")
        failed = true
        choose()
    }

    private fun drop() {
        end()
        waiting = null
        current = null
    }

    private fun end() {
        conversion?.let { endUs = it.nextUs; it.close() }
        conversion = null
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (buffer !== current) {
            val to = target()
            if (to != dolby || mixes(to) != mixer.on) choose()
            conversion?.let { if (abs(presentationTimeUs - it.nextUs) > JUMP_US) drop() }
            current = buffer
        }
        while (dolby != null && push()) {
            if (conversion == null && !buffer.hasRemaining()) { current = null; return true }
            val c = conversion ?: start(presentationTimeUs)
            if (c == null) giveUp("no encoder")
            else if (!c.take(buffer)) giveUp("the encoder failed")
            else if (waiting == null) { current = null; return true }
        }
        if (dolby != null) return false
        current = buffer
        if (parts.lastOrNull()?.converted == true) parts += Part(outUs(presentationTimeUs), presentationTimeUs, 1f, converted = false)
        return super.handleBuffer(buffer, outUs(presentationTimeUs), encodedAccessUnitCount).also { if (it) current = null }
    }

    private fun start(filmUs: Long): Conversion? {
        val f = config!!.format
        val made = encoder(dolby == MimeTypes.AUDIO_E_AC3, f.sampleRate, ddpRate(f.sampleRate)) ?: return null
        return Conversion(f, made, outUs(filmUs), filmUs, trim).also { conversion = it; trim = 0 }
    }

    /** True with nothing left to give the sink; not once it goes on as PCM. */
    private fun push(): Boolean {
        val packet = waiting ?: return true
        try {
            if (super.handleBuffer(packet, waitingUs, 1)) waiting = null
        } catch (e: AudioSink.InitializationException) {
            super.flush()
            parts.clear()
            conversion?.close()
            conversion = null
            giveUp(e)
        }
        return dolby != null && waiting == null
    }

    // Called until it has ended.
    override fun playToEndOfStream() {
        while (dolby != null && push()) {
            val c = conversion ?: break
            if (!c.finish()) giveUp("the encoder failed") else if (waiting == null) end()
        }
        if (dolby == null || waiting == null) super.playToEndOfStream()
    }

    override fun isEnded() = waiting == null && conversion == null && super.isEnded()
    override fun hasPendingData() = waiting != null || super.hasPendingData()

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        playback = playbackParameters
        if (dolby == null) super.setPlaybackParameters(playbackParameters)
    }
    override fun getPlaybackParameters(): PlaybackParameters = if (dolby == null) super.getPlaybackParameters() else playback

    // What the sink has whole is still played, but the next buffer doesn't follow it.
    override fun handleDiscontinuity() { if (waiting == null) drop(); super.handleDiscontinuity() }
    override fun flush() { drop(); parts.clear(); super.flush() }
    override fun reset() { drop(); parts.clear(); super.reset() }
    override fun release() { drop(); super.release() }

    /** One stretch of sound without jumps, from [filmUs], which comes at [startUs] of the sink's clock. */
    private inner class Conversion(
        private val format: Format, private val encoder: SurroundEncoder, private val startUs: Long, private val filmUs: Long, private var trim: Int,
    ) {
        private val rate = format.sampleRate
        private val outRate = ddpRate(rate)
        private val mix = surroundMix(format.channelCount)
        private val limiter = PeakLimiter(rate)
        private val sampleBytes = when (format.pcmEncoding) { C.ENCODING_PCM_16BIT -> 2; C.ENCODING_PCM_24BIT -> 3; else -> 4 }
        private val frameBytes = sampleBytes * format.channelCount
        private val blockFrames = (DDP_FRAME.toLong() * rate / outRate).toInt()
        /** In 5.1, on its way to the encoder: some just mixed, what of it is ready for [block], and what one frame of the codec takes. */
        private val mixed = ByteBuffer.allocateDirect(blockFrames * FRAME).order(ByteOrder.nativeOrder())
        private var ready: ByteBuffer = mixed.duplicate().apply { limit(0) }
        private val block = ByteBuffer.allocateDirect(blockFrames * FRAME).order(ByteOrder.nativeOrder())
        private val packet = ByteBuffer.allocateDirect(DDP_MAX_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        private val moment = FloatArray(6)
        private val samples = FloatArray(format.channelCount)
        private var taken = 0L
        private var given = 0L
        private var packets = 0L

        /** Null at the speed and pitch of the film. */
        private var stretch: SonicAudioProcessor? = null
        private var at = PlaybackParameters.DEFAULT
        /** [stretch] was told that no more comes. */
        private var closing = false

        init { follow() }

        /** When the next buffer should be, if nothing is missing. */
        val nextUs get() = filmUs + taken * 1_000_000 / rate

        /** Goes on at the speed that is asked for, with nothing left inside from the one before. */
        private fun follow() {
            at = playback
            closing = false
            stretch = if (at.speed == 1f && at.pitch == 1f) null else SonicAudioProcessor().apply {
                setSpeed(at.speed)
                setPitch(at.pitch)
                configure(AudioProcessor.AudioFormat(rate, 6, C.ENCODING_PCM_FLOAT))
                flush(AudioProcessor.StreamMetadata.DEFAULT)
            }
            parts += Part(startUs + given * 1_000_000 / rate, nextUs, at.speed, converted = true)
        }

        /** Takes of [buffer] until there is a frame of the codec for [push], or nothing is left to do. False if the encoder failed. */
        fun take(buffer: ByteBuffer): Boolean {
            while (true) {
                if (ready.hasRemaining()) { if (!fill()) return false; if (waiting != null) return true; continue }
                stretch?.output?.takeIf { it.hasRemaining() }?.let { ready = it }
                if (ready.hasRemaining()) continue
                if (at != playback) { if (drained()) follow(); continue }
                if (buffer.remaining() < frameBytes) break
                mix(buffer)
                stretch?.queueInput(mixed)
                if (stretch == null) ready = mixed
            }
            buffer.position(buffer.limit())
            return true
        }

        /** Whether [stretch] has given all: it is asked to. */
        private fun drained(): Boolean {
            val s = stretch ?: return true
            if (closing) return true
            closing = true
            s.queueEndOfStream()
            return false
        }

        /** The last of it, with silence to fill the last frame. As [take]: until nothing is left. */
        fun finish(): Boolean {
            do { if (!take(NOTHING.duplicate())) return false; if (waiting != null) return true } while (!drained())
            if (block.position() == 0) return true
            while (block.hasRemaining()) block.putFloat(0f)
            return encode()
        }

        private fun mix(buffer: ByteBuffer) {
            mixed.clear()
            val louder = boost()
            while (mixed.hasRemaining() && buffer.remaining() >= frameBytes) {
                if (trim > 0) { trim--; buffer.position(buffer.position() + frameBytes); continue }
                taken++
                for (c in samples.indices) samples[c] = sample(buffer) * louder
                var peak = 0f
                for (to in 0 until 6) {
                    var sum = 0f
                    val from = mix[to]
                    for (c in samples.indices) sum += samples[c] * from[c]
                    moment[to] = sum
                    peak = maxOf(peak, abs(sum))
                }
                val gain = limiter.gain(peak)
                for (to in 0 until 6) mixed.putFloat(moment[to] * gain)
            }
            mixed.flip()
        }

        private fun sample(b: ByteBuffer): Float = when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT -> b.getShort() / 32768f
            C.ENCODING_PCM_24BIT -> ((b.get().toInt() and 0xFF) or ((b.get().toInt() and 0xFF) shl 8) or (b.get().toInt() shl 16)) / 8388608f
            C.ENCODING_PCM_32BIT -> b.getInt() / 2147483648f
            else -> b.getFloat()
        }

        private fun fill(): Boolean {
            val some = minOf(ready.remaining(), block.remaining())
            val end = ready.limit()
            ready.limit(ready.position() + some)
            block.put(ready)
            ready.limit(end)
            given += some / FRAME
            return block.hasRemaining() || encode()
        }

        private fun encode(): Boolean {
            block.clear()
            packet.clear()
            val size = encoder.encode(block, blockFrames, packet)
            if (size < 0) return false
            if (size > 0) {
                packet.limit(size)
                waiting = packet
                waitingUs = startUs + (packets++ * DDP_FRAME - DDP_DELAY) * 1_000_000 / outRate
            }
            return true
        }

        fun close() = encoder.close()
    }

    private companion object {
        /** Bytes of a moment in 5.1. */
        const val FRAME = 6 * 4
        val NOTHING: ByteBuffer = ByteBuffer.allocate(0)
        /** The one that loses less first. */
        val DOLBY = listOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_AC3)
        val ENCODINGS = setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
        /** From how much on a buffer that comes at another time than the last one's end isn't what follows it: Media3's own. */
        const val JUMP_US = 200_000L
    }
}
