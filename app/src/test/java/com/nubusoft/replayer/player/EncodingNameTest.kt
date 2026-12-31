// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.media.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B640: what the output takes is written by the system's own names. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class EncodingNameTest {
    @Test fun `each format has the system's name, and one without any its number`() {
        assertEquals("ENCODING_DOLBY_MAT", encodingName(AudioFormat.ENCODING_DOLBY_MAT))
        assertEquals("ENCODING_PCM_16BIT", encodingName(AudioFormat.ENCODING_PCM_16BIT))
        assertEquals("ENCODING_OPUS", encodingName(AudioFormat.ENCODING_OPUS))
        assertEquals("#9999", encodingName(9999))
    }
}
