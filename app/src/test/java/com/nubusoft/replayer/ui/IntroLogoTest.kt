// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.nubusoft.replayer.player.Opening
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The opening draws the logo where Replayer for LG does: in the middle of a screen of 960 by 540, whatever the theme. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, sdk = [36], qualifiers = "w960dp-h540dp-land-television-mdpi")
class IntroLogoTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun screen(ms: Long): PixelMap {
        rule.mainClock.autoAdvance = false
        rule.setContent { ReplayerTheme { IntroScreen(Intro(true), Opening.SILENT) { false } } }
        rule.mainClock.advanceTimeBy(ms)
        return rule.onAllNodes(isRoot())[0].captureToImage().toPixelMap()
    }

    private fun Color.near(other: Color) = listOf(red - other.red, green - other.green, blue - other.blue).all { it in -0.06f..0.06f }

    @Test fun `barely lit, and then whole`() {
        val rest = screen(100)
        val middle = rest[480, 253]
        assertTrue("$middle", middle.red in 0.1f..0.3f)
    }

    @Test fun `the whole logo and the name, in its own colours`() {
        Settings.Global.putFloat(rule.activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val all = screen(4_000)
        // In units of the logo's canvas of 108, whose 200 dp begin at 380, 153.
        fun at(x: Float, y: Float) = all[(380 + x * 200 / 108).toInt(), (153 + y * 200 / 108).toInt()]
        assertEquals(Color.White, at(54f, 53f))
        assertTrue("arrow ${at(75f, 39f)}", at(75f, 39f).near(Color(0xFF3DFFC5)))
        assertTrue("ring's foot ${at(36.3f, 71.7f)}", at(36.3f, 71.7f).let { it.blue > 0.9f && it.red > 0.35f && it.green < 0.55f })
        assertTrue("the gap", at(77.3f, 46f).near(Tokens.background))
        val name = (432 until 528).flatMap { x -> (374 until 387).map { y -> all[x, y] } }
        assertTrue("name", name.any { it.near(Color(0xFF7C5CFF)) } && name.any { it.near(Color(0xFF3DFFC5)) })
    }
}
