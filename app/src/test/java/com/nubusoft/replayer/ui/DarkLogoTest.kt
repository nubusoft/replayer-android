// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** B304: which logos would be lost over a dark picture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36])
class DarkLogoTest {
    private fun logo(vararg pixels: Int) = Bitmap.createBitmap(pixels, pixels.size, 1, Bitmap.Config.ARGB_8888)

    @Test fun `only what is seen of it counts`() {
        assertEquals(0f, meanLightness(logo(Color.BLACK, Color.TRANSPARENT, 0x20FFFFFF))!!, 0f)
        assertEquals(1f, meanLightness(logo(Color.WHITE, Color.TRANSPARENT))!!, 0.001f)
        assertEquals(0.5f, meanLightness(logo(Color.WHITE, Color.BLACK))!!, 0.001f)
        assertNull(meanLightness(logo(Color.TRANSPARENT)))
    }

    @Test fun `a deep blue is dark and a red one isn't light`() {
        assertTrue(meanLightness(logo(Color.BLUE))!! < Specs.TitlePage.LOGO_DARK)
        assertTrue(meanLightness(logo(Color.RED))!! < Specs.TitlePage.LOGO_DARK)
        assertTrue(meanLightness(logo(Color.GREEN))!! > Specs.TitlePage.LOGO_DARK)
    }

    private fun look(vararg pixels: Int) = logoLook(logo(*pixels))
    private fun many(vararg of: Pair<Int, Int>) = of.flatMap { (n, colour) -> List(n) { colour } }.toIntArray()

    @Test fun `a dark one that is black or grey is white`() {
        assertEquals(LogoLook.White, look(Color.BLACK, Color.TRANSPARENT, 0x80000000.toInt()))
        assertEquals("a dark grey too", LogoLook.White, look(Color.rgb(40, 42, 48)))
        assertEquals("not dark", LogoLook.AsItIs, look(Color.GRAY, Color.TRANSPARENT))
        assertEquals("nothing seen", LogoLook.Light, look(Color.TRANSPARENT))
    }

    @Test fun `from 60 percent on it is too light for a light theme`() {
        assertEquals(LogoLook.Light, look(Color.WHITE, Color.TRANSPARENT))
        assertEquals(LogoLook.Light, look(Color.rgb(153, 153, 153)))
        assertEquals(LogoLook.AsItIs, look(Color.rgb(152, 152, 152)))
    }

    /** 67.59.0: Resident Evil's red, a navy and a bottle green. */
    @Test fun `a dark one with a colour of its own keeps it`() {
        for (colour in listOf(Color.rgb(195, 1, 1), Color.rgb(10, 20, 80), Color.rgb(8, 60, 30))) assertTrue(look(colour, Color.TRANSPARENT) is LogoLook.Glowing)
        assertEquals("39 apart", LogoLook.White, look(Color.rgb(39, 0, 0)))
        assertTrue("40 apart", look(Color.rgb(40, 0, 0)) is LogoLook.Glowing)
    }

    @Test fun `one of several colours keeps them`() {
        assertTrue(look(*many(80 to Color.BLACK, 20 to Color.RED)) is LogoLook.Glowing)
        assertTrue("black in a light edge", look(*many(85 to Color.BLACK, 15 to Color.WHITE)) is LogoLook.Glowing)
        assertTrue("a small mark", look(*many(98 to Color.BLACK, 2 to Color.RED)) is LogoLook.Glowing)
        assertEquals("what the edges leave doesn't count", LogoLook.White, look(*many(199 to Color.BLACK, 1 to Color.RED)))
    }

    @Test fun `the pixels of each are read once`() = kotlinx.coroutines.runBlocking {
        val looks = LogoLooks()
        var read = 0
        suspend fun ask(url: String, width: Int = 2) = looks.of(url, width, 1) { read++; logo(Color.BLACK, Color.BLACK) }
        assertEquals(listOf(LogoLook.White, LogoLook.White), listOf(ask("a"), ask("a")))
        assertEquals(1, read)
        ask("b"); ask("a", width = 4)
        assertEquals("another logo, and another size", 3, read)
        assertEquals("one that can't be read is asked for again", LogoLook.AsItIs, looks.of("c", 2, 1) { null })
        assertEquals(LogoLook.White, ask("c"))
    }

    /** 67.49.1: 48 from the mean, in a straight line. */
    @Test fun `how far from their mean is the standard's figure`() {
        fun one(a: Int, b: Int) = ofOneColour(logo(*many(50 to a, 50 to b)))
        assertTrue(one(Color.BLACK, Color.rgb(96, 0, 0)))
        assertTrue(!one(Color.BLACK, Color.rgb(98, 0, 0)))
        // 28 on each is 48.5 away.
        assertTrue(one(Color.BLACK, Color.rgb(54, 54, 54)))
        assertTrue(!one(Color.BLACK, Color.rgb(56, 56, 56)))
        assertTrue("half opaque is the same red", one(0x80600000.toInt(), Color.rgb(96, 0, 0)))
    }

    @get:Rule val screen = createComposeRule()

    /** White at 35 %, around the logo where it is drawn and no further. */
    @Test fun `the glow follows its shape`() {
        val black = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        screen.setContent {
            Box(Modifier.size(200.dp, 100.dp).background(androidx.compose.ui.graphics.Color.Black).testTag("page")) {
                // 80 x 40 of these 160 x 40, at the left.
                Box(Modifier.offset(20.dp, 30.dp).size(160.dp, 40.dp).logoGlow(black, Alignment.CenterStart))
            }
        }
        val page = screen.onNodeWithTag("page").captureToImage().toPixelMap()
        fun at(x: Int, y: Int) = page[x * page.width / 200, y * page.height / 100].red
        assertEquals(0.35f, at(60, 50), 0.02f)
        assertTrue("${at(18, 50)}", at(18, 50) in 0.02f..0.3f)
        assertEquals("far from it", 0f, at(130, 50), 0.01f)
        assertEquals(0f, at(5, 50), 0.01f)
    }
}
