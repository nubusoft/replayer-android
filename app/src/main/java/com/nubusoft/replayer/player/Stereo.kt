// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

/** How a 3D file stores its two eyes (standard F124), for showing one of them (B328). */
enum class StereoLayout { SIDE_BY_SIDE, OVER_UNDER }

/** A 3D file's layout and which eye comes first. */
data class Stereo(val layout: StereoLayout, val rightFirst: Boolean = false)

/** The part of the frame to show, as fractions of it (left, top, right, bottom), and the shape to show it at. */
data class StereoCut(val left: Float, val top: Float, val right: Float, val bottom: Float, val aspect: Float)

/** One eye of a [width] x [height] frame (B328): squeezed halves are stretched back to the frame's shape. */
fun Stereo.cut(width: Int, height: Int): StereoCut {
    val frame = width.toFloat() / height
    return when (layout) {
        StereoLayout.SIDE_BY_SIDE -> {
            val l = if (rightFirst) 0.5f else 0f
            StereoCut(l, 0f, l + 0.5f, 1f, if (frame < 3f) frame else frame / 2)
        }
        StereoLayout.OVER_UNDER -> {
            val t = if (rightFirst) 0.5f else 0f
            StereoCut(0f, t, 1f, t + 0.5f, if (frame > 1.2f) frame else frame * 2)
        }
    }
}
