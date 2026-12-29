// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PosterDetailsTest {
    @Test fun `it opens at the right while it fits, then at the left`() {
        assertEquals(List(7) { 2 } + List(2) { -2 }, (0..8).map { opening(it, 9, 2) })
        assertEquals(List(6) { 3 } + List(3) { -3 }, (0..8).map { opening(it, 9, 3) })
    }

    @Test fun `with few columns it takes the wider side`() = assertEquals(listOf(3, 2, -2, -3), (0..3).map { opening(it, 4, 3) })

    @Test fun `off, nothing moves`() = assertEquals(List(9) { 0 }, (0..8).map { opening(it, 9, 0) })
}
