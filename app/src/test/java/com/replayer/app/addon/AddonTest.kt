// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.addon

import com.replayer.app.catalog.MediaType
import com.replayer.app.catalog.Quality
import com.replayer.app.nebula.ResolveError
import com.replayer.app.nebula.ResolveException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class AddonTest {
    /** F161 */
    @Test fun `an address is https, or stremio read as https, and ends in the manifest`() {
        assertEquals("https://a.test/k=v%7C1", Addon.addressOf(" https://a.test/k=v%7C1/manifest.json "))
        assertEquals("https://a.test:8444", Addon.addressOf("stremio://a.test:8444/manifest.json"))
        for (no in listOf(
            "", "a.test/manifest.json", "http://a.test/manifest.json", "https://a.test", "https://a.test/manifest.json?k=1", "https://a.test/manifest.json#x", "https://u:p@a.test/manifest.json",
            "https:///manifest.json", "https://a.test/../manifest.json", "https://a.test/" + "a".repeat(2048) + "/manifest.json", "magnet://a.test/manifest.json",
        )) assertNull(no, Addon.addressOf(no))
    }

    private fun refused(manifest: String) = assertThrows(AddonRefused::class.java) { Manifest.read(manifest.toByteArray()) }.why

    /** F164 */
    @Test fun `of a manifest only what is used is taken, and why it can't be is told`() {
        val m = Manifest.read(FakeAddon.MANIFEST.toByteArray())
        assertEquals(listOf("popular" to true, "paged" to true, "find" to false, "popular" to true), m.lists.map { it.id to it.shows })
        assertEquals(listOf(false, true, false, false), m.lists.map { it.pages })
        assertTrue(m.givesTitles && m.givesFiles)
        assertEquals(m, Manifest.stored(JSONObject(m.toJson().toString())))
        assertEquals(Refusal.MANIFEST, refused("""{"id": "org.example.broken","""))
        assertEquals(Refusal.MANIFEST, refused("""{"hello": "world"}"""))
        assertEquals(Refusal.MANIFEST, refused("[".repeat(100_000)))
        assertEquals(Refusal.CONFIGURE, refused("""{"id": "a", "version": "1", "name": "A", "resources": ["stream"], "types": ["movie"], "behaviorHints": {"configurationRequired": true}}"""))
        assertEquals(Refusal.NOTHING, refused("""{"id": "a", "version": "1", "name": "A", "resources": ["subtitles"], "types": ["movie"], "catalogs": []}"""))
        assertEquals("live television is none of ours", Refusal.NOTHING, refused("""{"id": "a", "version": "1", "name": "A", "resources": ["stream"], "types": ["tv"]}"""))
        val long = Manifest.read("""{"id": "a", "version": "1", "name": "${"n".repeat(200)}", "description": "a\u0007\n\u202Eb", "resources": ["stream"], "types": ["movie", "tv"], "logo": "http://a.test/l.png"}""".toByteArray())
        assertEquals(listOf(100, "a b", null, setOf(MediaType.MOVIE)), listOf(long.name.length, long.description, long.logo, long.stream!!.types))
    }

    /** F160: what is stored of one is all of it, and one that is wrong isn't one. */
    @Test fun `an addon is kept whole`() {
        val a = FakeAddon.addon().copy(off = setOf(Part.TITLES), logo = "aa")
        assertEquals(a, Addon.parse(JSONObject(a.toJson().toString())))
        assertFalse(a.on(Part.TITLES))
        assertTrue(a.on(Part.FILES))
        assertFalse("nothing of it in a log", "k3y" in a.toString())
        assertThrows(Exception::class.java) { Addon.parse(a.toJson().put("address", "http://addon.test")) }
        assertThrows(Exception::class.java) { Addon.parse(a.toJson().put("id", "../x")) }
    }

    /** F162, F163 */
    @Test fun `every part of what is asked is encoded, and no error has the address`() {
        val fake = FakeAddon()
        val client = fake.client()
        val a = FakeAddon.addon()
        fun asks(ask: () -> Unit): ResolveException = assertThrows(ResolveException::class.java) { ask() }
        val e = asks { client.files(a, MediaType.SERIES, "tt1:1/../2?") }
        asks { client.list(a, AddonList(MediaType.MOVIE, "año", true, true, true), 100, "a&b=c d") }
        assertEquals(listOf("stream/series/tt1%3A1%2F..%2F2%3F.json", "catalog/movie/a%C3%B1o/search=a%26b%3Dc%20d&skip=100.json"), fake.asked)
        assertEquals(setOf(mapOf("User-Agent" to "replayer-android/test")), fake.headers.toSet())
        assertEquals(ResolveError.NETWORK, e.error)
        fake.pages["meta/movie/tmdb%3A1.json"] = null
        assertFalse("k3y" in asks { client.meta(a, MediaType.MOVIE, "tmdb:1") }.stackTraceToString())
        fake.status = 403
        assertEquals(ResolveError.REJECTED, asks { client.meta(a, MediaType.MOVIE, "tmdb:1") }.error)
        fake.status = 429
        assertEquals(ResolveError.RATE_LIMITED, asks { client.meta(a, MediaType.MOVIE, "tmdb:1") }.error)
        assertEquals(Refusal.UNREACHABLE, assertThrows(AddonRefused::class.java) { client.manifest(a.address) }.why)
    }

    /** F171 */
    @Test fun `an answer is good for as long as it says, within limits`() {
        fun lists(said: String?) = AddonClient.lasts(said, AddonClient.LISTS, AddonClient.LISTS_SILENT) / 60_000
        assertEquals(listOf(60L, 10L, 120L, 1440L, 10L, 10L, 1440L), listOf(null, "public, max-age=1", "max-age=7200", "max-age=9999999", "no-store, max-age=7200", "no-cache", "max-age=9223372036854775807").map(::lists))
        assertEquals(5L, AddonClient.lasts("public", AddonClient.FILES, AddonClient.FILES_SILENT) / 60_000)
    }

    /** F115, F166, F167 */
    @Test fun `a list's titles are those with an id that can be known, and only TMDB's pictures`() {
        val page = pageOf(FakeAddon.metas(
            FakeAddon.film(10378, "Big Buck Bunny", """, "poster": "https://image.tmdb.org/t/p/w600_and_h900_bestv2/i9jJ.jpg", "imdbRating": "6.5", "runtime": "10 min""""),
            FakeAddon.film(133701, "Tears of Steel", """, "poster": "https://addon.test/logo.png", "imdbRating": "11""""),
            """{"id": "tt0063350", "type": "movie", "name": "Night of the Living Dead", "moviedb_id": 10331}""",
            """{"id": "tmdb:1", "type": "movie"}""", """{"id": "own:7", "type": "movie", "name": "Its own"}""", """{"id": "tmdb:abc", "type": "movie", "name": "No number"}""", "\"text\"",
            """{"id": "tmdb:1396", "type": "series", "name": "Another type"}""",
        ).toByteArray(), MediaType.MOVIE)!!
        assertEquals(8, page.received)
        assertEquals(listOf("/i9jJ.jpg", null, null), page.titles.map { it.poster })
        assertEquals(listOf(TitleId(10378, null), TitleId(133701, null), TitleId(10331, "tt0063350")), page.titles.map { it.id })
        assertEquals(listOf(6.5, null, null), page.titles.map { it.rating })
        assertEquals(listOf(2008, 10), page.titles[0].let { listOf(it.year, it.minutes) })
        for (t in page.titles) assertEquals(t, titleOf(JSONObject(t.toJson().toString()), MediaType.MOVIE))
        assertNull(pageOf("""{"metas": [{"id": "tmdb:1", "na""".toByteArray(), MediaType.MOVIE))
    }

    private fun entry(url: String, name: String = "", description: String = "", hints: String = "") =
        """{"name": "$name", "description": ${JSONObject.quote(description)}, "url": "$url", "behaviorHints": {$hints}}"""
    private fun files(vararg entries: String) = filesOf("""{"streams": [${entries.joinToString(",")}]}""".toByteArray(), "id", null, null)!!

    /** F168, F169 */
    @Test fun `a file is what its name says, then what its entry does`() {
        val remux = """"filename": "Big.Buck.Bunny.2008.2160p.HDR10.Remux.Spanish.TrueHD.Atmos.mkv", "videoSize": 8589934592"""
        val all = files(
            entry("https://a.test/1.mkv", "Test 4K", "🎬 Big Buck Bunny\n🔊 Español\n💾 8 GB", remux),
            entry("https://a.test/2.mkv", "Test 4K", "The same file again", remux),
            entry("https://a.test/3.mkv", "Test 720p", "No file name: Español"),
            """{"name": "a torrent", "infoHash": "0123456789abcdef0123456789abcdef01234567"}""", """{"name": "a page", "externalUrl": "https://example.org/watch"}""",
            entry("magnet:?xt=urn:btih:0", "magnet"), entry("ftp://a.test/1.mkv"), entry("https:///1.mkv"),
            entry("http://a.test/a.mkv", "Refused", "", """"filename": "A.2160p.mkv", "videoSize": 5"""),
        )
        assertEquals(3, all.size)
        val (first, loose, plain) = all.map { it.source }
        assertEquals(listOf(Quality.UHD, true, true, listOf("es"), listOf("TrueHD Atmos"), 8589934592L), listOf(first.quality, first.hdr, first.remux, first.languages, first.audioCodecs, first.sizeBytes))
        assertEquals(listOf(Quality.HD, listOf("es"), 0L), listOf(loose.quality, loose.languages, loose.sizeBytes))
        assertEquals(listOf(true, true, false), listOf(first.secure, loose.secure, plain.secure))
        // printf 'Big.Buck…mkv\n8589934592' | shasum -a 256
        assertEquals("addon:id/" + sha("Big.Buck.Bunny.2008.2160p.HDR10.Remux.Spanish.TrueHD.Atmos.mkv\n8589934592"), first.uri)
        assertEquals("addon:id/" + sha("https://a.test/3.mkv"), loose.uri)
        assertFalse("a.test" in all[0].toString())
    }

    private fun sha(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    /** F172 */
    @Test fun `the headers that carry a request aren't the addon's to say`() {
        fun headers(request: String) = headersOf(JSONObject("""{"request": $request, "response": {"Content-Type": "text/plain"}}"""))
        assertEquals(mapOf("User-Agent" to "Test/1.0", "Referer" to "https://example.org/", "X-Test" to "replayer"),
            headers("""{"User-Agent": "Test/1.0", "Referer": "https://example.org/", "X-Test": "replayer", "HOST": "example.org", "Range": "bytes=0-0", "proxy-authorization": "x", "Sec-Fetch": "x", "content-type": "x", "If-Range": "x"}"""))
        assertNull(headers("""{"X-A": "a\r\nHost: b"}"""))
        assertNull(headers("""{"X A": "a"}"""))
        assertNull(headers("""{"X-A": 1}"""))
        assertNull(headers("""{"X-A": "a", "x-a": "b"}"""))
        assertNull(headers("""{"X-A": "${"a".repeat(1025)}"}"""))
        assertNull(headers((0..16).joinToString(",", "{", "}") { "\"X-$it\": \"a\"" }))
        assertEquals(emptyMap<String, String>(), headersOf(JSONObject("{}")))
        assertEquals("one that can't be sent leaves its file out", 1, files(entry("https://a.test/1"), entry("https://a.test/2", hints = """"proxyHeaders": {"request": {"X-A": "é"}}""")).size)
    }

    /** F166 */
    @Test fun `files are asked for by an id that the addon takes`() {
        fun by(prefixes: List<String>?, imdb: String? = "tt5") = Resource(setOf(MediaType.MOVIE), prefixes).idFor(MediaType.MOVIE, 7) { imdb }
        assertEquals(listOf("tmdb:7", "tmdb:7", "tt5", "tt5", null, null), listOf(by(listOf("tt", "tmdb:")), by(listOf("tmdb")), by(listOf("tt")), by(null), by(listOf("kitsu:")), by(listOf("tt"), null)))
        assertNull(Resource(setOf(MediaType.SERIES), null).idFor(MediaType.MOVIE, 7) { "tt5" })
    }
}
