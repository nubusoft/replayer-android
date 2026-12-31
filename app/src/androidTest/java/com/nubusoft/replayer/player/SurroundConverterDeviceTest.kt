// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.ParsableBitArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.extractor.Ac3Util
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * B642 with the real encoder of native/ffmpeg, as if the output took no surround as PCM. `connectedDebugAndroidTest` installs the debug
 * app and its test beside it; [itPlays] sounds, softly, for about six seconds.
 */
@UnstableApi
class SurroundConverterDeviceTest {
    private class Packet(val timeUs: Long, val bytes: ByteArray)

    /** An output that takes only [mime], and keeps what it is given. */
    private class Output(private val mime: String) : ForwardingAudioSink(Proxy.newProxyInstance(Output::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, _, _ -> null } as AudioSink) {
        val formats = mutableListOf<Format>()
        val got = mutableListOf<Packet>()
        override fun getFormatSupport(format: Format) =
            if (format.sampleMimeType == mime || format.sampleMimeType == MimeTypes.AUDIO_RAW) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) { formats += audioSinkConfig.format }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            got += Packet(presentationTimeUs, ByteArray(buffer.remaining()).also(buffer::get))
            return true
        }
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit
        override fun playToEndOfStream() = Unit
        override fun isEnded() = true
    }

    private fun raw(rate: Int, channels: Int) = AudioSink.AudioSinkConfig.Builder(
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setChannelCount(channels).setSampleRate(rate).setPcmEncoding(C.ENCODING_PCM_16BIT).build(),
    ).build()

    /** 1024 moments from the [from]th on: a tone of its own in each channel, at -36 dB. */
    private fun tones(from: Int, rate: Int, channels: Int): ByteBuffer = ByteBuffer.allocateDirect(1024 * channels * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
        for (i in from until from + 1024) for (c in 0 until channels) putShort((520 * sin(2 * PI * (220 + 110 * c) * i / rate)).toInt().toShort())
        flip()
    }

    /** [seconds] through the converter; what the output got. */
    private fun convert(mime: String, rate: Int = 48_000, channels: Int = 6, seconds: Int = 2, speed: Float = 1f): Output {
        val output = Output(mime)
        val sink = SurroundConverter(output, { true }, { _, _ -> })
        sink.setPlaybackParameters(PlaybackParameters(speed))
        sink.configure(raw(rate, channels))
        for (from in 0 until rate * seconds step 1024) assertTrue(sink.handleBuffer(tones(from, rate, channels), from * 1_000_000L / rate, 1))
        sink.playToEndOfStream()
        assertTrue(sink.isEnded)
        sink.release()
        return output
    }

    private fun check(output: Output, mime: String, rate: Int, seconds: Double) {
        assertEquals("never back to PCM", listOf(mime), output.formats.map { it.sampleMimeType })
        val frameUs = 1536 * 1_000_000.0 / rate
        assertEquals(seconds * 1_000_000, output.got.size * frameUs, 3 * frameUs)
        output.got.forEachIndexed { i, packet ->
            val info = Ac3Util.parseAc3SyncframeInfo(ParsableBitArray(packet.bytes))
            assertEquals(listOf(mime, rate, 6, 1536, packet.bytes.size), listOf(info.mimeType, info.sampleRate, info.channelCount, info.sampleCount, info.frameSize))
            assertEquals("640 kbps", 640_000 / 8 * 1536.0 / rate, packet.bytes.size.toDouble(), 4.0)
            assertEquals("no gap", output.got[0].timeUs + i * frameUs, packet.timeUs.toDouble(), 2.0)
        }
    }

    @Test fun itEncodesBoth() {
        for (mime in listOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_AC3)) for (rate in listOf(32_000, 44_100, 48_000)) check(convert(mime, rate), mime, rate, 2.0)
    }

    @Test fun everyLayoutAndRateGoesIn() {
        for (channels in 3..8) check(convert(MimeTypes.AUDIO_AC3, channels = channels), MimeTypes.AUDIO_AC3, 48_000, 2.0)
        check(convert(MimeTypes.AUDIO_E_AC3, rate = 96_000), MimeTypes.AUDIO_E_AC3, 48_000, 2.0)
    }

    @Test fun theSpeedKeepsTheFormat() {
        check(convert(MimeTypes.AUDIO_E_AC3, seconds = 4, speed = 2f), MimeTypes.AUDIO_E_AC3, 48_000, 2.0)
        check(convert(MimeTypes.AUDIO_E_AC3, seconds = 2, speed = 0.5f), MimeTypes.AUDIO_E_AC3, 48_000, 4.0)
    }

    /**
     * The film's sound has to come out many times faster than it plays, on the slowest device too. Only an app that isn't debuggable and that
     * `cmd package compile -m speed` went over tells: a debug build takes 3 to 5 times as long, and [itPlays] then runs dry at twice the speed.
     */
    @Test fun itIsFastEnough() {
        val seconds = 30
        // Made before: making it takes longer than converting it.
        val sound = tones(0, 48_000, 8)
        for (speed in listOf(1f, 2f)) {
            val sink = SurroundConverter(Output(MimeTypes.AUDIO_E_AC3), { true }, { _, _ -> })
            sink.setPlaybackParameters(PlaybackParameters(speed))
            sink.configure(raw(48_000, 8))
            val start = SystemClock.elapsedRealtime()
            for (from in 0 until 48_000 * seconds step 1024) assertTrue(sink.handleBuffer(sound.duplicate().order(ByteOrder.LITTLE_ENDIAN), from * 1_000_000L / 48_000, 1))
            val ms = SystemClock.elapsedRealtime() - start
            sink.release()
            Log.i("replayer.test", "$seconds s of 7.1 at $speed converted in $ms ms")
            assertTrue("$seconds s at $speed took $ms ms", ms < 6_000)
        }
    }

    /** On whatever is connected: skipped if it takes neither. The second half of the sound at twice the speed. */
    @Test fun itPlays() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val frames = 48_000 * 8
        // Made before: made on the way, the output would run dry at twice the speed.
        val sound = (0 until frames step 1024).map { tones(it, 48_000, 6) }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            var to: String? = null
            val sink = SurroundConverter(DefaultAudioSink.Builder(context).build(), { true }, { converted, _ -> to = converted })
            sink.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build())
            try {
                sink.configure(raw(48_000, 6))
                assumeTrue("the output takes no Dolby", to != null)
                sink.play()
                var from = 0
                var last = 0L
                val end = SystemClock.elapsedRealtime() + 20_000
                while (from < frames || !sink.isEnded) {
                    assertTrue("stuck at $last", SystemClock.elapsedRealtime() < end)
                    if (from == frames / 1024 / 2 * 1024) sink.setPlaybackParameters(PlaybackParameters(2f))
                    if (from >= frames) sink.playToEndOfStream()
                    else {
                        val buffer = sound[from / 1024]
                        while (!sink.handleBuffer(buffer, from * 1_000_000L / 48_000, 1)) { assertTrue("stuck at $last", SystemClock.elapsedRealtime() < end); SystemClock.sleep(5) }
                        from += 1024
                    }
                    val now = sink.getCurrentPositionUs(sink.isEnded)
                    if (now != AudioSink.CURRENT_POSITION_NOT_SET) { assertTrue("back from $last to $now", now >= last - 50_000); last = now }
                }
                assertEquals("the film's time, not the output's", 8_000_000.0, last.toDouble(), 500_000.0)
                assertTrue("it was kept as $to", to != null)
            } finally {
                sink.reset()
                sink.release()
            }
        }
    }
}
