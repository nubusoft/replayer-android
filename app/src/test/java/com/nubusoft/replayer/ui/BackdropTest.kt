// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A picture baked with its washes looks as it does with each laid over it on screen. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w960dp-h1000dp-mdpi")
class BackdropTest(private val name: String) {
    companion object {
        private val dark = Color(0xFF0B0B10) to Color(0xB3FFFFFF)
        private val light = Color(0xFFF6F6F8) to Color(0xB3101014)
        private fun look(w: Int, h: Int, phone: Boolean, dim: Float, alignment: Alignment, colours: Pair<Color, Color>) =
            BackdropLook(IntSize(w, h), phone, dim, alignment, colours.first, colours.second)

        /** What is baked, and the size of the picture it is made of. */
        private val cases = mapOf(
            "Home on a TV" to (look(960, 540, false, 0f, Alignment.Center, dark) to IntSize(960, 540)),
            "a grid" to (look(960, 540, false, 0.5f, Alignment.Center, dark) to IntSize(960, 540)),
            "a poster, cropped" to (look(960, 540, false, 0f, Specs.Hero.posterCrop, dark) to IntSize(500, 750)),
            "a light theme" to (look(960, 540, false, 0f, Alignment.Center, light) to IntSize(960, 540)),
            "a tablet" to (look(900, 675, false, 0f, Alignment.Center, dark) to IntSize(960, 540)),
            "a phone" to (look(360, 780, true, 0.35f, Alignment.Center, dark) to IntSize(960, 540)),
        )

        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun all() = cases.keys.map { arrayOf<Any>(it) }
    }

    private val look = cases.getValue(name).first
    private val picture = cases.getValue(name).second

    @get:Rule val screen = createComposeRule()

    /** Bright at the top right, dark at the bottom left, with some blue. */
    private fun picture() = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).apply {
        for (y in 0 until height) for (x in 0 until width) setPixel(x, y, android.graphics.Color.rgb(255 * x / width, 255 - 255 * y / height, 120))
    }

    @Test fun `it looks the same`() {
        val photo = picture()
        val made = bake(photo, look)
        screen.setContent {
            Box(Modifier.requiredSize(with(LocalDensity.current) { look.size.width.toDp() }, with(LocalDensity.current) { look.size.height.toDp() }).testTag("page")) { Layers(photo, made) }
        }
        val before = screen.onNodeWithTag("page").captureToImage().toPixelMap()
        val after = made.image.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false).asImageBitmap().toPixelMap()
        assertEquals(name, look.size, IntSize(after.width, after.height))
        var most = 0f
        for (y in 0 until after.height step 7) for (x in 0 until after.width step 7) {
            val (a, b) = before[x, y] to after[x, y]
            most = maxOf(most, abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))
            assertEquals(1f, b.alpha, 0f)
        }
        // Each layer rounds to a whole step of 255.
        assertTrue("$name: ${most * 255} of 255", most * 255 <= 3.01f)
    }

    /** The page itself: the first picture, and the next one once it has faded in. */
    @Test fun `it is what the page shows`() {
        val files = listOf(Color.White, Color(0xFF204060)).mapIndexed { i, c ->
            java.io.File.createTempFile("backdrop$i", ".png").apply {
                deleteOnExit()
                outputStream().use { out -> Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).apply { eraseColor(c.toArgb()) }.compress(Bitmap.CompressFormat.PNG, 100, out) }
            }
        }
        var url by mutableStateOf("file://${files[0]}")
        lateinit var colours: Pair<Color, Color>
        var phone = false
        screen.setContent {
            colours = Tokens.background to Tokens.textSecondary
            phone = isPhone()
            Box(Modifier.requiredSize(with(LocalDensity.current) { look.size.width.toDp() }, with(LocalDensity.current) { look.size.height.toDp() }).testTag("page")) { Backdrop(url, look.dim, look.alignment) }
        }
        for (f in files) {
            url = "file://$f"
            val made = bake(android.graphics.BitmapFactory.decodeFile(f.path), look.copy(phone = phone, background = colours.first, text = colours.second)).image
                .asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false).asImageBitmap().toPixelMap()
            fun off(): Float {
                val page = screen.onNodeWithTag("page").captureToImage().toPixelMap()
                return listOf(0.1f to 0.1f, 0.9f to 0.1f, 0.5f to 0.5f, 0.1f to 0.9f, 0.9f to 0.9f).maxOf { (x, y) ->
                    val (a, b) = page[(x * page.width).toInt(), (y * page.height).toInt()] to made[(x * made.width).toInt(), (y * made.height).toInt()]
                    maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue)) * 255
                }
            }
            screen.waitUntil(5_000) { off() <= 1.01f }
        }
    }

    /** The layers one by one, as they were drawn before. */
    @androidx.compose.runtime.Composable
    private fun Layers(photo: Bitmap, made: BakedBackdrop) = Box(Modifier.fillMaxSize().background(look.background)) {
        fun wash(alpha: Float) = look.background.copy(alpha = alpha)
        Image(photo.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = look.alignment)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to wash(0.6f), 0.45f to wash(0.3f), 0.7f to Color.Transparent)))
        if (look.dim > 0f) Box(Modifier.fillMaxSize().background(wash(look.dim)))
        if (made.side > 0f) Box(
            Modifier.fillMaxSize().then(
                if (look.phone) Modifier.background(wash(made.side))
                else Modifier.background(Brush.horizontalGradient(0f to wash(made.side), 0.7f to wash(made.side), 1f to Color.Transparent)),
            ),
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.47f to Color.Transparent, 0.65f to wash(0.25f), 0.83f to wash(0.65f), 1f to wash(0.88f))))
        if (made.bottom > 0f && !look.phone) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.47f to Color.Transparent, 0.62f to wash(made.bottom), 1f to wash(made.bottom))))
    }
}
