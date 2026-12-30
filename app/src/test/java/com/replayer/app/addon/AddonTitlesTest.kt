// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.addon

import com.replayer.app.addon.FakeAddon.Companion.addon
import com.replayer.app.addon.FakeAddon.Companion.film
import com.replayer.app.addon.FakeAddon.Companion.metas
import com.replayer.app.catalog.MediaType
import com.replayer.app.catalog.Quality
import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class AddonTitlesTest {
    private val file = File.createTempFile("addons", ".sqlite").apply { delete() }
    private val fake = FakeAddon()
    private var on = listOf(addon())
    private var now = 1_000_000_000L
    private var tmdb: ((String) -> JSONObject?)? = null
    private val titles = AddonTitles(file, fake.client(), { on }, IdSources(hasKey = { tmdb != null }, language = { "es-ES" }, tmdb = { tmdb!!(it) }), { now })

    @After fun close() { titles.close(); file.delete() }

    private fun shown(limit: Int = 100) = titles.lists(MediaType.MOVIE, limit).map { l -> l.map { it.tmdbId.toInt() } }

    /** B951 */
    @Test fun `lists are joined by turns, as far as nothing to come can change it`() {
        assertEquals(listOf(1L, 4L, 2L, 3L), mixed(listOf(listOf(1, 2, 3), listOf(4, 1)), listOf(false, false)).titles)
        assertEquals("the second list goes on: what follows isn't decided", listOf(1L, 4L, 2L), mixed(listOf(listOf(1, 2, 3), listOf(4)), listOf(false, true)).titles)
        assertEquals(emptyList<Long>(), mixed(emptyList(), emptyList()).titles)
    }

    /** B951, F167 */
    @Test fun `more is asked for as it is wanted, by the items received`() {
        fake.pages["catalog/movie/popular.json"] = metas(film(1), film(2), film(3))
        fake.pages["catalog/movie/paged.json"] = metas(film(3), film(1), """{"id": "own:1", "type": "movie", "name": "Left out"}""")
        fake.pages["catalog/movie/paged/skip=3.json"] = metas(film(5))
        fake.pages["catalog/movie/paged/skip=4.json"] = metas()
        titles.ask(MediaType.MOVIE, 3, again = true)
        assertEquals(setOf("catalog/movie/popular.json", "catalog/movie/paged.json"), fake.asked.toSet())
        assertEquals(listOf(listOf(1, 3, 2)), shown())
        titles.ask(MediaType.MOVIE, 100, again = false)
        assertEquals(listOf(listOf(1, 3, 2, 5)), shown())
        val asked = fake.asked.size
        titles.ask(MediaType.MOVIE, 100, again = true)
        assertEquals("still good, and at its end", asked, fake.asked.size)
        now += 61 * 60_000
        fake.pages["catalog/movie/popular.json"] = metas(film(9))
        titles.ask(MediaType.MOVIE, 1, again = true)
        assertEquals(9, shown()[0][0])
    }

    /** B951, F171 */
    @Test fun `a list that fails is left out and the rest go on`() {
        fake.pages["catalog/movie/popular.json"] = metas(film(1), film(2))
        fake.pages["catalog/movie/paged.json"] = """{"metas": [{"id": "tmdb:10378", "ty"""
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals(listOf(listOf(1, 2)), shown())
        val asked = fake.asked.size
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals("a failure is good for 30 s", asked, fake.asked.size)
        now += 30_000
        fake.pages["catalog/movie/paged.json"] = metas(film(7))
        fake.pages["catalog/movie/paged/skip=1.json"] = metas(film(7))
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals("one that takes no notice of where to begin ends", listOf(listOf(1, 7, 2)), shown())
    }

    /** F166 */
    @Test fun `an IMDb id alone needs TMDB, whose word is kept`() {
        fake.pages["catalog/movie/popular.json"] = metas("""{"id": "tt0063350", "type": "movie", "name": "Night", "moviedb_id": 10331}""", """{"id": "tt2285752", "type": "movie", "name": "Tears"}""", """{"id": "tt0000009", "type": "movie", "name": "Nobody knows"}""")
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals(listOf(listOf(10331)), shown())
        assertTrue(titles.needsKey(on[0]))
        val asked = ArrayList<String>()
        tmdb = { path ->
            synchronized(asked) { asked += path }
            JSONObject(if ("tt2285752" in path) """{"movie_results": [{"id": 133701}]}""" else """{"movie_results": []}""")
        }
        assertFalse(titles.needsKey(on[0]))
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals("with a key, at once", listOf(listOf(10331, 133701)), shown())
        now += 25L * 60 * 60_000
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals("neither is asked again", setOf("find/tt2285752?external_source=imdb_id&language=es-ES", "find/tt0000009?external_source=imdb_id&language=es-ES"), asked.toSet())
        assertEquals(2, asked.size)
        assertEquals("tt0063350", titles.imdbOf(on[0], MediaType.MOVIE, 10331))
        assertEquals("tt2285752", titles.imdbOf(on[0], MediaType.MOVIE, 133701))
        // An addon's word is for itself alone.
        tmdb = null
        assertNull(titles.imdbOf(addon("00000000-0000-0000-0000-000000000002"), MediaType.MOVIE, 10331))
    }

    /** F115, F167 */
    @Test fun `the answer that turns an id brings TMDB's pictures, for a title without its own`() {
        fake.pages["catalog/movie/popular.json"] = metas(
            """{"id": "tt2285752", "type": "movie", "name": "Tears", "poster": "https://pictures.addon.test/a.jpg"}""",
            """{"id": "tt0000002", "type": "movie", "name": "Its own", "poster": "https://image.tmdb.org/t/p/w500/own.jpg"}""",
            """{"id": "tt0000003", "type": "movie", "name": "Wrong"}""")
        val answers = mapOf("tt2285752" to """"id": 1, "poster_path": "/p.jpg", "backdrop_path": "/b.jpg"""", "tt0000002" to """"id": 2, "poster_path": "/other.jpg", "backdrop_path": null""",
            "tt0000003" to """"id": 3, "poster_path": "https://elsewhere.test/x.jpg", "backdrop_path": "/../x.jpg"""")
        tmdb = { path -> JSONObject("""{"movie_results": [{${answers[path.substringAfter('/').substringBefore('?')]}}]}""") }
        titles.ask(MediaType.MOVIE, 10, again = true)
        fun pictures() = titles.lists(MediaType.MOVIE, 10).single().map { it.posterPath to it.backdropPath }
        assertEquals(listOf("/p.jpg" to "/b.jpg", "/own.jpg" to null, null to null), pictures())
        assertEquals("/p.jpg", titles.card(MediaType.MOVIE, 1)!!.posterPath)
        tmdb = null
        assertEquals("kept, also without the key", "/p.jpg", pictures()[0].first)
    }

    /** F167 */
    @Test fun `a title without a picture has that of another addon`() {
        val second = addon("00000000-0000-0000-0000-000000000002")
        fake.pages["catalog/movie/popular.json"] = metas(film(1, more = """, "poster": "https://image.tmdb.org/t/p/w500/a.jpg""""))
        on = listOf(second)
        titles.ask(MediaType.MOVIE, 1, again = true)
        fake.pages["catalog/movie/popular.json"] = metas(film(1))
        on = listOf(addon())
        titles.ask(MediaType.MOVIE, 1, again = true)
        assertNull(titles.card(MediaType.MOVIE, 1)!!.posterPath)
        on = listOf(addon(), second)
        assertEquals("/a.jpg", titles.card(MediaType.MOVIE, 1)!!.posterPath)
    }

    @Test fun `while TMDB doesn't answer, what it would tell waits`() {
        fake.pages["catalog/movie/popular.json"] = metas(film(1), """{"id": "tt2285752", "type": "movie", "name": "Tears"}""")
        tmdb = { throw IOException() }
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals(listOf(listOf(1)), shown())
        tmdb = { JSONObject("""{"movie_results": [{"id": 133701}]}""") }
        now += 30_000
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals(listOf(listOf(1, 133701)), shown())
    }

    /** B954 */
    @Test fun `a search finds what was brought, and what the addon answers joins it`() {
        fake.pages["catalog/movie/popular.json"] = metas(film(1, "Big Buck Bunny"), film(2, "El Niño"))
        titles.ask(MediaType.MOVIE, 1, again = true)
        assertEquals(listOf(1L), titles.search("buck b").map { it.tmdbId })
        assertEquals(listOf(2L), titles.search("nino").map { it.tmdbId })
        fake.pages["catalog/movie/find/search=tears.json"] = metas(film(133701, "Tears of Steel"))
        assertTrue(titles.seek("tears"))
        assertEquals(listOf(133701L), titles.search("tears").map { it.tmdbId })
        assertFalse(titles.seek("nothing"))
        assertEquals("one that only searches is in no list", listOf(listOf(1, 2)), shown())
    }

    /** B953, B956, B961, F167 */
    @Test fun `details come from the addon, and are kept under its id`() {
        fake.pages["catalog/series/popular.json"] = """{"metas": [{"id": "tmdb:70523", "type": "series", "name": "Dark"}]}"""
        fake.pages["meta/series/tmdb%3A70523.json"] = """{"meta": {"id": "tmdb:70523", "type": "series", "name": "Dark", "description": "Said by the addon", "videos": [
            {"id": "own-id-for-dark-1", "season": 1, "episode": 1, "title": "One", "released": "2017-12-01T00:00:00.000Z"}, {"id": "x", "title": "of no season"}]}}"""
        titles.ask(MediaType.SERIES, 1, again = true)
        assertEquals("nobody is asked", "", titles.said(MediaType.SERIES, 70523, ask = false).single().overview)
        assertEquals("Said by the addon", titles.said(MediaType.SERIES, 70523, ask = true).single().overview)
        assertEquals(listOf(AddonVideo("own-id-for-dark-1", 1, 1, "One", "2017-12-01")), titles.videos(on[0], 70523))
        fake.pages["meta/series/tmdb%3A70523.json"] = null
        now += 25L * 60 * 60_000
        assertEquals("a failure keeps the last", 1, titles.said(MediaType.SERIES, 70523, ask = true).single().videos.size)
        assertEquals(Quality.UNKNOWN, titles.card(MediaType.SERIES, 70523)!!.best)
        titles.noteBest(on[0], MediaType.SERIES, 70523, Quality.FHD, true)
        assertEquals(Quality.FHD to true, titles.card(MediaType.SERIES, 70523)!!.let { it.best to it.hasHdr })
        val was = on
        on = emptyList()
        assertNull("switched off, it has nothing", titles.card(MediaType.SERIES, 70523))
        titles.keepOnly(emptyList())
        on = was
        assertNull(titles.card(MediaType.SERIES, 70523))
    }
}
