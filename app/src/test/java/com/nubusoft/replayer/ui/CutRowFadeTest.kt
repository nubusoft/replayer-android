// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CutRowFadeTest {
    @Test fun onlyACutRowFades() {
        assertEquals(0f, cutRowFade(emptyList(), 32f))
        assertEquals("at rest", 0f, cutRowFade(listOf(0, 300), 32f))
        assertEquals("first row further down", 0f, cutRowFade(listOf(10, 300), 32f))
        assertEquals(32f, cutRowFade(listOf(-100, 200), 32f))
        assertEquals("never into the next one", 12f, cutRowFade(listOf(-288, 12), 32f))
        assertEquals("barely cut: its name stays", 3f, cutRowFade(listOf(-3, 300), 32f))
        assertEquals("a row taller than the screen", 32f, cutRowFade(listOf(-100), 32f))
    }
}
