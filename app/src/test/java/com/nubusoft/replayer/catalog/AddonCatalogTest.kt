// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.addon.AddonTitles
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.FakeAddon
import com.nubusoft.replayer.addon.FakeAddon.Companion.film
import com.nubusoft.replayer.addon.FakeAddon.Companion.metas
import com.nubusoft.replayer.addon.IdSources
import com.nubusoft.replayer.addon.Part
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.TestKeyStore
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.player.PlayRequest
import com.nubusoft.replayer.ui.nextEpisode
import com.nubusoft.replayer.ui.smallCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import org.json.JSONObject

/** An addon as one more provider of the catalog (B950 to B957). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class AddonCatalogTest {
    @get:Rule val tmp = TemporaryFolder()
    private val fake = FakeAddon()
    private lateinit var addons: Addons
    private val prefs = PlaybackPrefs()

    @Before fun start() {
        TestKeyStore.install()
        val context = ApplicationProvider.getApplicationContext<Context>()
        FileFactsStore.init(context)
        Playback.device = com.nubusoft.replayer.player.DeviceAnswers(context)
        Playback.secrets = Secrets(context.getSharedPreferences("addon-catalog", Context.MODE_PRIVATE)).apply { setAddons(listOf(FakeAddon.addon())) }
        addons = Addons({ Playback.secrets }, fake.client(), { on -> AddonTitles(File(tmp.root, "addons.sqlite"), fake.client(), on, IdSources(hasKey = { false }, tmdb = { null })) }, { _, _ -> null })
        fake.pages["catalog/movie/popular.json"] = metas(film(901, "Its own word for Avatar"), film(10378, "Big Buck Bunny"))
        fake.pages["catalog/series/popular.json"] = """{"metas": [{"id": "tmdb:70523", "type": "series", "name": "Dark"}]}"""
        fake.pages["meta/movie/tmdb%3A10378.json"] = """{"meta": {"id": "tmdb:10378", "type": "movie", "name": "Big Buck Bunny", "description": "A rabbit.", "releaseInfo": "2008"}}"""
        fake.pages["meta/series/tmdb%3A70523.json"] = """{"meta": {"id": "tmdb:70523", "type": "series", "name": "Dark", "videos": [
            {"id": "own-1", "season": 1, "episode": 1, "title": "One", "released": "2017-12-01"}, {"id": "own-2", "season": 1, "episode": 2, "released": "2017-12-01"},
            {"id": "own-3", "season": 2, "episode": 1}, {"id": "own-4", "season": 2, "episode": 2, "released": "2999-01-01"}]}}"""
    }

    @After fun stop() = addons.titles.close()

    private fun repo(nebula: Boolean = false) =
        CatalogRepository(if (nebula) NebulaReader.open(smallCatalog(File(tmp.root, "nebula.sqlite"), 3)) else null, null, File(tmp.root, "catalog.sqlite"), null, addons)
    private fun streams(name: String) = """{"streams": [{"url": "https://a.test/1", "behaviorHints": {"filename": "$name"}}]}"""

    /** B950, B951, B955 */
    @Test fun `alone, it has rows, a grid, a search and pages`() = repo().use { r ->
        assertTrue(r.answers())
        r.refreshRow(RowKind.POPULAR, MediaType.MOVIE)
        assertEquals(listOf(901L, 10378L), r.row(RowKind.POPULAR, MediaType.MOVIE).map { it.tmdbId })
        assertEquals("none of those that nobody orders", 0, r.row(RowKind.TOP_RATED, MediaType.MOVIE).size)
        assertEquals(listOf(Sort.POPULAR), r.sorts)
        assertEquals(listOf(901L, 10378L), r.browse(BrowseFilter(MediaType.MOVIE), 0, 30).map { it.tmdbId })
        assertEquals(listOf(10378L), r.search("bunny").map { it.tmdbId })
        val detail = r.detail(r.card(MediaType.MOVIE, 10378)!!.titleId)!!
        assertEquals(listOf("A rabbit.", false, 2008), listOf(detail.overview, detail.filesFailed, detail.card.year))
    }

    /** B990 */
    @Test fun `it says that a key is needed only when that is why there is nothing`() {
        val mine = metas("""{"id": "tt0000001", "type": "movie", "name": "One"}""")
        repo().use { r ->
            assertFalse("nothing was asked", r.needsTmdb())
            r.browse(BrowseFilter(MediaType.SERIES), 0, 30)
            fake.pages["catalog/movie/popular.json"] = mine
            r.browse(BrowseFilter(MediaType.MOVIE), 0, 30)
            assertTrue(r.needsTmdb(MediaType.MOVIE))
            assertFalse("a series is shown", r.needsTmdb() || r.needsTmdb(MediaType.SERIES))
        }
        repo(nebula = true).use { r -> assertFalse("Nebula has films", r.needsTmdb(MediaType.MOVIE)) }
    }

    /** B264 */
    @Test fun `a grid of some years goes on past the pages that have none of them`() = repo().use { r ->
        fun page(from: Int, year: Int) = metas(*Array(100) { film(from + it).replace("2008", "$year") })
        fake.pages["catalog/movie/paged.json"] = page(1000, 2008)
        fake.pages["catalog/movie/paged/skip=100.json"] = page(1100, 2008)
        fake.pages["catalog/movie/paged/skip=200.json"] = page(1200, 1999)
        assertEquals((1200L..1229L).toList(), r.browse(BrowseFilter(MediaType.MOVIE, maxYear = 2000), 0, 30).map { it.tmdbId })
        // Ten rounds are the most, and nobody is asked once every list has ended.
        fake.asked.clear()
        for (i in 3..40) fake.pages["catalog/movie/paged/skip=${i}00.json"] = page(1000 + i * 100, 2008)
        assertEquals(emptyList<Long>(), r.browse(BrowseFilter(MediaType.MOVIE, maxYear = 1950), 0, 30).map { it.tmdbId })
        assertTrue("${fake.asked}", fake.asked.size < 10)
    }

    private fun asking(r: CatalogRepository, answer: (String) -> JSONObject?): List<String> {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        r.askTmdb = { path, _ -> asked += path; answer(path) }
        return asked
    }

    /** F167 */
    @Test fun `a title without pictures has those of another catalog here`() {
        val origin = object : com.nubusoft.replayer.origin.Origin("https://127.0.0.1:1", "key") {
            override fun page(list: String, type: MediaType, offset: Int, limit: Int) =
                if (offset > 0 || type == MediaType.SERIES) emptyList() else listOf(JSONObject("""{"tmdbid": 10378, "title": "Big Buck Bunny", "poster": "/o.jpg", "type": "movie"}"""))
        }
        CatalogRepository(null, origin, File(tmp.root, "catalog.sqlite"), null, addons).use { r ->
            Playback.secrets.setTmdbKey("k")
            val asked = asking(r) { null }
            r.refreshRow(RowKind.POPULAR, MediaType.MOVIE)
            val card = addons.titles.card(MediaType.MOVIE, 10378)!!
            assertEquals(null to "/o.jpg", card.posterPath to r.pictured(card).posterPath)
            assertEquals(emptyList<String>(), asked)
        }
    }

    /** F167 */
    @Test fun `else TMDB is asked for them once, and never without a key`() = repo().use { r ->
        var fails = true
        val asked = asking(r) { path ->
            if (fails) throw java.io.IOException()
            if ("901" in path) null else JSONObject("""{"poster_path": "/p.jpg", "backdrop_path": "/b.jpg"}""")
        }
        fun cards() = r.browse(BrowseFilter(MediaType.MOVIE), 0, 30)
        assertEquals(listOf(null, null), cards().map { r.pictured(it).posterPath })
        assertEquals("without a key it stays so", emptyList<String>(), asked)
        Playback.secrets.setTmdbKey("k")
        assertEquals(listOf(null, null), cards().map { r.pictured(it).posterPath })
        assertEquals("no answer: it is asked again", 2, asked.size)
        fails = false
        repeat(2) { assertEquals(listOf(null, "/p.jpg" to "/b.jpg"), cards().map { c -> r.pictured(c).let { p -> p.posterPath?.let { it to p.backdropPath } } }) }
        assertEquals("then once each, also of what it doesn't know", 4, asked.size)
        assertTrue(asked.all { it.startsWith("movie/") })
        assertEquals("kept with the title", "/p.jpg", cards().last().posterPath)
        assertEquals("what an addon doesn't list isn't asked about", null, r.pictured(cards().first().copy(tmdbId = 5)).posterPath)
        assertEquals(4, asked.size)
    }

    /** F167 */
    @Test fun `without a TMDB key an addon's genres are those of TMDB's that it names, in the app's language`() = repo().use { r ->
        fun link(name: String) = """{"category": "Genres", "name": "$name", "url": "https://elsewhere.test/x"}"""
        fake.pages["catalog/movie/popular.json"] = metas(film(1, more = """, "genres": ["accion", "Of its own"], "links": [${link("Suspense")}]"""), film(2, more = """, "links": [${link("Sci-Fi & Fantasy")}, ${link("Action")}]"""), film(3))
        val was = Playback.language
        try {
            Playback.language = { "es" }
            val before = r.learned.intValue
            r.browse(BrowseFilter(MediaType.MOVIE), 0, 30)
            r.learn(); r.learn()
            assertEquals("the screens are told once", before + 1, r.learned.intValue)
            assertEquals(listOf("Acción", "Suspense", "Sci-Fi & Fantasy"), r.genres(MediaType.MOVIE))
            assertEquals(listOf(1L, 2L), r.browse(BrowseFilter(MediaType.MOVIE, genre = "Acción"), 0, 30).map { it.tmdbId }.sorted())
            assertEquals(listOf("Acción", "Suspense"), r.detail(r.card(MediaType.MOVIE, 1)!!.titleId)!!.genres)
            Playback.language = { "en" }
            assertEquals(listOf("Action", "Thriller", "Sci-Fi & Fantasy"), r.genres(MediaType.MOVIE))
            Playback.secrets.setTmdbKey("k")
            asking(r) { null }
            assertEquals("with a key, TMDB's alone", emptyList<String>(), r.genres(MediaType.MOVIE))
            assertEquals(emptyList<String>(), r.detail(r.card(MediaType.MOVIE, 1)!!.titleId)!!.genres)
        } finally { Playback.language = was }
    }

    /** B358 */
    @Test fun `with a key and an addon, a search has TMDB's titles after everybody's`() = repo().use { r ->
        MediaType.entries.forEach { r.refreshRow(RowKind.POPULAR, it) }
        assertEquals("no key", false, r.seeksTmdb)
        Playback.secrets.setTmdbKey("k")
        fun found(id: Int, name: String, genre: Int, date: String, popularity: Int) = """{"id": $id, "popularity": $popularity, "title": "$name", "name": "$name", "genre_ids": [$genre], "release_date": "$date", "first_air_date": "$date"}"""
        val asked = asking(r) { path ->
            if (path.startsWith("search/movie")) JSONObject("""{"results": [${found(10378, "Big Buck Bunny", 16, "2008-01-01", 99)}, ${found(6, "Bunny Six", 16, "2010-01-01", 3)}, ${found(5, "Bunny Five", 35, "1999-01-01", 7)}]}""")
            else if (path.startsWith("search/tv")) JSONObject("""{"results": [${found(8, "Bunny Tie", 16, "2001-01-01", 7)}, ${found(5, "Bunny Series", 16, "2012-01-01", 50)}]}""")
            else null
        }
        val here = r.search("bunny")
        assertEquals("not asked yet", emptyList<TitleCard>(), r.more("bunny", SearchFilter(), here))
        assertTrue(r.seekTmdb("bunny"))
        assertEquals("one page of each", 2, asked.count { it.startsWith("search/") && "query=bunny" in it && "language=" in it && "page=" !in it })
        val more = r.more("bunny", SearchFilter(), here)
        assertEquals("not the film that the addon gave; the best known first, whatever it is", listOf("Bunny Series", "Bunny Five", "Bunny Tie", "Bunny Six"), more.map { it.title })
        assertEquals("of another search", 0, r.more("bunn", SearchFilter(), here).size)
        fun left(filter: SearchFilter) = r.more("bunny", filter, here).map { it.title }
        assertEquals(listOf("Bunny Series", "Bunny Six"), left(SearchFilter(minYear = 2005)))
        assertEquals(listOf("Bunny Five", "Bunny Tie"), left(SearchFilter(maxYear = 2005)))
        assertEquals(listOf("Bunny Five"), left(SearchFilter(genre = "Comedy")))
        assertEquals("nothing is known of its files", emptyList<String>(), left(SearchFilter(uhdOnly = true)) + left(SearchFilter(hdrOnly = true)))
        // As any other from here on, but in no row and no grid.
        val five = more[1]
        assertEquals("Bunny Five", r.detail(five.titleId)!!.card.title)
        assertTrue(r.browse(BrowseFilter(MediaType.MOVIE), 0, 100).none { it.tmdbId == 5L } && r.row(RowKind.POPULAR, MediaType.MOVIE).none { it.tmdbId == 5L })
        fake.pages["stream/movie/tmdb%3A5.json"] = streams("Bunny.Five.1080p.mkv")
        kotlinx.coroutines.runBlocking { addons.ask(com.nubusoft.replayer.addon.FilesOf(MediaType.MOVIE, 5)) }
        assertEquals(1, r.movieSources(five.titleId).size)
    }

    /** B358: kept in My List, it opens after a restart too. */
    @Test fun `a title of TMDB's that was saved is found again, and not without an addon`() = repo().use { r ->
        val saved = TitleCard(1, 5, MediaType.MOVIE, "Bunny Five", 1999, null, null, null, Quality.UNKNOWN, false)
        val again = r.find(saved)!!
        assertEquals("Bunny Five", r.detail(again.titleId)!!.card.title)
        Playback.secrets.setAddons(emptyList())
        assertEquals(null, r.find(saved))
    }

    /** B336 */
    @Test fun `who made a title comes with TMDB's details, or from the addon without a key`() = repo().use { r ->
        fun people(vararg names: String) = names.joinToString { """{"name": "$it", "job": "Director"}""" }
        fake.pages["meta/series/tmdb%3A70523.json"] = """{"meta": {"id": "tmdb:70523", "type": "series", "name": "Dark", "director": ["One"], "links": [
            {"name": "Two", "category": "Cast", "url": "https://a.test/never"}, {"name": "Three", "category": "Writers"}]}}"""
        MediaType.entries.forEach { r.refreshRow(RowKind.POPULAR, it) }
        val (film, series) = r.card(MediaType.MOVIE, 10378)!! to r.card(MediaType.SERIES, 70523)!!
        assertEquals(Credits(listOf("One"), listOf("Two"), created = false), r.detail(series.titleId)!!.credits)
        assertEquals("nobody says", Credits(), r.detail(film.titleId)!!.credits)
        Playback.secrets.setTmdbKey("k")
        val asked = asking(r) { path ->
            if ("credits" !in path) JSONObject("""{"title": "T"}""")
            else if (path.startsWith("tv/")) JSONObject("""{"name": "Dark", "created_by": [{"name": "Baran"}, {"name": "Jantje"}, {"name": "Third"}], "credits": {"cast": [${people("a", "b", "c", "d", "e", "f")}]}}""")
            else JSONObject("""{"title": "Bunny", "credits": {"cast": [], "crew": [{"name": "Not", "job": "Writer"}, ${people("Sacha")}]}}""")
        }
        assertEquals("no more than fit, and the addon's no longer", Credits(listOf("Baran", "Jantje"), listOf("a", "b", "c", "d", "e"), created = true), r.detail(series.titleId)!!.credits)
        r.learn() // Of everything there is, without who made it.
        assertEquals(Credits(listOf("Sacha")), r.detail(film.titleId)!!.credits)
        assertEquals(Credits(listOf("Sacha")), r.glance(film).credits)
        r.detail(film.titleId)
        assertEquals("with the details, and once", 1, asked.count { it.startsWith("movie/10378?") && it.endsWith("&append_to_response=credits") })
    }

    /** B953 */
    @Test fun `a title that another provider has is one title, with the files of both`() = repo(nebula = true).use { r ->
        r.refreshRow(RowKind.POPULAR, MediaType.MOVIE)
        val card = r.card(MediaType.MOVIE, 901)!!
        assertEquals("Nebula's word goes first", "Avatar", card.title.substringBefore(' '))
        assertEquals(1, r.row(RowKind.POPULAR, MediaType.MOVIE).count { it.tmdbId == 901L })
        assertEquals(1, r.movieSources(card.titleId).size)
        fake.pages["stream/movie/tmdb%3A901.json"] = streams("Avatar.1080p.mkv")
        r.askAddons(card, null, null)
        assertEquals(setOf("nebula", "addon"), r.movieSources(card.titleId).map { it.uri.substringBefore(':') }.toSet())
    }

    /** B956, B663 */
    @Test fun `a series has the episodes that aired, whose files are asked for one by one`() = repo().use { r ->
        r.browse(BrowseFilter(MediaType.SERIES), 0, 30)
        val card = r.card(MediaType.SERIES, 70523)!!
        val detail = r.detail(card.titleId)!!
        assertEquals(listOf(1 to 2, 2 to 1), detail.seasons.map { it.number to it.episodeCount })
        assertEquals(listOf(1 to 0, 2 to 0), r.episodes(card.titleId, 1).map { it.episode to it.sources.size })
        assertEquals(mapOf(1 to EpisodeInfo("One")), r.episodeInfo(card.titleId, 1))
        assertTrue(r.unasked(card, 1, 2))
        val at = PlayRequest(card, "addon:x", 1, 1)
        fake.asked.clear()
        assertEquals("known to follow, but not which file", listOf(Addons.UNASKED, 1, 2), nextEpisode(r, at, prefs)!!.let { listOf(it.uri, it.season, it.episode) })
        assertEquals(emptyList<String>(), fake.asked)
        fake.pages["stream/series/own-2.json"] = streams("Dark.S01E02.1080p.mkv")
        val next = nextEpisode(r, at, prefs, ask = true)!!
        assertTrue(Addons.of(next.uri, addons.all) != null)
        assertEquals(listOf("stream/series/own-2.json"), fake.asked)
        fake.pages["stream/series/own-3.json"] = """{"streams": []}"""
        assertNull("none has it: no card", nextEpisode(r, next, prefs, ask = true))
        assertNull("nor for one that hasn't aired", nextEpisode(r, PlayRequest(card, "addon:x", 2, 1), prefs))
    }

    /** B961 */
    @Test fun `with its titles switched off it lists none, and still gives files`() = repo(nebula = true).use { r ->
        addons.save(addons.all.map { it.copy(off = setOf(Part.TITLES)) })
        r.refreshRow(RowKind.POPULAR, MediaType.MOVIE)
        assertNull(r.card(MediaType.MOVIE, 10378))
        assertEquals(emptyList<String>(), fake.asked)
        assertTrue(r.unasked(r.card(MediaType.MOVIE, 901)!!, null, null))
    }
}
