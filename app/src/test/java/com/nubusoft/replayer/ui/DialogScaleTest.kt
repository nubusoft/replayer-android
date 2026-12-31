// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B501: a dialog is drawn at the page's scale, with Material 3's measures. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class DialogScaleTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var activity: ActivityScenario<ComponentActivity>
    @After fun close() { activity.close(); interfaceMode.value = InterfaceMode.AUTO }

    /** Pixels for each of the page's units, there and in the dialogs. */
    private fun measure(mode: InterfaceMode, unit: Float) {
        interfaceMode.value = mode
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { a ->
            a.setContent {
                ReplayerTheme {
                    Text("page")
                    AskDialog({}, "title", confirm = { Text("yes") }, dismiss = { Text("no") }) { Text("question ".repeat(60)) }
                    WindowDialog({}) { Text("window") }
                    AppDialog({}) { Text("other") }
                }
            }
        }
        for (text in listOf("page", "title", "yes", "question", "window", "other")) {
            val layouts = mutableListOf<TextLayoutResult>()
            rule.onNode(hasText(text, substring = true)).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            assertEquals(text, unit, layouts.single().layoutInput.density.density, 0.001f)
        }
        fun left(text: String) = rule.onNode(hasText(text, substring = true)).fetchSemanticsNode().boundsInRoot.left
        val question = rule.onNode(SemanticsMatcher("the question") { it.config.getOrNull(SemanticsProperties.PaneTitle) == "title" }).fetchSemanticsNode()
        assertTrue("${question.size.width / unit} wide", question.size.width / unit in 279.5f..560.5f)
        assertEquals("the padding", 24f, (left("title") - question.boundsInRoot.left) / unit, 0.6f)
        assertTrue("the positive one is last", left("no") < left("yes"))
    }

    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch")
    @Test fun `on a TV`() = measure(InterfaceMode.TV, 2 * 0.9f)

    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @Test fun `on a tablet`() = measure(InterfaceMode.TOUCH, 2f)

    @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    @Test fun `on a phone`() = measure(InterfaceMode.TOUCH, 2f)
}
