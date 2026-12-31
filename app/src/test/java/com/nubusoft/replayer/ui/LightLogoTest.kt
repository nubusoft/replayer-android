// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** B304: a title's logo as each kind of theme draws it. */
@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36])
class LightLogoTest {
    @get:Rule val rule = createComposeRule()

    @After fun close() { chosenTheme.value = themeOf(null); coil3.SingletonImageLoader.reset() }

    private var told = 0
    /** The middle of a logo all of [colour], over grey. */
    private fun drawn(colour: Int, theme: String): Int {
        chosenTheme.value = themeOf(theme)
        val picture = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }.asImage()
        coil3.SingletonImageLoader.setUnsafe(coil3.ImageLoader.Builder(RuntimeEnvironment.getApplication()).components {
            add(coil3.intercept.Interceptor { coil3.request.SuccessResult(picture, it.request, coil3.decode.DataSource.MEMORY) })
        }.build())
        rule.setContent {
            Box(Modifier.size(100.dp).background(androidx.compose.ui.graphics.Color.Gray).testTag("page")) { TitleLogo(url(colour), "", Modifier.size(100.dp), onLoaded = { told++ }) }
        }
        // Its pixels are read on another thread.
        repeat(20) { rule.waitForIdle(); Thread.sleep(20) }
        val p = rule.onNodeWithTag("page").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }
        return Color.rgb((p.red * 255).toInt(), (p.green * 255).toInt(), (p.blue * 255).toInt())
    }
    private fun url(colour: Int) = "https://image.tmdb.org/t/p/w500/$colour.png"

    @Test fun `a light theme draws a dark one as it is`() {
        assertEquals(Color.BLACK, drawn(Color.BLACK, "light"))
        assertEquals(url(Color.BLACK), readableLogo(url(Color.BLACK)))
        assertEquals(1, told)
    }

    @Test fun `a light theme writes the title in place of a light one, which a dark theme shows`() {
        assertEquals(Color.GRAY and 0xFFF0F0F0.toInt(), drawn(Color.WHITE, "light") and 0xFFF0F0F0.toInt())
        assertNull(readableLogo(url(Color.WHITE)))
        assertEquals("never said to be there", 0, told)
        chosenTheme.value = themeOf(null)
        assertEquals(url(Color.WHITE), readableLogo(url(Color.WHITE)))
    }

    @Test fun `a dark theme draws a black one in white`() = assertEquals(Color.WHITE, drawn(Color.BLACK, "graphite"))
}
