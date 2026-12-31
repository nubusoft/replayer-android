// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleStyleTest {
    @Test fun defaultsMatchTheLgApp() {
        val s = SubtitleStyle()
        assertEquals(0xFFFFFFFF.toInt(), s.textArgb)
        assertEquals(0x7F000000, s.backgroundArgb)
    }

    @Test fun opacityGoesIntoAlpha() {
        assertEquals(0x3FFFEB3B, SubtitleStyle.argb("yellow", 25))
        assertEquals(0x00000000, SubtitleStyle.argb("black", 0))
    }

    @Test fun unknownColourFallsBackToWhite() {
        assertEquals(0xFFFFFFFF.toInt(), SubtitleStyle.argb("nope", 100))
    }

    @Test fun sizeScalesMedia3Default() {
        assertEquals(0.0533f, SubtitleStyle().fraction, 1e-6f)
        assertEquals(0.0533f * 2, SubtitleStyle(size = 200).fraction, 1e-6f)
    }
}
