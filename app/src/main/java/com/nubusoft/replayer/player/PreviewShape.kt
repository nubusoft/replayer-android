// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Black bars that are part of a picture (standard B225): how much of its width there is on each side, and of its height above and below. */
internal data class Bars(val x: Float, val y: Float) {
    companion object { val NONE = Bars(0f, 0f) }
}

/**
 * How much larger than what covers the screen a picture has to be for its [bars] to fall outside too. [screen] and [picture]: width by
 * height as they are seen, so with pixels that aren't square counted.
 */
internal fun coverZoom(screen: Float, picture: Float, bars: Bars): Float {
    // The picture's height, with the screen's as 1.
    val covers = maxOf(1f, screen / picture)
    val covered = maxOf(1 / (1 - 2 * bars.y), screen / picture / (1 - 2 * bars.x))
    return maxOf(1f, covered / covers)
}

/** The bars of [frames], each as ARGB, seen at different moments: what is black in all of them. What isn't surely a bar is none, as in a dark scene. */
internal fun barsOf(frames: List<IntArray>, width: Int, height: Int): Bars {
    fun black(pixel: Int) = maxOf(pixel shr 16 and 255, pixel shr 8 and 255, pixel and 255) <= BLACK
    // Left, right, top and bottom.
    val edges = frames.mapNotNull { f ->
        fun row(y: Int) = (0 until width).all { black(f[y * width + it]) }
        fun column(x: Int) = (0 until height).all { black(f[it * width + x]) }
        val top = (0 until height).firstOrNull { !row(it) } ?: return@mapNotNull null
        listOf((0 until width).first { !column(it) }, width - 1 - (width - 1 downTo 0).first { !column(it) }, top, height - 1 - (height - 1 downTo 0).first { !row(it) })
    }
    if (edges.size < 2) return Bars.NONE
    fun bar(side: Int, of: Int, most: Float): Float {
        val a = edges.minOf { it[side] }
        val b = edges.minOf { it[side + 1] }
        // One more than was seen: the last is part bar and part picture.
        return if (minOf(a, b) < 2 || abs(a - b) > 1) 0f else ((maxOf(a, b) + 1f) / of).takeIf { it <= most } ?: 0f
    }
    return Bars(bar(0, width, MOST_X), bar(2, height, MOST_Y))
}

/** Looks at the film a few times in half a second. Null: it can't be seen. Main thread. [stereo]: only the eye that is shown counts. */
internal suspend fun barsOf(view: SurfaceView, stereo: Stereo? = null): Bars? = withTimeoutOrNull(LOOKS_MS) {
    val frames = List(LOOKS) { i ->
        if (i > 0) delay(BETWEEN_MS)
        // Before Oreo PixelCopy can only copy the whole surface. Sample both eyes at full analysis resolution.
        val both = stereo.takeIf { Build.VERSION.SDK_INT < 26 }
        val width = if (both?.layout == StereoLayout.SIDE_BY_SIDE) WIDTH * 2 else WIDTH
        val height = if (both?.layout == StereoLayout.OVER_UNDER) HEIGHT * 2 else HEIGHT
        val small = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val seen = suspendCancellableCoroutine { done ->
            try {
                val listener = PixelCopy.OnPixelCopyFinishedListener { if (done.isActive) done.resume(it == PixelCopy.SUCCESS) }
                val handler = Handler(Looper.getMainLooper())
                if (Build.VERSION.SDK_INT >= 26) PixelCopy.request(view, stereo?.partOf(view.holder.surfaceFrame), small, listener, handler)
                else PixelCopy.request(view, small, listener, handler)
            } catch (_: IllegalArgumentException) { // its surface has just gone
                done.resume(false)
            }
        }
        if (!seen) return@withTimeoutOrNull null
        val eye = both?.partOf(Rect(0, 0, width, height))
        IntArray(WIDTH * HEIGHT).also { small.getPixels(it, 0, WIDTH, eye?.left ?: 0, eye?.top ?: 0, WIDTH, HEIGHT) }
    }
    barsOf(frames, WIDTH, HEIGHT)
}

private fun Stereo.partOf(frame: Rect): Rect? {
    val cut = cut(frame.width().coerceAtLeast(1), frame.height().coerceAtLeast(1))
    return Rect((cut.left * frame.width()).toInt(), (cut.top * frame.height()).toInt(), (cut.right * frame.width()).toInt(), (cut.bottom * frame.height()).toInt()).takeIf { !it.isEmpty }
}

private const val WIDTH = 320
private const val HEIGHT = 180
private const val LOOKS = 4
private const val BETWEEN_MS = 150L
private const val LOOKS_MS = 1_000L
/** Of 255: what compressing leaves of black. */
private const val BLACK = 20
/** A picture of 2.76:1 in one of 16:9, and one of 4:3: more is a dark scene. */
private const val MOST_Y = 0.19f
private const val MOST_X = 0.14f
