// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nubusoft.replayer.player.Chime
import com.nubusoft.replayer.player.Opening
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** Leaving the app before the opening's sound has begun, and coming back (standard B165). Nothing really sounds here. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class IntroSoundTest {
    @get:Rule val rule = createComposeRule()

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }
    private val intro = Intro(true)

    private fun to(state: Lifecycle.State) = rule.runOnUiThread { owner.registry.currentState = state }
    /** How many sounds were asked to play. */
    private fun starts(): Int {
        Thread.sleep(300)
        return ShadowLog.getLogsForTag("replayer.opening").count { "start +" in it.msg }
    }

    private fun open(opening: Opening = Opening.WOOD) {
        rule.mainClock.autoAdvance = false
        to(Lifecycle.State.RESUMED)
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { if (intro.covers) IntroScreen(intro, opening) { false } }
        }
        rule.mainClock.advanceTimeBy(1_000)
    }

    @Before fun fresh() { Chime.stop(); Chime.play(androidx.test.core.app.ApplicationProvider.getApplicationContext(), Opening.SILENT); ShadowLog.clear() }
    @After fun quiet() = Chime.stop()

    @Test fun `back while the logo would still show, it plays`() {
        open()
        to(Lifecycle.State.CREATED)
        rule.mainClock.advanceTimeBy(500)
        assertTrue(intro.covers)
        assertTrue("nothing while it is away", Chime.missed)
        to(Lifecycle.State.RESUMED)
        rule.mainClock.advanceTimeBy(2_500)
        assertTrue(intro.covers)
        rule.runOnUiThread { Chime.stop() }
        assertEquals(2, starts())
    }

    @Test fun `back too late, neither the logo nor the sound`() {
        open()
        to(Lifecycle.State.CREATED)
        rule.mainClock.advanceTimeBy(10_000)
        to(Lifecycle.State.RESUMED)
        rule.mainClock.advanceTimeBy(100)
        assertFalse(intro.covers)
        assertTrue(Chime.missed)
        assertTrue(starts() <= 1)
    }

    @Test fun `with no sound to play, leaving ends it`() {
        open(Opening.SILENT)
        to(Lifecycle.State.CREATED)
        rule.mainClock.advanceTimeBy(100)
        assertFalse(intro.covers)
        assertEquals(0, starts())
    }

    @Test fun `a sound that doesn't begin holds the logo back for one second`() {
        open()
        // Lit at 1.3 s at the latest, and still 2.45 s later.
        rule.mainClock.advanceTimeBy(2_300)
        assertTrue("it waited", intro.moving)
        rule.mainClock.advanceTimeBy(700)
        assertFalse(intro.moving)
        assertFalse("nor is the sound given up", Chime.missed)
    }

    @Test fun `staying in front it is asked for once`() {
        open()
        rule.mainClock.advanceTimeBy(3_000)
        rule.runOnUiThread { Chime.stop() }
        assertEquals(1, starts())
    }
}
