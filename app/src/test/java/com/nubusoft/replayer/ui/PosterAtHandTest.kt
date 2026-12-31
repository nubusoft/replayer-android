// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import coil3.request.ImageRequest
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A card doesn't write its title under a poster that is loaded already, by the name the loader keeps it under. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36])
class PosterAtHandTest {
    @get:Rule val screen = createComposeRule()

    @After fun close() = coil3.SingletonImageLoader.reset()

    @Test fun `only once it is loaded`() {
        fun poster() = File.createTempFile("poster", ".png").apply {
            deleteOnExit()
            outputStream().use { Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.let { "file://$it" }
        val (kept, other) = poster() to poster()
        val context = RuntimeEnvironment.getApplication()
        runBlocking { coil3.SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(kept).build()) }
        val at = mutableListOf<Boolean>()
        screen.setContent { at += listOf(posterAtHand(kept), posterAtHand(other), posterAtHand(null)) }
        screen.runOnIdle { assertEquals(listOf(true, false, false), at.take(3)) }
    }
}
