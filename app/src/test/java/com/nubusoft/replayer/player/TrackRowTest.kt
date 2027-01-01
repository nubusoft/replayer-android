// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import com.nubusoft.replayer.ui.ReplayerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Standard B628: a track's name is one line, whole: it scrolls where it doesn't fit. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrackRowTest {
    @get:Rule val rule = createComposeRule()
    private val long = "Español (España) · 7.1 · TrueHD Atmos · Castellano TrueHD Atmos 7.1 (DCP 7.1 Remasterizado)"

    /** Which of the rows move: the first, with the focus if there are keys, the second, and a short one. */
    private fun moving(touch: Boolean): List<Boolean> {
        val mode = object : InputModeManager {
            override val inputMode = if (touch) InputMode.Touch else InputMode.Keyboard
            override fun requestInputMode(inputMode: InputMode) = false
        }
        val first = FocusRequester()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalInputModeManager provides mode) { ReplayerTheme { Column(Modifier.width(360.dp)) {
                CheckRow(long, "one", false, true, Modifier.focusRequester(first)) { }
                CheckRow("$long 2", "two", false, true, Modifier) { }
                CheckRow("English", "three", false, true, Modifier) { }
            } } }
        }
        rule.mainClock.advanceTimeBy(100)
        if (!touch) rule.runOnUiThread { first.requestFocus() }
        rule.mainClock.advanceTimeBy(500)
        val rows = listOf("one", "two", "three").map { rule.onNode(hasText(it)) }
        assertEquals("as high as a short one's", 1, rows.map { it.fetchSemanticsNode().size.height }.toSet().size)
        val layouts = ArrayList<TextLayoutResult>()
        rule.onNode(hasText(long), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        assertEquals(1, layouts.single().lineCount)
        assertFalse(layouts.single().isLineEllipsized(0))
        fun look() = rows.map { it.captureToImage().asAndroidBitmap() }
        val before = look()
        rule.mainClock.advanceTimeBy(4_000)
        return before.zip(look()) { a, b -> !a.sameAs(b) }
    }

    @Test fun `with keys only the row with the focus scrolls`() = assertEquals(listOf(true, false, false), moving(touch = false))

    @Test fun `by touch each row that doesn't fit scrolls`() = assertEquals(listOf(true, true, false), moving(touch = true))
}
