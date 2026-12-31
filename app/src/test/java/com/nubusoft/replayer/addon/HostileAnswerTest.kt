// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import com.nubusoft.replayer.catalog.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** F175: what an addon answers to break whoever reads it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class HostileAnswerTest {
    private fun read(text: String) = jsonOf(text.toByteArray())

    @Test fun `an answer too deep for the reader is a bad one, however the depth is hidden`() {
        for (hidden in HIDDEN) {
            val body = hidden.toByteArray()
            assertNull(jsonOf(body))
            assertEquals(Refusal.MANIFEST, assertThrows(AddonRefused::class.java) { Manifest.read(body) }.why)
            assertNull(pageOf(body, MediaType.MOVIE))
            assertNull(filesOf(body, "a", null, null))
        }
    }

    @Test fun `only what is strictly JSON is read`() {
        for (good in listOf("""{}""", " {\"a\" : [1, -0.5e+3, 0, true, false, null, \"\\u00e9\\n\\\"[\", {}, []]}\r\n", "\uFEFF{}", "[".repeat(63).let { """{"a":$it${"]".repeat(63)}}""" })) assertNotNull(good.take(80), read(good))
        val bad = listOf(
            "", "[]", "{", "{'a':1}", "{\"a\":'b'}", "{a:1}", "{\"a\":b}", "{\"a\"=1}", "{\"a\"=>1}", "{\"a\":1;\"b\":2}", "{\"a\":1,}", "{\"a\":[1,]}", "{\"a\":[,1]}", "{\"a\":[1;2]}", "{,}",
            "{/**/}", "{} // a", "# a\n{}", "{}{}", "{\"a\":01}", "{\"a\":1.}", "{\"a\":.5}", "{\"a\":+1}", "{\"a\":0x10}", "{\"a\":-}", "{\"a\":1e}", "{\"a\":NaN}", "{\"a\":TRUE}", "{\"a\":nul}",
            "{\"a\":\"\\x\"}", "{\"a\":\"\\u12g4\"}", "{\"a\":\"\\u12", "{\"a\":\"b\nc\"}", "{\"a\":\"b", "{\"a\":\"\\", "{\"a\" 1}", "{\"a\":1 2}", "{\"a\":[}]", ")]}'\n{}", "{\"a\":\u0661}", "{\u00a0}",
            "[".repeat(64).let { """{"a":$it${"]".repeat(64)}}""" },
        )
        for (text in bad) assertNull(text.take(80), read(text))
    }

    @Test fun `texts of megabytes are cut before they are analysed`() {
        val long = "3D ".repeat(300_000)
        val began = System.nanoTime()
        val file = filesOf("""{"streams": [{"url": "https://a.test/1", "name": "$long", "description": "$long", "behaviorHints": {"filename": "$long 1080p", "videoSize": 5}}]}""".toByteArray(), "a", null, null)!!.single()
        assertEquals("nothing past the cut is read", com.nubusoft.replayer.catalog.Quality.UNKNOWN, file.source.quality)
        val many = "3D ".repeat(333)
        filesOf("""{"streams": [${(1..500).joinToString(",") { """{"url": "https://a.test/$it", "name": "$many", "description": "$many", "behaviorHints": {"filename": "$many"}}""" }}]}""".toByteArray(), "a", null, null)
        val title = pageOf("""{"metas": [{"id": "tt1", "type": "movie", "name": "$long", "description": "$long", "releaseInfo": "$long 2008", "runtime": "$long"}]}""".toByteArray(), MediaType.MOVIE)!!.titles.single()
        assertEquals(300 to 4000, title.name.length to title.overview.length)
        assertTrue("${(System.nanoTime() - began) / 1_000_000} ms", System.nanoTime() - began < 10_000_000_000)
    }

    companion object {
        /** A text that Android's own reader takes and strict JSON doesn't have, with a quote that isn't one inside, and then as deep as it is long. */
        val HIDDEN = listOf("{'\"':", "{a\":", "{/*\"*/\"a\":", "{#\"\n\"a\":", "{//\"\n\"a\":").map { it + "[".repeat(1 shl 20) }
    }
}
