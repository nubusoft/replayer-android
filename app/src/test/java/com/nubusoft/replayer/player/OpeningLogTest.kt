// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [24, 36])
class OpeningLogTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun lines() = ShadowLog.getLogsForTag("replayer.opening").map { it.msg }
    private fun said(n: Int): List<String> { repeat(500) { if (lines().size >= n) return lines(); Thread.sleep(10) }; return lines() }

    @Before fun init() { com.nubusoft.replayer.data.Playback.device = DeviceAnswers(context) }
    @After fun quiet() = Chime.stop()

    @Test fun `each sound leaves one line, with its steps and why it was over`() {
        Chime.play(context, Opening.WOOD)
        Chime.stop()
        Chime.stop()
        val line = said(1).single()
        assertTrue(line, Regex("wood \\| before: volume \\d+/\\d+.*to \\[.*] of \\[.*] \\| focus granted \\+\\d+, start \\+\\d+, stopped \\+\\d+, played 0 ms \\| after: volume.*").matches(line))
    }

    @Test fun `no focus is told`() {
        shadowOf(context.getSystemService(AudioManager::class.java)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        Chime.play(context, Opening.SOFT)
        assertTrue(said(1).single().contains("| focus refused +"))
        assertTrue("nothing to wait for", Chime.begun)
    }

    @Test fun `one that takes the place of another says so, and silence says nothing`() {
        Chime.play(context, Opening.SOFT)
        Chime.play(context, Opening.SILENT)
        assertTrue(said(1).single().contains("replaced +"))
        assertEquals(1, lines().size)
    }
}
