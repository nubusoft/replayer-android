// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.nubusoft.replayer.data.Playback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a preview holds of its file (B226: it lasts 30 s), and that a film's is another. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PreviewBufferTest {
    private val id = PlayerId.UNSET

    private val file = SinglePeriodTimeline(3_600_000_000, true, false, false, null, MediaItem.fromUri("https://example.org/film.mkv"))

    private fun at(ms: Long) = LoadControl.Parameters(
        id, file, MediaSource.MediaPeriodId(file.getUidOfPeriod(0)), 0, ms * 1000, 1f, true, false, C.TIME_UNSET, C.TIME_UNSET,
    )

    private fun DefaultLoadControl.ready() = apply { onPrepared(id); onTracksSelected(at(0), TrackGroupArray.EMPTY, emptyArray()) }

    /** Takes [bytes] of the buffer, as a file being read does. */
    private fun DefaultLoadControl.fill(bytes: Int) = getAllocator(id).let { a -> repeat(bytes / a.individualAllocationLength) { a.allocate() } }

    @Test fun `a preview reads up to 50 s ahead and keeps nothing behind`() {
        val c = previewLoadControl().ready()
        assertTrue(c.shouldContinueLoading(at(0)))
        assertTrue(c.shouldContinueLoading(at(49_999)))
        assertFalse(c.shouldContinueLoading(at(50_000)))
        assertEquals(0, c.getBackBufferDurationUs(id))
    }

    @Test fun `a preview never holds more than 24 MB, and starts with them however short they are`() {
        val c = previewLoadControl().ready()
        c.fill((24 shl 20) - (64 shl 10))
        assertTrue(c.shouldContinueLoading(at(900)))
        assertFalse(c.shouldStartPlayback(at(900)))
        c.fill(64 shl 10)
        assertFalse(c.shouldContinueLoading(at(900)))
        assertTrue(c.shouldStartPlayback(at(900)))
    }

    @Test fun `a film keeps its own buffer`() {
        assertEquals(ReadAhead(4 shl 20, 64 shl 20), ReadAhead.of(256L shl 20))
        assertEquals(ReadAhead(8 shl 20, null), ReadAhead.of(512L shl 20))
    }

    @Test fun `its Usenet stream has 16 MB in all, half of them for its parts`() {
        assertEquals(16 shl 20, PreviewBuffer.USENET_BYTES)
    }

    @Test fun `it has renderers for the picture and the sound only`() {
        Playback.device = DeviceAnswers(RuntimeEnvironment.getApplication())
        val made = previewRenderers(RuntimeEnvironment.getApplication()).createRenderers(
            Handler(Looper.getMainLooper()), object : VideoRendererEventListener {}, object : AudioRendererEventListener {}, { }, { },
        )
        assertEquals(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO), made.map { it.trackType }.toSet())
    }

    @Test fun `what the app holds is told apart, with its PSS only when asked`() {
        assertEquals("app 40 MB native, 60 MB Java", AppMemory(40L shl 20, 60L shl 20, null).toString())
        assertEquals("app 40 MB native, 60 MB Java, 300 MB PSS", AppMemory(40L shl 20, 60L shl 20, 300L shl 20).toString())
    }
}
