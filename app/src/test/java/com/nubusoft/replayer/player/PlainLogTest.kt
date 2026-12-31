// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.media3.common.Format
import androidx.media3.common.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.IOException
import java.net.ConnectException

/** F5: nothing in a released app's log says what is watched or from where. */
class PlainLogTest {
    @Test fun anErrorIsLoggedByItsKindAlone() {
        val lines = mutableListOf<String>()
        val to = object : Log.Logger {
            override fun d(tag: String, message: String, throwable: Throwable?) { lines += "$message $throwable" }
            override fun i(tag: String, message: String, throwable: Throwable?) { lines += "$message $throwable" }
            override fun w(tag: String, message: String, throwable: Throwable?) { lines += "$message $throwable" }
            override fun e(tag: String, message: String, throwable: Throwable?) { lines += "$message $throwable" }
        }
        PlainLog(to).e("ExoPlayerImplInternal", "Playback error", IOException("Avatar.2009.mkv", ConnectException("Failed to connect to cdn.test/192.0.2.1:443")))
        PlainLog(to).w("x", "no error", null)
        assertEquals(listOf("Playback error < IOException < ConnectException null", "no error null"), lines)
    }

    @Test fun aTrackIsLoggedWithoutItsNames() {
        val facts = Format.Builder().setId("Avatar").setLabel("Avatar by Group").setSampleMimeType("video/hevc").setWidth(3840).setHeight(2160).setLanguage("es").build().facts()
        assertFalse(facts, "Avatar" in facts)
        assertEquals("video/hevc codecs=null 3840x2160 -1ch -1Hz -1bps lang=es", facts)
    }
}
