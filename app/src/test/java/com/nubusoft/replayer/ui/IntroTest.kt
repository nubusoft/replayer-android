// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class IntroTest {
    @Test fun `only when the app opens afresh, for nothing in particular`() {
        assertTrue(opens(again = false, asked = false))
        assertFalse(opens(again = true, asked = false))
        assertFalse(opens(again = false, asked = true))
    }

    @Test fun `it waits for Home but not for ever, and lands before it goes`() {
        assertFalse(leaves(ready = true, shown = STILL_MS))
        assertTrue(leaves(ready = true, shown = 2_550))
        assertFalse(leaves(ready = false, shown = 5_699))
        assertTrue(leaves(ready = false, shown = 5_700))
    }

    @Test fun `keys do nothing under it, and none of a press reaches Home`() {
        fun key(action: Int, code: Int = KeyEvent.KEYCODE_DPAD_CENTER) = KeyEvent(action, code)
        val intro = Intro(true)
        for (code in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_BACK)) assertFalse(intro.onKey(key(KeyEvent.ACTION_DOWN, code)))
        assertTrue("the press that opened the app", intro.onKey(key(KeyEvent.ACTION_UP)))
        assertTrue(intro.onKey(key(KeyEvent.ACTION_DOWN)))
        assertTrue(intro.covers)
        intro.leaving = true
        assertTrue("held", intro.onKey(key(KeyEvent.ACTION_DOWN)))
        assertTrue(intro.onKey(key(KeyEvent.ACTION_UP)))
        assertFalse("the next one is Home's", intro.onKey(key(KeyEvent.ACTION_DOWN)))
    }
}
