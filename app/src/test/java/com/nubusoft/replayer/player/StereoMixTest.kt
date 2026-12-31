// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B643 */
class StereoMixTest {
    /** [frames] of [channels] samples each, through the mixer; the left and right of each. */
    private fun mixed(channels: Int, frames: List<IntArray>): List<Pair<Int, Int>> {
        val mixer = StereoMixer()
        assertEquals(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT), mixer.configure(AudioProcessor.AudioFormat(48_000, channels, C.ENCODING_PCM_16BIT)))
        mixer.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(frames.size * channels * 2).order(ByteOrder.nativeOrder())
        frames.forEach { f -> f.forEach { input.putShort(it.toShort()) } }
        input.flip()
        mixer.queueInput(input)
        assertFalse(input.hasRemaining())
        val out = mixer.output
        return List(out.remaining() / 4) { out.getShort().toInt() to out.getShort().toInt() }
    }

    private fun only(channel: Int, of: Int) = mixed(of, listOf(IntArray(of) { if (it == channel) 10_000 else 0 })).single()

    @Test fun `each channel of 5_1 at its level`() {
        assertEquals(listOf(10_000 to 0, 0 to 10_000, 7071 to 7071, 5000 to 5000, 7071 to 0, 0 to 7071), (0..5).map { only(it, 6) })
    }

    @Test fun `each channel of 7_1 at its level`() {
        assertEquals(listOf(10_000 to 0, 0 to 10_000, 7071 to 7071, 5000 to 5000, 7071 to 0, 0 to 7071, 7071 to 0, 0 to 7071), (0..7).map { only(it, 8) })
    }

    @Test fun `mono is whole on both sides, and stereo isn't touched`() {
        assertEquals(10_000 to 10_000, only(0, 1))
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, StereoMixer().configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)))
    }

    @Test fun `off, it lets everything by`() {
        for (channels in listOf(1, 2, 6, 10)) assertEquals(AudioProcessor.AudioFormat.NOT_SET, StereoMixer(on = false).configure(AudioProcessor.AudioFormat(48_000, channels, C.ENCODING_PCM_16BIT)))
    }

    @Test fun `what would pass full scale is held, and what follows is whole again`() {
        val loud = List(4800) { i -> IntArray(6) { (32_767 * sin(2 * PI * 100 * i / 48_000)).toInt() } }
        val speech = List(48_000) { IntArray(6) { c -> if (c == 2) 10_000 else 0 } }
        val out = mixed(6, loud + speech)
        val held = out.take(4800).maxOf { abs(it.first) }
        assertTrue("$held", held in 32_700..32_767)
        // Cut, it would stay flat for most of each wave.
        assertTrue(out.take(4800).count { abs(it.first) >= 32_700 } < 4800 / 3)
        assertTrue("${out.last()}", out.last().first in 7070..7071)
        assertEquals("both sides alike", 0, out.count { it.first != it.second })
    }

    @Test fun `the limiter leaves alone what fits`() {
        val limiter = PeakLimiter(48_000)
        for (peak in listOf(0f, 0.5f, 1f)) assertEquals(1f, limiter.gain(peak))
        assertEquals(0.5f, limiter.gain(2f))
        assertTrue(limiter.gain(0.1f) in 0.5f..0.51f)
    }
}
