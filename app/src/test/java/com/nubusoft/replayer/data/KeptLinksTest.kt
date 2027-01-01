// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.nebula.NebulaResolver
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.nebula.ResolveException
import com.nubusoft.replayer.nebula.ResolverConfig
import com.nubusoft.replayer.net.HttpResult
import com.nubusoft.replayer.player.AddonLink
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.player.linkOpens
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** B809 and F143, with a made-up provider. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class KeptLinksTest {
    private lateinit var disk: SharedPreferences
    private var now = 1_800_000_000_000L
    private var asked = 0
    private var checked = 0
    private val dead = mutableSetOf<String>()
    private val made = Playback::class.java.getDeclaredField("resolverFor").apply { isAccessible = true }
    private val film = "nebula://film"

    @Before fun start() {
        TestKeyStore.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        disk = context.getSharedPreferences("links", Context.MODE_PRIVATE)
        Playback.secrets = Secrets(context.getSharedPreferences("secrets", Context.MODE_PRIVATE))
        Playback.secrets.setProvider(ProviderField.URL, "https://resolver.test")
        Playback.linkWorks = { checked++; it.url !in dead }
        appStarts()
    }

    @After fun stop() {
        made.set(Playback, null)
        Playback.links = null
        Playback.linkWorks = ::linkOpens
    }

    private fun appStarts() {
        Playback.links = KeptLinks(disk, { Playback.secrets }) { now }
        val field = Playback::class.java.getDeclaredField("lastWorked").apply { isAccessible = true }
        (field.get(Playback) as MutableMap<*, *>).clear()
        answering()
    }

    private fun answering(during: () -> Unit = {}) = made.set(Playback, Playback.resolverConfig() to NebulaResolver(ResolverConfig("https://resolver.test"), "test", { "en" }, { _, _ ->
        asked++
        during()
        HttpResult(200, """{"url": "https://cdn.test/$asked", "filename": "Film.mkv"}""".toByteArray())
    }))

    private fun play(uri: String = film) = Playback.resolveCached(uri)

    @Test fun `the second play asks for no link, on this run or a later one`() {
        val first = play()
        assertFalse(first.kept)
        assertEquals("https://cdn.test/1", play().url)
        assertEquals("just given: not looked at either", 0, checked)
        appStarts()
        now += 6 * 24 * 60 * 60_000L
        val later = play()
        assertEquals(ResolvedLink("https://cdn.test/1", "Film.mkv", keptAs = film, kept = true), later)
        assertEquals(1, asked)
        assertEquals(1, checked)
        play()
        assertEquals("once is enough for a while", 1, checked)
        now += 24 * 60 * 60_000L
        assertEquals("7 days", "https://cdn.test/2", play().url)
    }

    @Test fun `a dead link is replaced without a word`() {
        play()
        dead += "https://cdn.test/1"
        appStarts()
        assertEquals("https://cdn.test/2", play().url)
        assertFalse(play("nebula://other").kept)
        assertEquals("https://cdn.test/2", play().url)
        Playback.forget(film)
        assertEquals("https://cdn.test/4", play().url)
    }

    /** B325 */
    @Test fun `reading a file again asks for a new link`() {
        val file = Source(1, film, Quality.FHD, false, false, emptyList(), emptyList(), false, 5)
        fun read(retry: Boolean) = assertThrows(IOException::class.java) {
            runBlocking { FileFactsStore.read(ApplicationProvider.getApplicationContext(), file, retry) { throw IOException("the link is dead") } }
        }
        read(retry = false)
        read(retry = false)
        assertEquals("the one that was given is good for a while", 1, asked)
        read(retry = true)
        assertEquals(2, asked)
    }

    /** B809, F143, F168: an addon's, by where it led, then as it was given, then asked for again. */
    @Test fun `where an addon's link led is tried first, without its headers, and then the link`() {
        val uri = "addon:00000000-0000-0000-0000-000000000001/abc"
        val own = "https://addon.test/play?k3y"
        val there = "https://cdn.test/f1lm"
        val tried = mutableListOf<Pair<String, Set<String>>>()
        val another = mutableSetOf<String>()
        Playback.linkWorks = { tried += it.url to it.addon!!.headers.keys; it.addon!!.opened(if (it.url in another) 5 else 1000); it.url !in dead }
        fun give(vararg led: String) {
            Playback.links!!.put(uri, ResolvedLink(own, "Film.mkv", addon = AddonLink(mapOf("X-Key" to "s3cret"), 1000)), Playback.links!!.round)
            led.forEach { Playback.links!!.led(uri, own, it) }
            appStarts()
            tried.clear()
        }
        give("https://addon.test/other", "http://cdn.test/plain")
        assertEquals("only another host, over https", own, play(uri).url)
        give(there)
        assertFalse(disk.all.values.any { "cdn" in "$it" || "f1lm" in "$it" })
        val first = play(uri)
        assertEquals(listOf(there, "Film.mkv", emptyMap<String, String>(), 1000L, true), listOf(first.url, first.filename, first.addon!!.headers, first.addon!!.size, first.kept))
        // It dies while it plays, or at once: the link itself is next, and it leads somewhere else by now.
        Playback.forget(uri)
        val second = play(uri)
        assertEquals(own to setOf("X-Key"), second.url to second.addon!!.headers.keys)
        second.addon!!.led("https://cdn.test/2")
        second.addon!!.led("https://cdn.test/3")
        appStarts()
        assertEquals("told once for each opening", "https://cdn.test/2", play(uri).url)
        give(there)
        dead += there
        assertEquals(own, play(uri).url)
        assertEquals(listOf(there, own), tried.map { it.first })
        appStarts()
        assertEquals("the dead one is forgotten", own, play(uri).url)
        dead.clear()
        give(there)
        another += there
        assertEquals("nor is a notice the file", own, play(uri).url)
        another += own
        appStarts()
        assertThrows("both were: its addon is asked, and there is none here", ResolveException::class.java) { play(uri) }
        assertNull(Playback.links!!.get(uri))
        give(there)
        now += 7 * 24 * 60 * 60_000L
        assertNull(Playback.links!!.led(uri))
    }

    @Test fun `what a provider or a service gave goes with it, or with its key`() {
        fun kept(uri: String) = Playback.links!!.get(uri) != null
        fun give() {
            Playback.links!!.put(film, ResolvedLink("https://cdn.test/a", null), Playback.links!!.round)
            Playback.links!!.put("nebula://debrid", ResolvedLink("https://cdn.test/b", null, Debrid.ALLDEBRID.label), Playback.links!!.round)
            Playback.links!!.put("https://1fichier.com/x", ResolvedLink("https://cdn.test/c", null, Debrid.ALLDEBRID.label), Playback.links!!.round)
        }
        Playback.secrets.setKey(Debrid.ALLDEBRID, "one")
        give()
        Playback.secrets.setKey(Debrid.ALLDEBRID, "one")
        Playback.secrets.setProvider(ProviderField.URL, "https://resolver.test")
        assertTrue("the same again", kept(film) && kept("nebula://debrid"))
        Playback.secrets.setKey(Debrid.ALLDEBRID, "two")
        assertTrue(kept(film))
        assertFalse(kept("nebula://debrid") || kept("https://1fichier.com/x"))
        give()
        Playback.secrets.setKey(Debrid.ALLDEBRID, null)
        assertFalse(kept("https://1fichier.com/x"))
        give()
        Playback.secrets.setProvider(ProviderField.SECRET, "another")
        assertFalse(kept(film) || kept("nebula://debrid"))
        assertTrue("not of that provider", kept("https://1fichier.com/x"))
        give()
        Playback.secrets.setProvider(ProviderField.URL, null)
        assertFalse(kept(film))
        give()
        Kept.init(ApplicationProvider.getApplicationContext<Context>().cacheDir) { 1L shl 30 }
        Kept.empty(KeptStore.ARTWORK); Kept.empty(KeptStore.NZBS)
        assertTrue("other kinds leave them", kept(film))
        Kept.empty(KeptStore.PARTS)
        assertTrue(disk.all.isEmpty())
    }

    @Test fun `a link asked for with a key that has just changed isn't kept`() {
        answering { Playback.secrets.setProvider(ProviderField.SECRET, "another") }
        play()
        assertTrue(disk.all.isEmpty())
    }

    @Test fun `a provider that is off gives nothing, and its links wait for it`() {
        play()
        Playback.secrets.setCatalogs("", "", false, nebula = false)
        assertThrows(ResolveException::class.java) { play() }
        Playback.secrets.setCatalogs("", "", false, nebula = true)
        assertEquals("https://cdn.test/1", play().url)
    }

    @Test fun `no address is written as it is, and only 2000 are kept`() {
        play()
        for ((key, text) in disk.all) assertFalse("$key $text".contains("film", true) || "$text".contains("cdn"))
        val one = disk.all.values.single() as String
        disk.edit().apply { for (i in 0 until KeptLinks.MOST) putString("%032x".format(i), one.replaceBefore('|', "${now - 1_000 - i}")) }.commit()
        now += 1
        play("nebula://last")
        assertEquals(KeptLinks.MOST, disk.all.size)
        assertTrue("the oldest goes", "%032x".format(KeptLinks.MOST - 1) !in disk.all)
        assertTrue(Playback.links!!.get(film) != null)
    }

    @Test fun `a link that says when it ends is believed`() {
        assertEquals(1_798_286_400_000L, expiryOf("https://b.test/f?X-Amz-Date=20261226T100000Z&X-Amz-Expires=7200&X-Amz-Signature=a"))
        assertEquals(1_798_286_400_000L, expiryOf("https://b.test/f?X-Goog-Date=20261226T100000Z&X-Goog-Expires=7200&X-Goog-Signature=a"))
        assertEquals(1_798_286_400_000L, expiryOf("https://b.test/f?Expires=1798286400&Signature=a&Key-Pair-Id=k"))
        for (name in listOf("expires", "EXPIRES", "eXpires")) assertEquals(name, 1_798_286_400_000L, expiryOf("https://b.test/f?token=a&$name=1798286400"))
        assertEquals(9_999_999_999_000L, expiryOf("https://b.test/f?expires=9999999999"))
        assertEquals("the first that says it", 1_798_286_400_000L, expiryOf("https://b.test/f?expires=no&Expires=1798286400"))
        for (other in listOf("expires=999999999", "expires=10000000000", "expires=1798286400.5", "expires=-1798286400", "expires=", "expires", "expires_in=1798286400", "e=1798286400"))
            assertNull(other, expiryOf("https://b.test/f?$other"))
        assertNull(expiryOf("https://b.test/f"))
        assertNull(expiryOf("not an address?Expires=1&Signature=2"))
        val links = Playback.links!!
        links.put(film, ResolvedLink("https://b.test/f?expires=${now / 1000 + 120}", null), links.round)
        now += 59_000
        assertTrue(links.get(film) != null)
        now += 1_000
        assertNull("a minute before", links.get(film))
    }

    /** F143, F172 */
    @Test fun `an addon's link is kept with its headers, encrypted, and goes with the addon`() {
        val uri = "addon:00000000-0000-0000-0000-000000000001/abc"
        val addon = com.nubusoft.replayer.addon.FakeAddon.addon()
        Playback.secrets.setAddons(listOf(addon))
        val kept = Playback.links!!
        kept.put(uri, ResolvedLink("https://a.test/1", "Film.mkv", addon = com.nubusoft.replayer.player.AddonLink(mapOf("X-Test" to "s3cret"), 9_000_000_000)), kept.round)
        assertFalse(disk.all.values.joinToString().let { "s3cret" in it || "a.test" in it })
        val read = KeptLinks(disk, { Playback.secrets }) { now }
        assertEquals("https://a.test/1" to mapOf("X-Test" to "s3cret"), read.get(uri)!!.first.let { it.url to it.addon!!.headers })
        assertEquals(9_000_000_000, read.get(uri)!!.first.addon!!.size)
        Playback.secrets.setAddons(emptyList())
        assertNull(KeptLinks(disk, { Playback.secrets }) { now }.get(uri))
    }
}
