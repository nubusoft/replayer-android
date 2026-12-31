// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Moving the focus along a grid composes the cells it leaves and enters again, not the whole screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class FocusPlaceTest {
    @get:Rule val screen = createComposeRule()

    @Test fun `only the cells it changes for`() {
        val restore = FocusRestore()
        val grid = LazyGridState()
        val composed = mutableListOf<Int>()
        val places = mutableMapOf<Int, FocusRestore.Place>()
        screen.setContent {
            LazyVerticalGrid(GridCells.Fixed(4), Modifier.size(200.dp), grid) {
                items(40) { i ->
                    val place = restore.placeOf(i, grid)
                    SideEffect { composed += i; places[i] = place }
                    Box(Modifier.size(50.dp))
                }
            }
        }
        screen.runOnIdle { composed.clear(); restore.focused(1) }
        screen.runOnIdle {
            assertEquals(setOf(0, 1), composed.toSet())
            assertEquals(FocusRestore.Place(entry = true, last = false), places[0])
            assertEquals(FocusRestore.Place(entry = false, last = true), places[1])
        }
    }
}
