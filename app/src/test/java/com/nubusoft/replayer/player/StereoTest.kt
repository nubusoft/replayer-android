// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.player.StereoLayout.OVER_UNDER
import com.nubusoft.replayer.player.StereoLayout.SIDE_BY_SIDE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Standard B328 and F124. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class StereoTest {
    @Test fun `a name says the layout`() {
        for (name in listOf("Film.2009.3D.HSBS.1080p", "Film 3D SBS", "Film.3D.H-SBS.x264", "film 3d full sbs")) assertEquals(name, Stereo(SIDE_BY_SIDE), stereoIn(name))
        for (name in listOf("Film.2009.3D.Half-OU.1080p", "Film.3D.HTAB", "Film.3D.TAB.1080p")) assertEquals(name, Stereo(OVER_UNDER), stereoIn(name))
        for (name in listOf("Step.Up.3D.2010.1080p", "Running.Man.SBS.WEB-DL", "Film.3D\nSBS", "Film.2009.1080p")) assertNull(name, stereoIn(name))
    }

    @Test fun `a header says the layout, and an MKV which eye is first`() {
        fun format(mode: Int, rightFirst: Boolean = false) = Format.Builder().setStereoMode(mode).setCustomData(FromFile(1, rightFirst)).build()
        assertEquals(Stereo(SIDE_BY_SIDE), format(C.STEREO_MODE_LEFT_RIGHT).stereo)
        assertEquals(Stereo(OVER_UNDER, rightFirst = true), format(C.STEREO_MODE_TOP_BOTTOM, rightFirst = true).stereo)
        assertTrue("3D, but not how", format(C.STEREO_MODE_STEREO_MESH).run { threeD && stereo == null })
        for (mode in listOf(Format.NO_VALUE, C.STEREO_MODE_MONO, C.STEREO_MODE_INTERLEAVED_LEFT_PRIMARY)) assertFalse("its main stream is 2D", format(mode).threeD)
    }

    @Test fun `one eye, in the film's shape`() {
        fun near(stereo: Stereo, w: Int, h: Int, l: Float, t: Float, r: Float, b: Float, aspect: Float) = stereo.cut(w, h).let {
            assertEquals(listOf(l, t, r, b), listOf(it.left, it.top, it.right, it.bottom)); assertEquals(aspect, it.aspect, 0.01f)
        }
        near(Stereo(SIDE_BY_SIDE), 1920, 1080, 0f, 0f, 0.5f, 1f, 1.78f)
        near(Stereo(SIDE_BY_SIDE), 3840, 1080, 0f, 0f, 0.5f, 1f, 1.78f)
        near(Stereo(SIDE_BY_SIDE, rightFirst = true), 1920, 800, 0.5f, 0f, 1f, 1f, 2.4f)
        near(Stereo(OVER_UNDER), 1920, 1080, 0f, 0f, 1f, 0.5f, 1.78f)
        near(Stereo(OVER_UNDER), 1920, 2160, 0f, 0f, 1f, 0.5f, 1.78f)
        near(Stereo(OVER_UNDER, rightFirst = true), 1920, 1080, 0f, 0.5f, 1f, 1f, 1.78f)
    }

    @Test fun `the surface is laid out so that one eye fills the window`() {
        val view = EyeView(ApplicationProvider.getApplicationContext())
        fun surface(stereo: Stereo?, shape: Float): List<Int> {
            view.stereo = stereo
            view.javaClass.getDeclaredMethod("onContentAspectRatioChanged", androidx.media3.ui.AspectRatioFrameLayout::class.java, Float::class.java)
                .apply { isAccessible = true }.invoke(view, view.findViewById(androidx.media3.ui.R.id.exo_content_frame), shape)
            view.measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1600, 900)
            val frame = view.videoSurfaceView!!.parent as View
            return view.videoSurfaceView!!.run { listOf(frame.width, frame.height, left, top, width, height) }
        }
        assertEquals(listOf(1600, 900, 0, 0, 1600, 900), surface(null, 16 / 9f))
        assertEquals(listOf(1600, 900, 0, 0, 3200, 900), surface(Stereo(SIDE_BY_SIDE), 16 / 9f))
        assertEquals(listOf(1600, 900, 0, -900, 1600, 1800), surface(Stereo(OVER_UNDER, rightFirst = true), 8 / 9f))
        assertEquals("back to the whole", listOf(1600, 800, 0, 0, 1600, 800), surface(null, 2f))
    }
}
