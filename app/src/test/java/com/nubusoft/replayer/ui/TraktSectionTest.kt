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
        state.value = TraktState.Linked(first = false, busy = true, problem = TraktProblem.NETWORK, synced = null)
        compose.waitForIdle()
        text("Sync now").assertIsNotEnabled()
        text("Linked. Syncing…").assertExists()
        text("Not synced yet.").assertExists()
        text("Trakt can't be reached. What is pending will be sent later.").assertExists()
    }

    /** B994 */
    @Test fun `on a phone the address opens in the device's browser`() {
        interfaceMode.value = InterfaceMode.TOUCH
        state.value = TraktState.Code("ABCD1234", "https://auth.trakt.tv/activate")
        compose.waitForIdle()
        press("Open Trakt")
        activity.onActivity {
            val opened = org.robolectric.Shadows.shadowOf(it).nextStartedActivity
            assertEquals(android.content.Intent.ACTION_VIEW to "https://auth.trakt.tv/activate", opened.action to opened.dataString)
            assertEquals("no app is named, this one included", null, opened.component)
        }
    }

    /** B996 */
    @Test fun `says when the last sync ended`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        android.provider.Settings.System.putString(context.contentResolver, android.provider.Settings.System.TIME_12_24, "24")
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        fun shown(at: java.time.LocalDateTime) { state.value = TraktState.Linked(first = false, busy = false, problem = null, synced = at.atZone(zone).toInstant()); compose.waitForIdle() }
        shown(today.atTime(17, 20))
        text("Linked.").assertExists()
        text("Last synced: 17:20").assertExists()
        shown(java.time.LocalDate.of(2026, 3, 5).atTime(9, 5))
        text("Last synced: Mar 5, 2026, 09:05").assertExists()
    }
}
