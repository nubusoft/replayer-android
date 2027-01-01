// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.graphics.Region
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.roundToInt

/**
 * Media3's view, which can show one eye of a film in 3D (standard B328). The decoder draws the whole frame on its surface as ever, HDR
 * included; the surface is larger than the window over it and what falls outside isn't seen. Subtitles go over the one picture.
 */
@UnstableApi
internal class EyeView(context: Context) : PlayerView(context) {
    private val frame: AspectRatioFrameLayout = findViewById(androidx.media3.ui.R.id.exo_content_frame)
    private val window = EyeWindow(context)
    /** The shape of the whole frame as it is seen; 0 until it is known. */
    private var whole = 0f

    var stereo: Stereo? = null
        set(v) { if (field != v) { field = v; shape(frame) } }

    init {
        val surface = videoSurfaceView!!
        frame.removeView(surface)
        window.addView(surface)
        frame.addView(window, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onContentAspectRatioChanged(contentFrame: AspectRatioFrameLayout?, aspectRatio: Float) {
        whole = aspectRatio
        contentFrame?.let(::shape)
    }

    private fun shape(frame: AspectRatioFrameLayout) {
        val cut = stereo?.cutOf(whole)
        frame.setAspectRatio(cut?.aspect ?: whole)
        window.cut = cut
    }
}

/** [cut] of a frame of that shape, its pixels already counted as they are seen; null while it isn't known. */
internal fun Stereo.cutOf(shape: Float): StereoCut? = if (shape > 0) cut((shape * 1000).roundToInt(), 1000) else null

/** Shows the part [cut] of its only child. */
private class EyeWindow(context: Context) : FrameLayout(context) {
    var cut: StereoCut? = null
        set(v) { if (field != v) { field = v; requestLayout() } }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val c = cut
        fun whole(size: Int, part: Float) = MeasureSpec.makeMeasureSpec((size / part).roundToInt(), MeasureSpec.EXACTLY)
        getChildAt(0)?.measure(whole(w, if (c == null) 1f else c.right - c.left), whole(h, if (c == null) 1f else c.bottom - c.top))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val child: View = getChildAt(0) ?: return
        val x = -((cut?.left ?: 0f) * child.measuredWidth).roundToInt()
        val y = -((cut?.top ?: 0f) * child.measuredHeight).roundToInt()
        child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
    }

    /** A surface says that the app is see-through wherever it is, also where this cuts it: the other eye could show there. */
    override fun gatherTransparentRegion(region: Region?): Boolean {
        if (region == null || cut == null) return super.gatherTransparentRegion(region)
        val found = Region()
        val opaque = super.gatherTransparentRegion(found)
        val at = IntArray(2).also(::getLocationInWindow)
        found.op(at[0], at[1], at[0] + width, at[1] + height, Region.Op.INTERSECT)
        region.op(found, Region.Op.UNION)
        return opaque
    }
}
