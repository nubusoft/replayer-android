// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.player

import android.app.Application
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.HttpDataSource
import com.replayer.app.nebula.ResolveError
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** F165 and F172, with connections that aren't real: what each host was sent. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class AddonDataSourceTest {
    private val film = ByteArray(1000) { it.toByte() }
    private val sent = ArrayList<Pair<String, Map<String, String>>>()
    private val redirects = HashMap<String, String>()
    private var ranges = true

    private inner class Fake(url: URL) : HttpURLConnection(url) {
        private val asked = HashMap<String, String>()
        private val from get() = if (ranges) asked["range"]?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0 else 0
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun setRequestProperty(key: String, value: String) { asked[key.lowercase()] = value }
        override fun getResponseCode(): Int {
            if (!connected) { connected = true; sent += url.toString() to asked.toMap() }
            return when { url.toString() in redirects -> 302; from >= film.size -> 416; ranges && "range" in asked -> 206; else -> 200 }
        }
        override fun getHeaderField(name: String) = when (name) { "Location" -> redirects[url.toString()]; "Content-Length" -> "${film.size - from}"; else -> null }
        override fun getInputStream() = ByteArrayInputStream(film, from, film.size - from)
    }

    private val link = AddonLink(mapOf("X-Test" to "s3cret", "user-agent" to "Test/1.0"))
    private fun source(link: AddonLink = this.link) = AddonDataSource(link, "Replayer", 1, 1, { it in home }, ::Fake)
    private val home = setOf("nas.test", "addon.home.test")
    private fun read(url: String, from: Long = 0): ByteArray = source().run {
        try {
            val length = open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(from).build())
            ByteArray(length.toInt()).also { var n = 0; while (n < it.size) n += read(it, n, it.size - n) }
        } finally { close() }
    }

    @Test fun `every request takes the headers, in the place of our own, and says what it wants`() {
        assertEquals(film.toList(), read("https://a.test/1").toList())
        assertEquals(film.drop(300), read("https://a.test/1", 300).toList())
        assertEquals(mapOf("user-agent" to "Test/1.0", "x-test" to "s3cret", "accept-encoding" to "identity"), sent[0].second)
        assertEquals("bytes=300-", sent[1].second["range"])
        ranges = false
        assertEquals("a server that sends all of it", film.drop(300), read("https://a.test/1", 300).toList())
        ranges = true
        assertThrows(DataSourceException::class.java) { read("https://a.test/1", 1000) }
    }

    /** F168 */
    @Test fun `what is not as long as the addon says, give or take 1 percent, is not the file`() {
        fun another(size: Long?, from: Long = 0, takesRanges: Boolean = true): Boolean {
            val link = AddonLink(size = size)
            ranges = takesRanges
            source(link).run { open(DataSpec.Builder().setUri(Uri.parse("https://a.test/1")).setPosition(from).build()); close() }
            return link.isAnother
        }
        assertEquals(listOf(false, false, false), listOf(1000L, 1010L, 991L).map { another(it) })
        assertEquals(listOf(true, true), listOf(9_000_000_000L, 980L).map { another(it) })
        assertEquals("none said", false, another(null))
        assertEquals("from further on", listOf(false, true), listOf(1000L, 5000L).map { another(it, 300) })
        assertEquals("without ranges", listOf(false, true), listOf(1000L, 5000L).map { another(it, 300, false) })
    }

    /** F175 */
    @Test fun `only an addon at home leads into the home network`() {
        redirects["https://a.test/1"] = "https://nas.test/2"
        fun opens(url: String, from: String?): Boolean {
            val link = AddonLink(from = from)
            sent.clear()
            val opened = runCatching { source(link).run { open(DataSpec(Uri.parse(url))); close() } }.isSuccess
            assertEquals(if (opened) null else ResolveError.INSECURE, link.failure?.error)
            assertEquals("never asked", opened, sent.any { "nas.test" in it.first })
            return opened
        }
        for (url in listOf("https://nas.test/2", "https://a.test/1")) {
            assertEquals(url, listOf(false, false, true), listOf("addon.test", null, "addon.home.test").map { opens(url, it) })
        }
    }

    /** B809: what the probe of a kept link goes by, past the redirects. */
    @Test fun `its status is that of what is there`() {
        redirects["https://a.test/1"] = "https://b.test/2"
        assertEquals(listOf(206, 200), listOf(true, false).map { takes ->
            ranges = takes
            source().run { open(DataSpec.Builder().setUri(Uri.parse("https://a.test/1")).setLength(1).build()); close(); status }
        })
    }

    /** F143 */
    @Test fun `where it led is told, once, and only if the file is there`() {
        val led = ArrayList<String>()
        fun open(url: String, size: Long? = 1000) = AddonLink(size = size).apply { onLed = { led += it } }.let { link ->
            repeat(2) { source(link).run { open(DataSpec(Uri.parse(url))); close() } }
        }
        open("https://a.test/1")
        assertEquals(0, led.size)
        redirects["https://a.test/1"] = "https://b.test/2"
        redirects["https://b.test/2"] = "https://c.test/3"
        open("https://a.test/1", 5000)
        assertEquals("a notice", 0, led.size)
        open("https://a.test/1")
        assertEquals(listOf("https://c.test/3"), led)
    }

    @Test fun `they go to no other host or port, not even back`() {
        redirects["https://a.test/1"] = "/2"
        redirects["https://a.test/2"] = "https://A.test:443/3"
        redirects["https://A.test:443/3"] = "https://a.test:8443/4"
        redirects["https://a.test:8443/4"] = "https://a.test/5"
        read("https://a.test/1")
        assertEquals(listOf(true, true, true, false, false), sent.map { "x-test" in it.second })
        assertEquals(listOf("Test/1.0", "Replayer"), sent.map { it.second["user-agent"] }.distinct())
    }

    /** B960 */
    @Test fun `a link that leads out of https is not followed, and why is kept`() {
        redirects["https://a.test/1"] = "http://a.test/2"
        assertThrows(HttpDataSource.HttpDataSourceException::class.java) { read("https://a.test/1") }
        assertEquals(listOf("https://a.test/1"), sent.map { it.first })
        assertEquals(ResolveError.INSECURE, link.failure!!.error)
        sent.clear()
        assertThrows(HttpDataSource.HttpDataSourceException::class.java) { read("http://a.test/2") }
        assertEquals("not even opened", 0, sent.size)
    }

    @Test fun `five redirects are followed and no more, and no error repeats the address`() {
        for (i in 1..5) redirects["https://a.test/k3y$i"] = "https://a.test/k3y${i + 1}"
        read("https://a.test/k3y1")
        redirects["https://a.test/k3y6"] = "https://a.test/k3y7"
        val e = assertThrows(IOException::class.java) { read("https://a.test/k3y1") }
        assertFalse("k3y" in generateSequence<Throwable>(e) { it.cause }.joinToString { it.message.orEmpty() })
        assertFalse("s3cret" in link.toString())
        assertNull(link.failure)
    }
}
