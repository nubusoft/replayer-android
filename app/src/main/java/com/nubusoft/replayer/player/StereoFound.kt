// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi

/* Where a file says that it is in 3D, and how it keeps its two eyes (standard F124): its name or its header. */

/** "3D" alone may be the title, and SBS alone a television channel. In two steps: as one expression it would go through the rest of the text again for each `3D` in it. */
internal fun stereoIn(text: String): Stereo? = text.lineSequence().firstNotNullOfOrNull { line -> THREE_D.find(line)?.let { PACKED.find(line, it.range.last + 1) } }
    ?.let { Stereo(if (it.groupValues[2].equals("SBS", ignoreCase = true)) StereoLayout.SIDE_BY_SIDE else StereoLayout.OVER_UNDER) }

private val THREE_D = Regex("""\b3D\b""", RegexOption.IGNORE_CASE)
private val PACKED = Regex("""\b(H|HALF|F|FULL)?[-. ]?(SBS|OU|TAB)\b""", RegexOption.IGNORE_CASE)

/** By the header. An MKV also says when the right eye comes first ([FromFile]). */
@get:OptIn(UnstableApi::class)
internal val Format.stereo: Stereo?
    get() = when (stereoMode) {
        C.STEREO_MODE_LEFT_RIGHT -> StereoLayout.SIDE_BY_SIDE
        C.STEREO_MODE_TOP_BOTTOM -> StereoLayout.OVER_UNDER
        else -> null
    }?.let { Stereo(it, (customData as? FromFile)?.rightFirst == true) }

/** Both eyes are in its picture, by the header. Where the second is a stream of its own (MV-HEVC), what is decoded is a whole 2D picture (B328). */
@get:OptIn(UnstableApi::class)
internal val Format.threeD: Boolean get() = stereo != null || stereoMode == C.STEREO_MODE_STEREO_MESH
