// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PosterDetailsTest {
    private fun row(focused: Int, wide: Int) = (0..8).map { aside(it, focused, 9, wide) }

    @Test fun `it is narrower with no synopsis, and never wider than the row leaves`() {
        assertEquals(listOf(3, 2), listOf(panelWidth(true, 9), panelWidth(false, 9)))
        assertEquals(listOf(2, 1, 0), listOf(panelWidth(true, 3), panelWidth(false, 2), panelWidth(false, 1)))
    }

    @Test fun `with room at the right only the posters there move`() {
        assertEquals(List(4) { 0 } + List(5) { 2 }, row(3, 2))
        assertEquals(List(6) { 0 } + List(3) { 3 }, row(5, 3))
    }

    @Test fun `near the row's end the focused one and those before it go left by what is missing`() {
        assertEquals(List(8) { -1 } + 1, row(7, 2))
        assertEquals(List(9) { -2 }, row(8, 2))
        assertEquals(List(9) { -3 }, row(8, 3))
    }
}
