// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/** B18: what holding a key does, at the app's own times. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w960dp-h540dp-land-television-xhdpi-notouch")
class HeldKeysTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private lateinit var window: View
    /** What the app was handed: the key's repeat count, or -1 for its release. */
    private val got = mutableListOf<Int>()

    @Before fun open() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { window = it.window.decorView }
    }

    @After fun close() { activity.close() }

    private fun send(action: Int, code: Int, repeat: Int = 0) =
        HeldKeys.dispatch(KeyEvent(0, 0, action, code, repeat), window) { got += if (it.action == KeyEvent.ACTION_UP) -1 else it.repeatCount; true }
    private fun down(code: Int, repeat: Int = 0) = send(KeyEvent.ACTION_DOWN, code, repeat)
    private fun up(code: Int) = send(KeyEvent.ACTION_UP, code)
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun `an arrow repeats after 500 ms, every 50 ms, whatever the system does`() {
        for (code in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND)) {
            got.clear()
            down(code)
            pass(400)
            assertTrue("the system's own is dropped", down(code, repeat = 1))
            pass(99)
            assertEquals(listOf(0), got)
            pass(1)
            assertEquals(listOf(0, 1), got)
            pass(100)
            assertEquals(listOf(0, 1, 2, 3), got)
            up(code)
            pass(1_000)
            assertEquals(listOf(0, 1, 2, 3, -1), got)
        }
    }

    @Test fun `it stops after 30 s`() {
        down(KeyEvent.KEYCODE_DPAD_DOWN)
        pass(29_999)
        val before = got.size
        assertEquals(1 + 590, before)
        pass(5_000)
        assertEquals(before, got.size)
        up(KeyEvent.KEYCODE_DPAD_DOWN)
    }

    @Test fun `another arrow takes over`() {
        down(KeyEvent.KEYCODE_DPAD_LEFT)
        pass(600)
        got.clear()
        down(KeyEvent.KEYCODE_DPAD_RIGHT)
        pass(499)
        assertEquals(listOf(0), got)
        up(KeyEvent.KEYCODE_DPAD_RIGHT)
        up(KeyEvent.KEYCODE_DPAD_LEFT)
    }

    @Test fun `Back and the play keys act once`() {
        for (code in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE)) {
            got.clear()
            down(code)
            for (i in 1..5) { pass(300); down(code, repeat = i) }
            up(code)
            assertEquals(listOf(0, -1), got)
        }
    }

    @Test fun `OK acts when let go, and held 500 ms does nothing`() {
        val ok = KeyEvent.KEYCODE_DPAD_CENTER
        down(ok)
        pass(499)
        assertEquals(emptyList<Int>(), got)
        up(ok)
        assertEquals(listOf(0, -1), got)
        got.clear()
        down(ok)
        pass(500)
        for (i in 1..5) down(ok, repeat = i)
        up(ok)
        assertEquals(emptyList<Int>(), got)
    }

    @Test fun `the rest is the system's`() {
        down(KeyEvent.KEYCODE_VOLUME_UP)
        down(KeyEvent.KEYCODE_VOLUME_UP, repeat = 1)
        up(KeyEvent.KEYCODE_VOLUME_UP)
        assertEquals(listOf(0, 1, -1), got)
    }

    private fun press(root: () -> View, held: Long) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            activity.onActivity { root().dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_CENTER)) }
            if (action == KeyEvent.ACTION_DOWN) pass(held)
        }
        rule.waitForIdle()
    }

    @Test fun `a card has a short OK and a long one`() {
        var short = 0
        var long = 0
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent {
                    ReplayerTheme {
                        val focus = remember { FocusRequester() }
                        Box(Modifier.size(100.dp).focusCard({ short++ }, focus, onLongClick = { long++ }))
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    }
                }
            })
        }
        rule.waitForIdle()
        fun ok(held: Long) {
            activity.onActivity { a -> HeldKeys.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER), window, a::dispatchKeyEvent) }
            pass(held)
            activity.onActivity { a -> HeldKeys.dispatch(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER), window, a::dispatchKeyEvent) }
            rule.waitForIdle()
        }
        ok(held = 100)
        assertEquals(1 to 0, short to long)
        ok(held = 500)
        assertEquals(1 to 1, short to long)
    }

    @Test fun `a dialog's buttons too`() {
        var pressed = 0
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent {
                    ReplayerTheme {
                        val focus = remember { FocusRequester() }
                        AskDialog({}, "?", confirm = { TvTextButton({ pressed++ }, Modifier.focusRequester(focus)) { Text("OK") } }) { LaunchedEffect(Unit) { focus.requestFocus() } }
                    }
                }
            })
        }
        rule.waitForIdle()
        val dialog = { ShadowDialog.getLatestDialog().window!!.decorView }
        press(dialog, held = 100)
        assertEquals(1, pressed)
        press(dialog, held = 500)
        assertEquals(1, pressed)
        press(dialog, held = 100)
        assertEquals(2, pressed)
    }
}
