// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** B643 through Media3's own output, to what Android is given. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class StereoOutputTest {
    private val written = mutableListOf<Pair<Int, List<Int>>>()
    private val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, data, format ->
        val samples = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder()).asShortBuffer()
        written += format.channelMask to List(samples.remaining()) { samples.get(it).toInt() }
    }
    @Before fun listen() = ShadowAudioTrack.addAudioDataListener(listener)
    @After fun leave() = ShadowAudioTrack.removeAudioDataListener(listener)

    private var narrow = true
    private var encoding = C.ENCODING_PCM_16BIT

    /** Only the centre sounds. */
    private fun second(at: Long) = ByteBuffer.allocateDirect(4800 * 6 * if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2).order(ByteOrder.nativeOrder()).apply {
        repeat(4800 * 6) { val on = it % 6 == 2; if (encoding == C.ENCODING_PCM_FLOAT) putFloat(if (on) 0.5f else 0f) else putShort(if (on) 16_384 else 0) }
        flip()
    }.let { it to at }

    private fun AudioSink.play(from: Long) {
        var at = from
        repeat(3) {
            val (buffer, time) = second(at)
            repeat(200) { if (buffer.hasRemaining() && !handleBuffer(buffer, time, 1)) Thread.sleep(1) }
            at += 100_000
        }
    }

    private fun sink(): AudioSink {
        val mixer = StereoMixer(on = false)
        val device = DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext()).setAudioProcessors(arrayOf(mixer)).build()
        return SurroundConverter(device, { false }, { _, _ -> }, mixer = mixer, stereo = { narrow }).apply {
            configure(AudioSink.AudioSinkConfig.Builder(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setChannelCount(6).setSampleRate(48_000).setPcmEncoding(encoding).build()).build())
            play()
        }
    }

    @Test fun `Android is given two channels at the rule's levels`() {
        for (each in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            encoding = each
            written.clear()
            sink().play(0)
            assertEquals(setOf(AudioFormat.CHANNEL_OUT_STEREO), written.map { it.first }.toSet())
            // 0.7071 of the centre, in both, once Media3 has faded in.
            val heard = written.flatMap { it.second }.drop(4800 * 2)
            assertTrue("${heard.take(4)}", heard.isNotEmpty() && heard.all { it in 11_583..11_587 })
        }
    }

    @Test fun `an output that takes them gets all of them after a seek`() {
        val sink = sink()
        sink.play(0)
        // Robolectric's output never plays to its end, which a change without a seek waits for.
        sink.flush()
        narrow = false
        sink.play(300_000)
        assertEquals(listOf(AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.CHANNEL_OUT_5POINT1), written.map { it.first }.distinct())
        assertEquals(listOf(0, 0, 16_384, 0, 0, 0), written.last { it.first == AudioFormat.CHANNEL_OUT_5POINT1 }.second.take(6))
    }
}
