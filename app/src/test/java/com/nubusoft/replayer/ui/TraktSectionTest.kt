// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import com.nubusoft.replayer.trakt.TraktProblem
import com.nubusoft.replayer.trakt.TraktSetup
import com.nubusoft.replayer.trakt.TraktState
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B993 to B997, with a remote. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi-notouch")
class TraktSectionTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val state = mutableStateOf<TraktState>(TraktState.Unlinked())
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private val done = ArrayList<String>()

    @Before fun remote() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        interfaceMode.value = InterfaceMode.TV
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { it.setContent {
            ReplayerTheme { TraktBlock(state.value, { done += "link" }, { done += "cancel" }, { done += it.name }, { done += "sync" }, { done += "unlink" }) }
        } }
    }

    @After fun close() = activity.close()

    private fun text(t: String) = compose.onNodeWithText(t)
    private fun press(t: String) { text(t).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }

    @Test fun `the focus follows what it asks for, and deleting is asked about`() {
        text("Link Trakt").performSemanticsAction(SemanticsActions.RequestFocus)
        text("Link Trakt").assertIsFocused()
        press("Link Trakt")
        state.value = TraktState.Starting
        compose.waitForIdle()
        text("Cancel").assertIsFocused()
        state.value = TraktState.Code("ABCD1234", "https://trakt.tv/activate")
        compose.waitForIdle()
        text("Open https://trakt.tv/activate and enter this code:").assertExists()
        text("ABCD1234").assertExists()
        text("Open Trakt").assertDoesNotExist()
        text("Cancel").assertIsFocused()
        state.value = TraktState.Choose
        compose.waitForIdle()
        text("Merge both").assertIsFocused()
        press("Use only Trakt's")
        text("Cancel").assertIsFocused()
        assertEquals("not without an answer", listOf("link"), done)
        press("Delete and use Trakt's")
        assertEquals(TraktSetup.DISCARD.name, done.last())
        state.value = TraktState.Linked(first = false, busy = true, problem = TraktProblem.NETWORK)
        compose.waitForIdle()
        text("Sync now").assertIsNotEnabled()
        text("Linked. Syncing…").assertExists()
        text("Trakt can't be reached. What is pending will be sent later.").assertExists()
    }
}
