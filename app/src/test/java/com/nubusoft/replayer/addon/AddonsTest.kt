// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.TestKeyStore
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.debrid.Unlocker
import com.nubusoft.replayer.nebula.ResolveError
import com.nubusoft.replayer.nebula.ResolveException
import com.nubusoft.replayer.player.askAhead
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddonsTest {
    private val fake = FakeAddon(pages = arrayOf("manifest.json" to FakeAddon.MANIFEST))
    private val file = File.createTempFile("addons", ".sqlite").apply { delete() }
    private var now = 1_800_000_000_000L
    private lateinit var secrets: Secrets
    private lateinit var addons: Addons
    private val film = FilesOf(MediaType.MOVIE, 10378)
    private val path = "stream/movie/tmdb%3A10378.json"

    @Before fun start() {
        TestKeyStore.install()
        secrets = Secrets(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("addons", Context.MODE_PRIVATE))
        Playback.secrets = secrets
        addons = made()
        Addons.shared = addons
    }

    private fun made() = Addons({ secrets }, fake.client(), { on -> AddonTitles(file, fake.client(), on, IdSources(hasKey = { false }, tmdb = { null }), { now }) }, { _, _ -> null }, { now })

    @After fun stop() { Addons.shared = null; addons.titles.close(); file.delete() }

    private fun refused(call: () -> Unit) = assertThrows(AddonRefused::class.java) { call() }.why
    private fun failed(uri: String) = assertThrows(ResolveException::class.java) { addons.file(uri) }.error
    private fun ask(of: FilesOf = film, retry: Boolean = false) = runBlocking { addons.ask(of, retry) }
    private fun streams(vararg entries: String) = """{"streams": [${entries.joinToString(",")}]}"""
    private fun stream(url: String, name: String, headers: String = "") = """{"url": "$url", "behaviorHints": {"filename": "$name", "videoSize": 5$headers}}"""

    /** B943, F16, F160 */
    @Test fun `only one whose manifest is read is added, the last, and encrypted`() {
        assertEquals(Refusal.ADDRESS, refused { addons.add("http://addon.test/k3y/manifest.json") })
        fake.status = 500
        assertEquals(Refusal.UNREACHABLE, refused { addons.add("https://addon.test/k3y/manifest.json") })
        assertTrue(addons.all.isEmpty())
        fake.status = 200
        val first = addons.add("stremio://addon.test/k3y/manifest.json")
        assertEquals("https://addon.test/k3y" to true, first.address to first.enabled)
        assertEquals(Refusal.ALREADY, refused { addons.add("https://addon.test/k3y/manifest.json") })
        val stored = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("addons", Context.MODE_PRIVATE).all.values.joinToString()
        assertFalse("k3y" in stored || "addon.test" in stored)
        assertEquals("and it is there the next time", listOf(first), Secrets(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("addons", Context.MODE_PRIVATE)).addons)
    }

    /** B941, F164 */
    @Test fun `its manifest read again changes what it gives, and a failure nothing`() {
        val a = addons.add("https://addon.test/k3y/manifest.json")
        addons.change(a.id) { it.copy(off = setOf(Part.TITLES)) }
        fake.pages["manifest.json"] = FakeAddon.MANIFEST.replace("Good test addon", "Another name")
        assertFalse("read less than a day ago", addons.refresh())
        now += 25 * 60 * 60_000L
        assertTrue(addons.refresh())
        assertEquals("Another name" to setOf(Part.TITLES), addons.all.single().let { it.manifest.name to it.off })
        fake.pages["manifest.json"] = "{"
        now += 25 * 60 * 60_000L
        assertFalse(addons.refresh())
        assertEquals(Refusal.MANIFEST, refused { addons.check(addons.all.single()) })
        assertEquals("Another name", addons.all.single().manifest.name)
    }

    /** F166 */
    @Test fun `files of a title known by its item's IMDb id are asked by it, or by the listed id where only that is taken`() {
        fake.pages["catalog/movie/popular.json"] = """{"metas": [{"id": "tvdb:1", "type": "movie", "name": "The Kid", "imdb_id": "tt0000010", "_tmdbId": 10}]}"""
        fun askedBy(prefixes: String): List<String> {
            fake.pages["manifest.json"] = FakeAddon.MANIFEST.replace("\"idPrefixes\": [\"tmdb:\", \"tt\"]", "\"idPrefixes\": [$prefixes]")
            addons.all.singleOrNull()?.let(addons::check) ?: addons.add("https://addon.test/k3y/manifest.json")
            now += 25 * 60 * 60_000L
            addons.titles.ask(MediaType.MOVIE, 1, again = true)
            fake.asked.clear()
            ask(FilesOf(MediaType.MOVIE, 10))
            return fake.asked.filter { it.startsWith("stream/") }
        }
        assertEquals(listOf("stream/movie/tvdb%3A1.json"), askedBy("\"tvdb:\""))
        assertEquals(listOf("stream/movie/tt0000010.json"), askedBy("\"tvdb:\", \"tt\""))
        assertEquals(listOf("stream/movie/tmdb%3A10.json"), askedBy("\"tvdb:\", \"tt\", \"tmdb:\""))
        assertEquals(emptyList<String>(), askedBy("\"other:\""))
    }

    /** F166 */
    @Test fun `files of a title placed by its name are asked by the addon's own id, and of the others by theirs`() {
        fake.pages["manifest.json"] = FakeAddon.MANIFEST.replace("\"idPrefixes\": [\"tmdb:\", \"tt\"]", "\"idPrefixes\": [\"tmdb:\", \"tt\", \"own:\"]")
        fake.pages["catalog/movie/popular.json"] = """{"metas": [{"id": "own:1", "type": "movie", "name": "The Kid", "releaseInfo": "2015"}]}"""
        addons.titles.ids = IdSources(hasKey = { true }, tmdb = { path -> if (path.startsWith("search/movie")) org.json.JSONObject("""{"results": [{"id": 10, "title": "The Kid", "release_date": "2015-01-01"}]}""") else null })
        val first = addons.add("https://addon.test/k3y/manifest.json")
        fake.pages["https://other.test/k3y/manifest.json"] = FakeAddon.MANIFEST
        addons.add("https://other.test/k3y/manifest.json")
        addons.change(addons.all[1].id) { it.copy(off = setOf(Part.TITLES)) }
        addons.titles.ask(MediaType.MOVIE, 1, again = true)
        fake.pages["stream/movie/own%3A1.json"] = streams(stream("https://a.test/1.mkv", "Film.1080p.mkv"))
        fake.pages["https://other.test/k3y/stream/movie/tmdb%3A10.json"] = streams(stream("https://b.test/1.mkv", "Film.720p.mkv"))
        fake.asked.clear()
        ask(FilesOf(MediaType.MOVIE, 10))
        assertEquals(setOf("stream/movie/own%3A1.json", "https://other.test/k3y/stream/movie/tmdb%3A10.json"), fake.asked.toSet())
        assertEquals(listOf(first.id, addons.all[1].id), addons.files(FilesOf(MediaType.MOVIE, 10)).map { addons.of(it.uri)!!.id })
    }

    /** B957, B958, F171 */
    @Test fun `files are asked for once while they are good, and a failure can be tried again`() {
        addons.add("https://addon.test/k3y/manifest.json")
        assertEquals(Asked.NOT, addons.state(film))
        ask()
        assertEquals("a 404 is no answer", Asked.FAILED, addons.state(film))
        fake.pages[path] = streams(stream("https://a.test/1.mkv", "Film.1080p.mkv"))
        ask()
        assertEquals("nor asked again within 30 s", Asked.FAILED, addons.state(film))
        ask(retry = true)
        assertEquals(Asked.DONE, addons.state(film))
        assertEquals(listOf(Quality.FHD), addons.files(film).map { it.quality })
        val asked = fake.asked.size
        ask()
        assertEquals(asked, fake.asked.size)
        now += 6 * 60_000
        fake.pages[path] = null
        ask()
        assertEquals("what was there stays", 1, addons.files(film).size)
        fake.pages[path] = streams()
        now += 6 * 60_000
        ask()
        assertEquals(Asked.DONE to 0, addons.state(film) to addons.files(film).size)
    }

    /** B960, F165, F169 */
    @Test fun `a link is the addon's as it gave it, never a debrid service's`() {
        val a = addons.add("https://addon.test/k3y/manifest.json")
        secrets.setKey(Debrid.TORBOX, "debrid")
        val asks = Playback.unlocker
        Playback.unlocker = { _, _ -> error("asked") }
        try {
            fake.pages[path] = streams(stream("https://1fichier.com/?k", "Film.mkv", """, "proxyHeaders": {"request": {"X-A": "b"}}"""), stream("http://a.test/2", "Plain.mkv"))
            ask()
            val (uri, plain) = addons.files(film).map { it.uri }
            val link = Playback.resolve(uri)
            assertEquals(listOf("https://1fichier.com/?k", "Film.mkv", null, mapOf("X-A" to "b")), listOf(link.url, link.filename, link.via, link.addon!!.headers))
            assertEquals(ResolveError.INSECURE, failed(plain))
            assertEquals(ResolveError.NOT_AVAILABLE, failed("addon:${a.id}/" + "0".repeat(32)))
            assertFalse(Playback.isOff(uri))
            addons.change(a.id) { it.copy(off = setOf(Part.FILES)) }
            assertTrue(Playback.isOff(uri))
            assertEquals("switched off, it is asked for nothing", ResolveError.NOT_AVAILABLE, failed(uri))
            assertTrue(addons.files(film).isEmpty())
        } finally { Playback.unlocker = asks }
    }

    /** F171, B957 */
    @Test fun `a title opened before shows its files at once, and none is opened that its addon doesn't list any longer`() {
        val dir = File(file.path + ".d")
        val a = addons.add("https://addon.test/k3y/manifest.json")
        fun starts() = Addons({ secrets }, fake.client(), { on -> AddonTitles(file, fake.client(), on, IdSources(hasKey = { false }, tmdb = { null }), { now }) }, { _, _ -> null }, { now }, KeptLists(dir, { secrets }) { now })
        fun seen(run: Addons, of: FilesOf = film): List<String> {
            // What there is on the screen by the time that the addon is asked.
            var names = emptyList<String>()
            fake.onAsked = { if (it.startsWith("stream")) names = run.files(of).map { f -> f.uri } }
            runBlocking { run.ask(of) }
            fake.onAsked = {}
            return names
        }
        val runs = ArrayList<Addons>()
        fun run() = starts().also(runs::add)
        try {
            fake.pages[path] = streams(stream("https://a.test/k1", "One.mkv"), stream("https://a.test/k2", "Two.mkv"))
            val first = run()
            assertEquals(emptyList<String>(), seen(first))
            val (one, two) = first.files(film).map { it.uri }
            val kept = dir.listFiles()!!.single()
            assertFalse("a.test" in kept.readText() || a.id in kept.name || "10378" in kept.name)

            fake.pages[path] = streams(stream("https://a.test/k3", "One.mkv"))
            val second = run()
            assertEquals(listOf(one, two), seen(second))
            assertEquals("the new list takes its place", listOf(one), second.files(film).map { it.uri })

            fake.status = 500
            val third = run()
            assertEquals(listOf(one), seen(third))
            assertEquals("without an answer they stay", listOf(one) to Asked.DONE, third.files(film).map { it.uri } to third.state(film))
            assertThrows("but none is opened", ResolveException::class.java) { third.file(one) }
            fake.status = 200
            fake.pages[path] = streams()
            assertThrows(ResolveException::class.java) { third.file(one) }
            assertEquals("an empty list is kept as none", 0, dir.listFiles()!!.size)

            fake.pages[path] = streams(stream("https://a.test/k1", "One.mkv"))
            runBlocking { run().ask(film) }
            now += KeptLists.LASTS_MS
            assertEquals("a day", emptyList<String>(), seen(run()))
            val last = run()
            last.change(a.id) { it.copy(off = setOf(Part.FILES)) }
            assertEquals("switched off", 0, dir.listFiles()!!.size)
            last.change(a.id) { it.copy(off = emptySet()) }
            runBlocking { last.ask(film) }
            last.save(listOf(last.all.single().copy(address = "https://addon.test/other")))
            assertEquals("another address", 0, dir.listFiles()!!.size)
            last.save(listOf(last.all.single().copy(address = "https://addon.test/k3y")))
            runBlocking { last.ask(film) }
            assertEquals(1, dir.listFiles()!!.size)
            last.emptyLists()
            assertEquals(0, dir.listFiles()!!.size)
        } finally { runs.forEach { it.titles.close() }; dir.deleteRecursively() }
    }

    /** F171 */
    @Test fun `the lists of 500 titles are kept, those last asked about`() {
        val dir = File(file.path + ".d")
        try {
            val lists = KeptLists(dir, { secrets }) { now }
            for (i in 0..KeptLists.MOST) {
                now += 1000
                lists.put("a", FilesOf(MediaType.MOVIE, i.toLong()), "$i".toByteArray()) { true }
                if (i == 1) lists.put("b", FilesOf(MediaType.MOVIE, 1), "b".toByteArray()) { true }
            }
            assertEquals(KeptLists.MOST + 1, dir.listFiles()!!.size)
            assertNull(lists.get("a", FilesOf(MediaType.MOVIE, 0)))
            assertEquals("1" to "b", String(lists.get("a", FilesOf(MediaType.MOVIE, 1))!!) to String(lists.get("b", FilesOf(MediaType.MOVIE, 1))!!))
            lists.put("a", film, "x".toByteArray()) { false }
            assertNull("its addon went meanwhile", lists.get("a", film))
        } finally { dir.deleteRecursively() }
    }

    /** B811, B812 */
    @Test fun `a file is opened before Play only if the setting is on and its addon says it is ready`() {
        addons.add("https://addon.test/k3y/manifest.json")
        fun waits(name: String) = """{"url": "https://a.test/$name", "behaviorHints": {"filename": "$name.mkv", "videoSize": 5, "cached": false}}"""
        fake.pages[path] = streams(stream("https://a.test/1", "Ready.mkv"), waits("Waits"))
        ask()
        val (ready, waiting) = addons.files(film).map { it.uri }
        try {
            assertEquals("off", listOf(false, false), listOf(ready, waiting).map(Addons::mayAhead))
            assertThrows(CancellationException::class.java) { askAhead(ready, null, null) }
            assertTrue("any other's", Addons.mayAhead("nebula://1"))
            Addons.ahead = { true }
            assertEquals(listOf(true, false), listOf(ready, waiting).map(Addons::mayAhead))
            assertEquals("https://a.test/1", askAhead(ready, null, null).link?.url)
            assertThrows(CancellationException::class.java) { askAhead(waiting, null, null) }
            assertFalse("one that nothing is known of", Addons.mayAhead(ready.dropLast(1) + "x"))
            fake.pages[path] = streams(waits("Ready"))
            addons.forget(ready)
            assertThrows("it says so by now", CancellationException::class.java) { askAhead(ready, null, null) }
        } finally { Addons.ahead = { false } }
    }

    /** B960, F169 */
    @Test fun `a file left on another run is asked for again, and so is one whose link died`() {
        addons.add("https://addon.test/k3y/manifest.json")
        fake.pages[path] = streams(stream("https://a.test/1", "Film.mkv"))
        ask()
        val uri = addons.files(film).single().uri
        fake.pages[path] = streams(stream("https://a.test/2", "Film.mkv"))
        assertEquals("https://a.test/1", addons.file(uri).url)
        addons.forget(uri)
        assertEquals("https://a.test/2", addons.file(uri).url)
        assertFalse(addons.isGone(uri, film))
        assertTrue(addons.isGone(uri.dropLast(1) + "x", film))
        assertTrue("its addon was removed", addons.isGone("addon:other/1", film))
        val later = made()
        try {
            assertThrows(ResolveException::class.java) { later.file(uri) }
            later.note(uri, film)
            assertEquals("https://a.test/2", later.file(uri).url)
            fake.status = 429
            later.forget(uri)
            assertEquals(ResolveError.RATE_LIMITED, assertThrows(ResolveException::class.java) { later.file(uri) }.error)
        } finally { later.titles.close() }
    }

    /** B956, F166 */
    @Test fun `an episode is asked for by the id that the addon gives it, or else by its number`() {
        addons.add("https://addon.test/k3y/manifest.json")
        fake.pages["catalog/series/popular.json"] = """{"metas": [{"id": "tmdb:70523", "type": "series", "name": "Dark"}]}"""
        fake.pages["meta/series/tmdb%3A70523.json"] = """{"meta": {"id": "tmdb:70523", "type": "series", "name": "Dark", "videos": [{"id": "own-1", "season": 1, "episode": 1}]}}"""
        addons.titles.ask(MediaType.SERIES, 1, again = true)
        addons.titles.said(MediaType.SERIES, 70523, ask = true)
        fake.asked.clear()
        for (e in 1..2) ask(FilesOf(MediaType.SERIES, 70523, 1, e))
        assertEquals(listOf("stream/series/own-1.json", "stream/series/tmdb%3A70523%3A1%3A2.json"), fake.asked)
    }

    /** B944, B961 */
    @Test fun `their order is the files', and one that goes leaves nothing`() {
        val a = addons.add("https://addon.test/k3y/manifest.json")
        val other = FakeAddon.addon()
        addons.save(listOf(other.copy(address = "https://addon.test/k3y"), a.copy(address = "https://addon.test/k3y")))
        fake.pages[path] = streams(stream("https://a.test/1", "Film.mkv"))
        ask()
        assertEquals(listOf(other.id to 1, a.id to 2), addons.files(film).map { Addons.of(it.uri, addons.all)!!.id to it.order })
        addons.save(addons.all.reversed())
        assertEquals("asked for nothing again", listOf(a.id to 1, other.id to 2), addons.files(film).map { Addons.of(it.uri, addons.all)!!.id to it.order })
        val uri = addons.files(film).first().uri
        addons.save(listOf(other))
        assertNull(addons.of(uri))
        assertEquals(1, addons.files(film).size)
        assertEquals(ResolveError.NOT_AVAILABLE, failed(uri))
    }

    /** F175 */
    @Test fun `a logo in the home network is asked for only if the addon is there too`() {
        val reached = java.util.concurrent.atomic.AtomicInteger()
        java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).use { home ->
            Thread { runCatching { while (true) home.accept().use { reached.incrementAndGet() } } }.apply { isDaemon = true }.start()
            fun add(host: String): Addon {
                val there = FakeAddon("https://$host/k3y", "manifest.json" to FakeAddon.MANIFEST.replaceFirst("{", """{"logo": "https://127.0.0.1:${home.localPort}/logo.png", """))
                return Addons({ secrets }, there.client(), { on -> AddonTitles(file, there.client(), on) }).read("https://$host/k3y/manifest.json")
            }
            assertNull(add("192.0.2.1").logo)
            assertEquals("never asked", 0, reached.get())
            assertNull("no TLS there", add("localhost").logo)
            assertTrue(reached.get() > 0)
        }
    }

    /** F175 */
    @Test fun `whether an addon is at home is found out when it is added, and kept`() {
        val there = FakeAddon("https://localhost/k3y", "manifest.json" to FakeAddon.MANIFEST)
        assertFalse(Addons({ secrets }, fake.client(), { on -> AddonTitles(file, fake.client(), on) }).read("https://addon.test/k3y/manifest.json").atHome)
        val added = Addons({ secrets }, there.client(), { on -> AddonTitles(file, there.client(), on) }).read("https://localhost/k3y/manifest.json")
        assertTrue(added.atHome && Addon.parse(added.toJson()).atHome)
        // One whose name led out when it was added, and home now.
        addons.save(listOf(added.copy(atHome = false)))
        assertFalse(addons.all.single().atHome)
        val uri = "addon:${added.id}/a"
        Playback.links = com.nubusoft.replayer.data.KeptLinks(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("links", Context.MODE_PRIVATE), { secrets }, { now })
        try {
            Playback.links!!.put(uri, com.nubusoft.replayer.nebula.ResolvedLink("https://a.test/1", null, addon = com.nubusoft.replayer.player.AddonLink()), Playback.links!!.round)
            assertFalse(Playback.links!!.get(uri)!!.first.addon!!.atHome)
            addons.change(added.id) { it.copy(atHome = true) }
            assertTrue(Playback.links!!.get(uri)!!.first.addon!!.atHome)
        } finally { Playback.links = null }
    }

    /** F170 */
    @Test fun `a logo is kept small, and only if it is a picture of a known kind`() {
        fun picture(w: Int, h: Int, format: Bitmap.CompressFormat) = ByteArrayOutputStream().also { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).compress(format, 90, it) }.toByteArray()
        for (format in listOf(Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.WEBP_LOSSY)) {
            val kept = Base64.decode(smallLogo(picture(384, 192, format)), Base64.DEFAULT)
            assertEquals("$format", listOf(96, 48), BitmapFactory.decodeByteArray(kept, 0, kept.size).let { listOf(it.width, it.height) })
            assertEquals("a PNG", "PNG", String(kept, 1, 3))
        }
        assertNull(smallLogo("""<svg xmlns="http://www.w3.org/2000/svg"/>""".toByteArray()))
        assertNull(smallLogo("GIF89a".toByteArray()))
        assertNull(smallLogo(ByteArray(0)))
        assertNull(smallLogo(picture(5, 5, Bitmap.CompressFormat.PNG).copyOf(20)))
    }
}
