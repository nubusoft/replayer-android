// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.VideoSize
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B225: the preview fills the screen, whatever the film's shape. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PreviewShapeTest {
    private class Showing(private val size: VideoSize) : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder().setAvailableCommands(Player.Commands.Builder().add(Player.COMMAND_SET_VIDEO_SURFACE).build()).setVideoSize(size).build()
        override fun handleSetVideoOutput(videoOutput: Any) = Futures.immediateVoidFuture()
    }

    /** The picture's width and height on a screen of 1920 by 1080. */
    private fun drawn(size: VideoSize): Pair<Int, Int> {
        val view = previewView(ApplicationProvider.getApplicationContext())
        view.player = Showing(size)
        view.measure(MeasureSpec.makeMeasureSpec(1920, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY))
        view.layout(0, 0, 1920, 1080)
        val picture = view.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
        assertEquals("about its centre", 960f, (picture.left + picture.right) / 2f, 1f)
        assertEquals("about its centre", 540f, (picture.top + picture.bottom) / 2f, 1f)
        return picture.width to picture.height
    }

    /** To a pixel: Media3 cuts the decimals. */
    private fun shown(what: String, width: Int, height: Int, size: VideoSize) = drawn(size).let { (w, h) ->
        assertEquals(what, width.toFloat(), w.toFloat(), 1f)
        assertEquals(what, height.toFloat(), h.toFloat(), 1f)
    }

    @Test fun `any shape covers the screen by how it is seen`() {
        shown("16:9", 1920, 1080, VideoSize(1280, 720))
        shown("4:3", 1920, 1440, VideoSize(640, 480))
        shown("2.4:1", 2592, 1080, VideoSize(1920, 800))
        shown("16:9 in pixels that aren't square", 1920, 1080, VideoSize(720, 576, 64f / 45))
        shown("4:3 in pixels that aren't square", 1920, 1440, VideoSize(720, 576, 16f / 15))
        shown("2.4:1 in pixels that aren't square", 2592, 1080, VideoSize(1440, 800, 4f / 3))
    }

    @Test fun `bars inside the picture fall outside the screen`() {
        val wide = 16f / 9
        for (picture in listOf(4f / 3, wide, 2.39f)) assertEquals(1f, coverZoom(wide, picture, Bars.NONE), 0.001f)
        assertEquals("2.39:1 in 16:9", 2.39f / wide, coverZoom(wide, wide, Bars(0f, (1 - wide / 2.39f) / 2)), 0.001f)
        assertEquals("4:3 in 16:9", 4f / 3, coverZoom(wide, wide, Bars(0.125f, 0f)), 0.001f)
        assertEquals("16:9 in 4:3: covering the screen has already cut them", 1f, coverZoom(wide, 4f / 3, Bars(0f, 0.125f)), 0.001f)
        assertEquals("1.85:1 in 2.39:1: part of them has", 1f, coverZoom(wide, 2.39f, Bars(0.1f, 0f)), 0.001f)
        assertEquals("a small picture in the middle", 4f / 3, coverZoom(wide, wide, Bars(0.125f, 0.125f)), 0.001f)
    }

    private val w = 32
    private val h = 180
    private fun frame(black: (x: Int, y: Int) -> Boolean) = IntArray(w * h) { i -> if (black(i % w, i / w)) 0xff050505.toInt() else 0xff808080.toInt() }

    @Test fun `only what is black in every frame, and alike on both sides, is a bar`() {
        val letterbox = frame { _, y -> y < 23 || y >= 157 }
        val darker = frame { _, y -> y < 40 || y >= 157 }
        val dark = frame { _, _ -> true }
        val light = frame { x, y -> y !in 80..100 || x !in 10..20 }
        val pillars = frame { x, _ -> x < 3 || x >= 29 }
        assertEquals(Bars(0f, 24f / h), barsOf(listOf(letterbox, darker, dark), w, h))
        assertEquals(Bars(4f / w, 0f), barsOf(listOf(pillars, pillars), w, h))
        assertEquals("nothing black", Bars.NONE, barsOf(listOf(frame { _, _ -> false }, letterbox), w, h))
        assertEquals("a dark sky", Bars.NONE, barsOf(listOf(darker, darker), w, h))
        assertEquals("a light in the dark", Bars.NONE, barsOf(listOf(light, light), w, h))
        assertEquals("seen only once", Bars.NONE, barsOf(listOf(dark, letterbox), w, h))
        assertEquals(Bars.NONE, barsOf(emptyList(), w, h))
    }
}
