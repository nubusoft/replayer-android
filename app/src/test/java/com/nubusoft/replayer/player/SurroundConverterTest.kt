// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** B642: decoded surround goes out as Dolby Digital Plus 5.1, or Dolby Digital 5.1, where the output takes it and only two channels of PCM. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SurroundConverterTest {
    /** What reached the output: its format, and each buffer's time and size. */
    private inner class Output : ForwardingAudioSink(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AudioSink::class.java)) { _, _, _ -> null } as AudioSink) {
        val formats = mutableListOf<Format>()
        val got = mutableListOf<Pair<Long, Int>>()
        var full = false
        var refuses = false
        var ended = false
        var speed = 1f
        var heardUs = 0L
        override fun getFormatSupport(format: Format) =
            if (format.sampleMimeType == MimeTypes.AUDIO_RAW || format.sampleMimeType in takes) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) { formats += audioSinkConfig.format }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val dolby = formats.last().sampleMimeType != MimeTypes.AUDIO_RAW
            if (dolby && refuses) throw AudioSink.InitializationException(0, 48_000, 0, 0, 0, formats.last(), false, null)
            if (full) return false
            got += presentationTimeUs to buffer.remaining()
            buffer.position(buffer.limit())
            return true
        }
        override fun playToEndOfStream() { ended = true }
        override fun isEnded() = ended
        override fun hasPendingData() = false
        override fun flush() = Unit
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { speed = playbackParameters.speed }
        override fun getCurrentPositionUs(sourceEnded: Boolean) = heardUs
    }

    private inner class Encoder : SurroundEncoder {
        override fun encode(block: ByteBuffer, frames: Int, out: ByteBuffer): Int {
            if (broken) return -1
            blocks += FloatArray(frames * 6) { block.getFloat(it * 4) }
            return 2560
        }
        override fun close() { open-- }
    }

    private var takes = setOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_AC3)
    private var boost = 1f
    private val made = mutableListOf<Boolean>()
    private var wanted = true
    private var broken = false
    private var open = 0
    private val blocks = mutableListOf<FloatArray>()
    private var told: String? = ""
    private var mixed = false
    private var narrow = false
    private val mixer = StereoMixer(on = false)
    private val output = Output()
    private val sink = SurroundConverter(output, { wanted }, { to, mix -> told = to; mixed = mix }, { boost }, mixer, { narrow }, { plus, _, _ -> open++; made += plus; Encoder() })

    private fun configure(channels: Int = 6, rate: Int = 48_000, encoding: Int = C.ENCODING_PCM_16BIT, delay: Int = 0) = sink.configure(
        AudioSink.AudioSinkConfig.Builder(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setChannelCount(channels).setSampleRate(rate)
            .setPcmEncoding(encoding).setEncoderDelay(delay).build()).build(),
    )
    /** [frames] of 16 bits, with the same in every channel. */
    private fun pcm(frames: Int, channels: Int = 6, value: Int = 1000): ByteBuffer = ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        .apply { repeat(frames * channels) { putShort(value.toShort()) }; flip() }
    private val sent get() = output.formats.last().sampleMimeType

    @Test fun `surround goes out as Dolby Digital Plus, at its time`() {
        configure()
        assertEquals(MimeTypes.AUDIO_E_AC3, sent)
        assertEquals(6, output.formats.last().channelCount)
        assertEquals(MimeTypes.AUDIO_E_AC3, told)
        // 4 of 1024 make two frames of 1536 and a part.
        repeat(4) { assertTrue(sink.handleBuffer(pcm(1024), 1_000_000 + it * 1024 * 1_000_000L / 48_000, 1)) }
        // Its sound comes 256 samples late.
        assertEquals(listOf(1_000_000L - 5_333 to 2560, 1_000_000L + 26_666 to 2560), output.got)
    }

    @Test fun `what isn't for it goes as it came`() {
        fun raw(set: () -> Unit) { set(); assertEquals(MimeTypes.AUDIO_RAW, sent); assertEquals(null, told) }
        raw { configure(channels = 2) }
        raw { wanted = false; configure() }
        raw { wanted = true; takes = emptySet(); configure() }
        sink.handleBuffer(pcm(1024), 5, 1)
        assertEquals(listOf(5L to 1024 * 12), output.got)
        assertEquals(0, open)
    }

    @Test fun `the buffer is given back once all of it is out`() {
        configure()
        val buffer = pcm(4000)
        output.full = true
        assertFalse(sink.handleBuffer(buffer, 0, 1))
        assertFalse(sink.handleBuffer(buffer, 0, 1))
        assertEquals(1, blocks.size)
        output.full = false
        assertTrue(sink.handleBuffer(buffer, 0, 1))
        assertEquals(2, output.got.size)
        assertFalse(buffer.hasRemaining())
    }

    @Test fun `one that takes Dolby Digital and not Dolby Digital Plus gets that`() {
        takes = setOf(MimeTypes.AUDIO_AC3)
        configure()
        sink.handleBuffer(pcm(1536), 0, 1)
        assertEquals(MimeTypes.AUDIO_AC3, sent)
        assertEquals(MimeTypes.AUDIO_AC3, told)
        // The output is another one now.
        takes = setOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_AC3)
        sink.handleBuffer(pcm(1536), 32_000, 1)
        assertEquals(MimeTypes.AUDIO_E_AC3, sent)
        assertEquals(listOf(false, true), made)
        assertEquals(listOf(-5_333L, 26_667L), output.got.map { it.first })
    }

    @Test fun `the output changes it between two buffers`() {
        configure()
        sink.handleBuffer(pcm(100), 0, 1)
        wanted = false
        sink.handleBuffer(pcm(100), 2_083, 1)
        assertEquals(MimeTypes.AUDIO_RAW, sent)
        assertEquals(null, told)
        assertEquals(0, open)
        wanted = true
        sink.handleBuffer(pcm(100), 4_166, 1)
        assertEquals(MimeTypes.AUDIO_E_AC3, sent)
    }

    @Test fun `the boost acts before the encoder and stays under full scale`() {
        configure()
        sink.handleBuffer(pcm(1536), 0, 1)
        boost = 2f
        sink.handleBuffer(pcm(1536), 32_000, 1)
        boost = 100f
        sink.handleBuffer(pcm(1536), 64_000, 1)
        assertEquals(listOf(1000 / 32768f, 2000 / 32768f), blocks.take(2).map { it[600] })
        assertTrue(blocks[2].all { it <= 1f })
        assertEquals("the same format", 1, output.formats.size)
    }

    /** The output plays at 1 all the time: its clock is turned into the film's. */
    @Test fun `the speed acts before the encoder, and the position is the film's`() {
        configure()
        repeat(100) { assertTrue(sink.handleBuffer(pcm(480), it * 10_000L, 1)) }
        sink.setPlaybackParameters(PlaybackParameters(2f))
        repeat(200) { assertTrue(sink.handleBuffer(pcm(480), 1_000_000 + it * 10_000L, 1)) }
        assertEquals("the same format", 1, output.formats.size)
        assertEquals(1f, output.speed, 0f)
        assertEquals(2f, sink.playbackParameters.speed, 0f)
        // One second as it is and two in one.
        assertEquals(2_000_000.0, (output.got.last().first + 32_000).toDouble(), 60_000.0)
        fun at(outUs: Long) = sink.apply { output.heardUs = outUs }.getCurrentPositionUs(false)
        assertEquals(500_000L, at(500_000))
        assertEquals(2_000_000L, at(1_500_000))
        sink.setPlaybackParameters(PlaybackParameters.DEFAULT)
        repeat(100) { assertTrue(sink.handleBuffer(pcm(480), 3_000_000 + it * 10_000L, 1)) }
        sink.playToEndOfStream()
        assertTrue(sink.isEnded)
        assertEquals("what was inside comes out", 3_000_000.0, output.got.last().first.toDouble(), 60_000.0)
        assertEquals(3_500_000.0, at(2_500_000).toDouble(), 30_000.0)
        // A seek: both clocks are one again.
        sink.flush()
        sink.setPlaybackParameters(PlaybackParameters(2f))
        sink.handleBuffer(pcm(480), 60_000_000, 1)
        assertEquals(60_000_000L, at(60_000_000))
    }

    @Test fun `as PCM the output sees to the speed itself, from where it was`() {
        configure()
        sink.setPlaybackParameters(PlaybackParameters(2f))
        repeat(100) { sink.handleBuffer(pcm(480), it * 10_000L, 1) }
        assertEquals(1f, output.speed, 0f)
        wanted = false
        sink.handleBuffer(pcm(480), 1_000_000, 1)
        assertEquals(2f, output.speed, 0f)
        val us = output.got.last().first
        assertEquals("half a second of its clock", 500_000L, us)
        output.heardUs = us + 1_000
        assertEquals(1_001_000L, sink.getCurrentPositionUs(false))
        wanted = true
        sink.handleBuffer(pcm(480), 1_010_000, 1)
        assertEquals(1f, output.speed, 0f)
    }

    @Test fun `if it fails the film goes on as PCM`() {
        broken = true
        configure()
        assertTrue(sink.handleBuffer(pcm(2000), 0, 1))
        assertEquals(MimeTypes.AUDIO_RAW, sent)
        assertEquals(listOf(0L to (2000 - 1536) * 12), output.got)
        configure()
        assertEquals("not tried again", MimeTypes.AUDIO_RAW, sent)
        assertEquals(0, open)
    }

    @Test fun `an output that doesn't open with it gets PCM`() {
        output.refuses = true
        configure()
        assertTrue(sink.handleBuffer(pcm(2000), 0, 1))
        assertEquals(MimeTypes.AUDIO_RAW, sent)
        assertEquals(null, told)
    }

    /** B643: by whichever way it ends in stereo, the app mixes. */
    @Test fun `what isn't converted is mixed where only two channels come out`() {
        narrow = true
        configure()
        assertFalse("converted", mixed || mixer.on)
        wanted = false
        configure()
        assertTrue("decoding in software", mixed && mixer.on)
        wanted = true; takes = emptySet()
        configure(channels = 8)
        assertTrue("it takes no Dolby", mixed && mixer.on)
        for (channels in 1..2) { configure(channels); assertFalse("$channels", mixed || mixer.on) }
        // Another output while it plays: from the next buffer on.
        configure()
        sink.handleBuffer(pcm(1024), 0, 1)
        narrow = false
        sink.handleBuffer(pcm(1024), 21_333, 1)
        assertFalse(mixed || mixer.on)
        assertEquals("configured again", 7, output.formats.size)
        assertEquals(listOf(0L to 1024 * 12, 21_333L to 1024 * 12), output.got)
        sink.handleBuffer(pcm(1024), 42_666, 1)
        assertEquals("and only once", 7, output.formats.size)
    }

    @Test fun `one that can't be converted is mixed`() {
        narrow = true
        broken = true
        configure()
        assertTrue(sink.handleBuffer(pcm(2000), 0, 1))
        assertTrue(mixed && mixer.on)
    }

    @Test fun `without an encoder it is PCM`() {
        val without = SurroundConverter(output, { true }, { to, mix -> told = to; mixed = mix }, encoder = { _, _, _ -> null })
        without.configure(AudioSink.AudioSinkConfig.Builder(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setChannelCount(6).setSampleRate(48_000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT).build()).build())
        assertTrue(without.handleBuffer(pcm(100), 0, 1))
        assertEquals(listOf(0L to 1200), output.got)
    }

    @Test fun `a jump and a seek start again at the new time`() {
        configure()
        sink.handleBuffer(pcm(1000), 0, 1)
        sink.handleBuffer(pcm(1536), 5_000_000, 1)
        assertEquals(listOf(4_994_667L to 2560), output.got)
        sink.handleBuffer(pcm(1000), 5_032_000, 1)
        sink.flush()
        sink.handleBuffer(pcm(1536), 60_000_000, 1)
        assertEquals(59_994_667L, output.got.last().first)
        assertEquals(2, output.got.size)
        assertEquals(1, open)
    }

    @Test fun `the end comes out, filled with silence`() {
        configure()
        sink.handleBuffer(pcm(1000), 0, 1)
        assertFalse(sink.isEnded)
        output.full = true
        sink.playToEndOfStream()
        assertFalse(output.ended)
        assertTrue(sink.hasPendingData())
        output.full = false
        sink.playToEndOfStream()
        assertTrue(sink.isEnded)
        assertEquals(1, output.got.size)
        assertEquals(1000 / 32768f, blocks.single()[999 * 6], 0f)
        assertEquals(0f, blocks.single()[1000 * 6], 0f)
        assertEquals(0, open)
    }

    @Test fun `what isn't sound at the start of an AAC goes, once`() {
        configure(delay = 1024)
        sink.handleBuffer(pcm(1024, value = 7), 0, 1)
        sink.handleBuffer(pcm(1536), 21_333, 1)
        assertEquals(1000 / 32768f, blocks.single()[0], 0f)
        assertEquals(-5_333L, output.got.single().first)
        sink.flush()
        sink.handleBuffer(pcm(1536, value = 7), 9_000_000, 1)
        assertEquals(7 / 32768f, blocks.last()[0], 0f)
    }

    @Test fun `other rates`() {
        assertEquals(listOf(32_000, 44_100, 48_000, 44_100, 48_000, 44_100, 48_000), listOf(32_000, 44_100, 48_000, 88_200, 96_000, 176_400, 192_000).map(::ddpRate))
        configure(rate = 96_000)
        assertEquals(48_000, output.formats.last().sampleRate)
        sink.handleBuffer(pcm(6144), 0, 1)
        assertEquals(listOf(-5_333L, 26_666L), output.got.map { it.first })
    }

    @Test fun `samples of 24 and 32 bits`() {
        fun first(encoding: Int, write: ByteBuffer.() -> Unit): Float {
            blocks.clear()
            configure(channels = 3, encoding = encoding)
            sink.handleBuffer(ByteBuffer.allocateDirect(1536 * 12).order(ByteOrder.LITTLE_ENDIAN).apply { write(); position(limit()); flip() }, 0, 1)
            return blocks.first()[0]
        }
        assertEquals(-0.5f, first(C.ENCODING_PCM_24BIT) { put(0).put(0).put(0xC0.toByte()) }, 0f)
        assertEquals(-0.5f, first(C.ENCODING_PCM_32BIT) { putInt(Int.MIN_VALUE / 2) }, 0f)
        assertEquals(0.25f, first(C.ENCODING_PCM_FLOAT) { putFloat(0.25f) }, 0f)
    }

    @Test fun `each channel goes to its place, and no louder than full scale`() {
        val back = 0.7071f
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, back, 0f, 1f, 0f), surroundMix(8)[4], 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, 0f, back, 0f, 1f), surroundMix(8)[5], 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 0f, back, 0f, 1f), surroundMix(7)[5], 0f)
        for (channels in 3..8) assertEquals(6, surroundMix(channels).count { it.size == channels })
        configure(channels = 8)
        sink.handleBuffer(pcm(1536, channels = 8, value = 32767), 0, 1)
        val last = blocks.single().takeLast(6)
        assertEquals(1f, last[4], 0.001f)
        assertEquals("all by as much", 0.586f, last[0], 0.001f)
    }
}
