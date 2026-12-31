// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Touch and keys on one text field: a phone or tablet with a keyboard uses both. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class TextInputTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var text by mutableStateOf("")

    /** Robolectric doesn't tell a window already open that keys have taken over from touch. */
    private object Mode : InputModeManager {
        override var inputMode by mutableStateOf(InputMode.Touch)
        override fun requestInputMode(inputMode: InputMode) = false
    }

    private fun touch(on: Boolean) { Mode.inputMode = if (on) InputMode.Touch else InputMode.Keyboard; rule.waitForIdle() }

    private fun open() = rule.setContent {
        ReplayerTheme { CompositionLocalProvider(LocalInputModeManager provides Mode) { Column { TvTextButton({}) { androidx.compose.material3.Text("Before") }; TextInput(text, { text = it }, "Key") } } }
    }

    @Test fun `typing on a keyboard after a tap stays in the field`() {
        touch(true)
        open()
        val field = rule.onNode(hasSetTextAction())
        field.performClick()
        field.assertIsFocused()
        touch(false) // what Android does at the first key
        field.assertIsFocused()
    }

    @Test fun `a remote passing over the field doesn't enter it`() {
        touch(false)
        open()
        val field = rule.onNode(hasSetTextAction())
        runCatching { field.performSemanticsAction(SemanticsActions.RequestFocus) }
        rule.waitForIdle()
        field.assertIsNotFocused()
    }
}
