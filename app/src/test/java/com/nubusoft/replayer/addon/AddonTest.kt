// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.nebula.ResolveError
import com.nubusoft.replayer.nebula.ResolveException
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

    /** F163 */
    @Test fun `the lists of a manifest are counted among those that can be used, and apart those only for searching`() {
        fun lists(vararg some: List<String>) = Manifest.read("""{"id": "a", "version": "1", "name": "A", "resources": ["catalog"], "types": ["movie"], "catalogs": [${some.toList().flatten().joinToString(",")}]}""".toByteArray()).lists.map { it.id }
        fun some(count: Int, id: String, type: String = "movie", needs: String? = null) =
            List(count) { """{"type": "$type", "id": "$id$it", "extra": [${needs?.let { n -> """{"name": "$n", "isRequired": true}""" }.orEmpty()}]}""" }
        fun ids(count: Int, id: String) = List(count) { "$id$it" }
        assertEquals(ids(5, "show") + ids(2, "find"), lists(some(30, "tv", type = "tv"), some(30, "genre", needs = "genre"), some(5, "show"), some(2, "find", needs = "search")))
        assertEquals(ids(50, "show"), lists(some(70, "show")))
        assertEquals("in the manifest's order", ids(50, "find") + ids(50, "show"), lists(some(60, "find", needs = "search"), some(70, "show")))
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
    @Test fun `a list's titles are those with an id, and only TMDB's pictures`() {
        val page = pageOf(FakeAddon.metas(
            FakeAddon.film(10378, "Big Buck Bunny", """, "poster": "https://image.tmdb.org/t/p/w600_and_h900_bestv2/i9jJ.jpg", "imdbRating": "6.5", "runtime": "10 min""""),
            FakeAddon.film(133701, "Tears of Steel", """, "poster": "https://addon.test/logo.png", "imdbRating": "11""""),
            """{"id": "tt0063350", "type": "movie", "name": "Night of the Living Dead", "moviedb_id": 10331}""",
            """{"id": "tmdb:1", "type": "movie"}""", """{"id": "own:7", "type": "movie", "name": "Its own"}""", """{"id": "tmdb:abc", "type": "movie", "name": "No number"}""", "\"text\"",
            """{"id": "tmdb:1396", "type": "series", "name": "Another type"}""",
        ).toByteArray(), MediaType.MOVIE)!!
        assertEquals(8, page.received)
        assertEquals(listOf("/i9jJ.jpg", null, null, null, null), page.titles.map { it.poster })
        assertEquals(listOf(TitleId(10378, null), TitleId(133701, null), TitleId(10331, "tt0063350"), TitleId(null, null), TitleId(null, null)), page.titles.map { it.id })
        assertEquals(listOf(6.5, null, null, null, null), page.titles.map { it.rating })
        assertEquals(listOf(2008, 10), page.titles[0].let { listOf(it.year, it.minutes) })
        for (t in page.titles) assertEquals(t, titleOf(JSONObject(t.toJson().toString()), MediaType.MOVIE))
        assertNull(pageOf("""{"metas": [{"id": "tmdb:1", "na""".toByteArray(), MediaType.MOVIE))
    }

    /** F166 */
    @Test fun `the ids that an item carries are read, and what isn't one is ignored`() {
        fun ids(id: String, more: String) = titleOf(JSONObject("""{"id": "$id", "type": "movie", "name": "A", $more}"""), MediaType.MOVIE)!!
            .also { assertEquals("kept whole", it, titleOf(JSONObject(it.toJson().toString()), MediaType.MOVIE)) }.id
        for (field in listOf("moviedb_id", "_tmdbId")) {
            for (good in listOf("7", "\"7\"")) assertEquals(TitleId(7, "tt5"), ids("tt5", "\"$field\": $good"))
            for (bad in listOf("-7", "0", "7.5", "99999999999", "1e300", "true", "null", "[7]", "\"-7\"", "\"0\"", "\"\"", "\" 7\"", "\"seven\"", "\"9999999999\"", "\"${"9".repeat(400)}\""))
                assertEquals(bad, TitleId(null, "tt5"), ids("tt5", "\"$field\": $bad"))
        }
        assertEquals("the one that is wrong gives way", TitleId(8, "tt5"), ids("tt5", """"moviedb_id": "x", "_tmdbId": 8"""))
        assertEquals(TitleId(7, "tt5"), ids("tvdb:1", """"imdb_id": "tt5", "_tmdbId": "7""""))
        assertEquals(TitleId(null, "tt5"), ids("tvdb:1", """"imdb_id": "tt5""""))
        assertEquals("its own says it", TitleId(9, null), ids("tmdb:9", """"imdb_id": "tt5", "_tmdbId": 7"""))
        for (bad in listOf("5", "\"5\"", "\"ttx\"", "\"tt\"", "\"tt12345678901\"", "\"tt5/../x\"", "null")) assertTrue(bad, ids("tvdb:1", "\"imdb_id\": $bad, \"_tmdbId\": 7").isOwn)
        for (anime in listOf("mal", "kitsu", "anilist", "anidb")) assertTrue(anime, ids("$anime:1", """"imdb_id": "tt5", "moviedb_id": 7, "_tmdbId": 7""").isOwn)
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

    /** F168 */
    @Test fun `the service of a file and whether it is ready are said by its hints, or in its name`() {
        fun said(name: String, hints: String) = files(entry("https://a.test/1.mkv", name, "", hints)).single().source.let { it.service to it.ready }
        assertEquals("AllDebrid" to true, said("", """"service": "alldebrid", "cached": true"""))
        assertEquals("AllDebrid" to false, said("", """"service": "alldebrid", "cached": false"""))
        for (cached in listOf("null", "0", "\"false\"")) assertEquals("only false says anything", "TorBox" to true, said("", """"service": "torbox", "cached": $cached"""))
        for ((service, written) in listOf("Real-Debrid" to "Real-Debrid", "ALL_DEBRID" to "AllDebrid", "premiumize" to "Premiumize", "debrid link" to "Debrid-Link", "offcloud" to "Offcloud", "easynews" to "Easynews", "put-io" to "put.io", "Put.io" to "put.io")) {
            assertEquals(written, said("", """"service": "$service"""").first)
            assertEquals(written, said("Films $service 4K", "").first)
        }
        for ((name, first) in listOf("TorBox or RealDebrid" to "TorBox", "[TB+] RealDebrid" to "TorBox", "Put.io [RD]" to "put.io", "AD RD" to "AllDebrid", "EN [EN] TB" to "Easynews")) assertEquals(name, first, said(name, "").first)
        for ((code, written) in listOf("RD" to "Real-Debrid", "AD" to "AllDebrid", "TB" to "TorBox", "PM" to "Premiumize", "DL" to "Debrid-Link", "OC" to "Offcloud", "EN" to "Easynews")) {
            assertEquals(written to true, said("[$code+] Films 4K", ""))
            assertEquals(written to false, said("Films [$code download] 1080p", ""))
            assertEquals(written to true, said("[$code] Films", ""))
            assertEquals((if (code == "EN") null else written) to false, said("$code ⏳ 4K", ""))
            assertEquals(written to false, said("[$code] ⏳ 4K", """"cached": true"""))
        }
        assertEquals("the hints go first", "AllDebrid" to true, said("[TB+] Films", """"service": "alldebrid""""))
        for (name in listOf("RD+ Films", "[XX+] Films", "⚡ Films", "Films WEB-DL", "Films WEB DL 1080p", "Films Web DL 1080p", "web dl", "output.io", "ADDS", "[rd+] Films", "")) assertEquals(name, null to true, said(name, """"service": "another""""))
        assertEquals(null to false, said("", """"service": "another", "cached": false"""))
    }

    /** F168: as three real addons write them. */
    @Test fun `the ways that addons write a file are all read`() {
        val nebula = files(entry("https://a.test/1", "👑 Nebula [4K DV]", "", """"service": "alldebrid", "cached": true, "filename": "la.venganza.2026.2160p.DV.HDR10.HEVC.Spanish.mkv"""")).single().source
        assertEquals(listOf("AllDebrid", true, Quality.UHD, true, listOf("es")), listOf(nebula.service, nebula.ready, nebula.quality, nebula.hdr, nebula.languages))

        fun hidden(name: String) = files(entry("https://a.test/1", name, "pkg-9f66-rdvijpiiqkc70.mkv\n💾 8.50 GB · ID #163409", """"filename": "pkg-9f66-rdvijpiiqkc70.mkv"""")).single().source
        for (name in listOf("Nebula [AllDebrid]\\n1080p", "Nebula [AllDebrid]\\nNoche.infinita.(2015).(Spanish.English.Subs).WEBRip.m1080p.x264-AC3.AAC.(group).mkv"))
            assertEquals(name, listOf("AllDebrid", true, Quality.FHD), hidden(name).let { listOf(it.service, it.ready, it.quality) })
        assertEquals(listOf("DD", "AAC"), hidden("Nebula [AllDebrid]\\nNoche.WEBRip.m1080p.x264-AC3.AAC.(group).mkv").audioCodecs)

        fun described(name: String, title: String = "The Film", filename: String = "Film.2026.1080p.Spanish.English.WEB.DL.4.51.GB.mkv") = files(entry("https://a.test/1", name,
            "🎬 $title\n🔊 Español - Inglés\n💾 4.51 GB\n👤 49 fuentes\n🧲 Torrent · site\n📄 The.Film.2026.1080p.WEB-DL.DUAL.ESP.ENG.DDP5.1.AC3.x265.10bit-GRP.mkv", """"filename": "$filename"""")).single().source
        assertEquals(listOf("AllDebrid", true), described("AD ⚡ 4K").let { listOf(it.service, it.ready) })
        assertEquals(listOf("AllDebrid", false), described("AD ⏳ 1080p").let { listOf(it.service, it.ready) })
        assertEquals(listOf("AllDebrid", true, true), described("AD ⚡ 4K Dolby Vision").let { listOf(it.service, it.ready, it.hdr) })
        val plain = described("AD ⏳ 1080p")
        assertEquals("the sound of the line with the file's name", listOf("DD+", "DD"), plain.audioCodecs)
        assertEquals(setOf("es", "en"), plain.languages.toSet())
        // The film's name says nothing of the file.
        for (title in listOf("4K", "Atmos", "HDR Remux", "Opus in French")) {
            val s = described("AD", title, "pkg.mkv")
            assertEquals(title, listOf(Quality.FHD, false, false, false, listOf("DD+", "DD"), listOf("es", "en")), listOf(s.quality, s.atmos, s.hdr, s.remux, s.audioCodecs, s.languages))
        }
    }

    /** F167 */
    @Test fun `a rating and genres may come among the links, which are never kept`() {
        fun title(more: String) = titleOf(JSONObject(FakeAddon.film(1, more = ", $more")), MediaType.MOVIE)!!
        fun link(category: String, name: String) = """{"category": "$category", "name": "$name", "url": "https://elsewhere.test/x"}"""
        assertEquals(6.0, title(""""links": [${link("genres", "9")}, ${link("IMDb", "6,0")}, ${link("imdb", "7")}]""").rating)
        assertEquals("its own goes first", 5.5, title(""""imdbRating": "5.5", "links": [${link("imdb", "6.0")}]""").rating)
        for (bad in listOf("0", "11", "good", "-1", "NaN")) assertNull(bad, title(""""links": [${link("imdb", bad)}]""").rating)
        val all = title(""""genres": ["Acción", 5, ""], "genre": ["Not read"], "links": [${link("genres", "Suspense")}, ${link("Cast", "Somebody")}, ${link("Genres", "Acción")}]""")
        assertEquals(listOf("Acción", "Suspense"), all.genres)
        assertEquals(listOf("Drama"), title(""""genre": "Drama"""").genres)
        assertFalse("elsewhere" in all.toJson().toString())
        assertEquals(all, titleOf(JSONObject(all.toJson().toString()), MediaType.MOVIE))
    }

    /** B449 */
    @Test fun `an addon that refuses has that said until it answers, is switched off or has another address`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val fake = FakeAddon("https://refusing.test/k3y", "meta/movie/tmdb%3A1.json" to "{}")
        val a = FakeAddon.addon(address = fake.address)
        val client = fake.client()
        val refused = { com.nubusoft.replayer.data.Refusals.has(a.address) }
        fun ask(status: Int) { fake.status = status; runCatching { client.meta(a, MediaType.MOVIE, "tmdb:1") } }
        ask(403); assertTrue(refused())
        ask(500); assertTrue("that says nothing of the key", refused())
        ask(200); assertFalse(refused())
        ask(401); assertTrue(refused())
        val secrets = com.nubusoft.replayer.data.Secrets(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSharedPreferences("refusing", 0))
        secrets.setAddons(listOf(a))
        assertTrue(refused())
        secrets.setAddons(listOf(a.copy(enabled = false)))
        assertFalse(refused())
        secrets.setAddons(listOf(a)); ask(401)
        secrets.setAddons(listOf(a.copy(address = "https://refusing.test/other")))
        assertFalse(refused())
    }

    /** B449 */
    @Test fun `an Origin that refuses its key has that said until it answers, or is switched off`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        var status = 401
        fun origin(key: String) = com.nubusoft.replayer.origin.Origin("https://refusing.test", key, { _, _ -> com.nubusoft.replayer.net.HttpResult(status, """{"items": []}""".toByteArray()) })
        val o = origin("k")
        fun ask() = runCatching { o.page("popular", MediaType.MOVIE, 0, 1) }
        ask()
        assertEquals("another key is another", listOf(true, false), listOf(o.refused, origin("k2").refused))
        status = 503; ask(); assertTrue(o.refused)
        status = 200; ask(); assertFalse(o.refused)
        status = 403; ask()
        val secrets = com.nubusoft.replayer.data.Secrets(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSharedPreferences("refusing-origin", 0))
        secrets.setCatalogs("https://refusing.test", "k", true, false)
        assertTrue(secrets.origin()!!.refused)
        secrets.setCatalogs("https://refusing.test", "", false, false)
        assertFalse(secrets.savedOrigin()!!.refused)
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
