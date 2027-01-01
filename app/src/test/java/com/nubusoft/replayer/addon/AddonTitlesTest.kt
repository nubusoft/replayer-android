// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import com.nubusoft.replayer.addon.FakeAddon.Companion.addon
import com.nubusoft.replayer.addon.FakeAddon.Companion.film
import com.nubusoft.replayer.addon.FakeAddon.Companion.metas
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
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
    private var titles = AddonTitles(file, fake.client(), { on }, IdSources(hasKey = { tmdb != null }, language = { "es-ES" }, tmdb = { tmdb!!(it) }), { now })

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

    private fun imdb(from: Int, count: Int = 20) = metas(*Array(count) { """{"id": "tt${1000 + from + it}", "type": "movie", "name": "Film ${from + it}"}""" })
    private fun knowsAll(path: String) = JSONObject("""{"movie_results": [{"id": ${path.substringAfter("find/tt").substringBefore('?')}}]}""")

    /** F181 */
    @Test fun `a list whose titles all need the key stops at its first page, and goes on with one`() {
        fake.pages["catalog/movie/popular.json"] = metas()
        fake.pages["catalog/movie/paged.json"] = imdb(0)
        for (n in 1..5) fake.pages["catalog/movie/paged/skip=${n * 20}.json"] = imdb(n * 20)
        titles.ask(MediaType.MOVIE, 60, again = true)
        titles.ask(MediaType.MOVIE, 60, again = false)
        assertEquals(1, fake.asked.count { "paged" in it })
        assertFalse(titles.goesOn(MediaType.MOVIE))
        assertTrue(titles.needsKey(null) && titles.needsKey(MediaType.MOVIE))
        assertFalse("it has no list of series asked yet", titles.needsKey(MediaType.SERIES))
        tmdb = ::knowsAll
        titles.forget()
        titles.ask(MediaType.MOVIE, 60, again = true)
        assertEquals(60, shown(60).single().size)
        assertFalse(titles.needsKey(null))
    }

    /** F181: what happened with an addon of `tt` ids alone. It had begun to refuse 4 s before the key came. */
    @Test fun `with the key, lists that had just failed are asked again at once`() {
        fake.pages["catalog/movie/popular.json"] = metas()
        fake.pages["catalog/movie/paged.json"] = imdb(0)
        fake.status = 429
        titles.ask(MediaType.MOVIE, 20, again = true)
        assertEquals(listOf(emptyList<Int>()), shown())
        now += 4_000
        fake.status = 200
        tmdb = ::knowsAll
        titles.ask(MediaType.MOVIE, 20, again = true)
        assertEquals("a failure is good for 30 s", listOf(emptyList<Int>()), shown())
        assertFalse(titles.retries(MediaType.MOVIE))
        titles.forget()
        titles.ask(MediaType.MOVIE, 20, again = true)
        assertEquals(20, shown().single().size)
    }

    /** F181 */
    @Test fun `an answer from before the key came doesn't count against what came after`() {
        fake.pages["catalog/movie/popular.json"] = metas()
        fake.pages["catalog/movie/paged.json"] = imdb(0)
        fake.onAsked = { tmdb = ::knowsAll; titles.forget(); fake.onAsked = {} }
        titles.ask(MediaType.MOVIE, 20, again = true)
        titles.ask(MediaType.MOVIE, 20, again = true)
        assertEquals(20, shown().single().size)
    }

    /** F181 */
    @Test fun `a list that failed can be asked again after 30 seconds`() {
        fake.status = 500
        titles.ask(MediaType.MOVIE, 20, again = true)
        now += 30_000
        assertTrue(titles.retries(MediaType.MOVIE))
        assertFalse(titles.retries(MediaType.SERIES))
    }

    /** F166 */
    @Test fun `a title is known by the ids that its item carries, but one of an anime database`() {
        fake.pages["catalog/movie/popular.json"] = metas(
            """{"id": "tt0000001", "type": "movie", "name": "One", "_tmdbId": 1}""", """{"id": "tvdb:2", "type": "movie", "name": "Two", "imdb_id": "tt0000002", "_tmdbId": "2"}""",
            """{"id": "tvdb:3", "type": "movie", "name": "Three", "imdb_id": "tt0000003"}""",
            """{"id": "mal:4", "type": "movie", "name": "Four", "releaseInfo": "2014", "imdb_id": "tt0000004", "_tmdbId": 4}""",
        )
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals("without a key", listOf(listOf(1, 2)), shown())
        assertTrue(titles.needsKey(on[0]))
        assertEquals("tt0000002", titles.imdbOf(on[0], MediaType.MOVIE, 2))
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        tmdb = { path ->
            asked += path
            JSONObject(if (path.startsWith("find/tt0000003?")) """{"movie_results": [{"id": 3}]}""" else """{"results": [{"id": 40, "title": "Four", "original_title": "Four", "release_date": "2014-01-01"}]}""")
        }
        titles.ask(MediaType.MOVIE, 10, again = true)
        assertEquals("the anime by its name and year", listOf(listOf(1, 2, 3, 40)), shown())
        assertEquals("the others aren't asked about", listOf("find/tt0000003?external_source=imdb_id&language=es-ES"), asked.filter { it.startsWith("find/") })
        assertEquals("mal:4", titles.ownId(on[0], MediaType.MOVIE, 40))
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

    /** F175 */
    @Test fun `details that aren't strictly JSON are no answer`() {
        fake.pages["catalog/movie/popular.json"] = metas(film(1))
        titles.ask(MediaType.MOVIE, 1, again = true)
        for (bad in HostileAnswerTest.HIDDEN + "{'meta': ${film(1, "Another")}}") {
            fake.pages["meta/movie/tmdb%3A1.json"] = bad
            fake.asked.clear()
            assertEquals("Film 1", titles.said(MediaType.MOVIE, 1, ask = true).single().name)
            assertEquals(1, fake.asked.size)
        }
    }

    /** F175: of films, and as many of series. */
    @Test fun `TMDB is asked about a thousand ids at a time, and the rest wait for the next`() {
        fun some(from: Int) = metas(*Array(500) { """{"id": "tt${from + it}", "type": "movie", "name": "Film ${from + it}"}""" })
        fake.pages["catalog/movie/popular.json"] = some(1000)
        fake.pages["catalog/movie/paged.json"] = some(2000)
        fake.pages["catalog/movie/paged/skip=500.json"] = some(3000)
        fake.pages["catalog/movie/paged/skip=1000.json"] = metas()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        tmdb = { path -> asked.incrementAndGet(); JSONObject("""{"movie_results": [{"id": ${path.substringAfter("tt").substringBefore('?')}}]}""") }
        titles.ask(MediaType.MOVIE, 1300, again = true)
        assertEquals(1000, asked.get())
        assertEquals(1000, shown(2000).single().size)
        titles.ask(MediaType.MOVIE, 1300, again = true)
        assertEquals(1500, asked.get())
        assertEquals(1500, shown(2000).single().size)
        titles.ask(MediaType.MOVIE, 1300, again = true)
        assertEquals(1500, asked.get())
        fake.pages["catalog/series/popular.json"] = some(5000).replace("\"movie\"", "\"series\"")
        titles.ask(MediaType.SERIES, 500, again = true)
        assertEquals("series have their own", 2000, asked.get())
    }

    /** F175 */
    @Test fun `of an addon's titles so many are kept, those that came last`() {
        titles.close()
        titles = AddonTitles(file, fake.client(), { on }, IdSources(hasKey = { false }), { now }, most = 3)
        val second = addon("00000000-0000-0000-0000-000000000002")
        on = listOf(second, addon())
        fake.pages["catalog/movie/popular.json"] = metas(film(1), film(2), film(3))
        titles.ask(MediaType.MOVIE, 3, again = true)
        assertEquals(listOf(listOf(1, 2, 3), listOf(1, 2, 3)), shown())
        on = listOf(addon())
        now += 25L * 60 * 60_000
        fake.pages["catalog/movie/popular.json"] = metas(film(1), film(4))
        titles.ask(MediaType.MOVIE, 2, again = true)
        assertEquals(listOf(listOf(1, 4)), shown())
        assertEquals("2 is the one not seen for the longest", setOf(1L, 3L, 4L), titles.ids().getValue(MediaType.MOVIE))
        on = listOf(second)
        assertEquals("each its own", listOf(listOf(1, 2, 3)), shown())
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

    /** F166 */
    @Test fun `a title under the addon's own id is placed by its name and year, when only one can be it`() {
        fun own(id: Int, name: String, more: String) = """{"id": "own:$id", "type": "movie", "name": "$name", $more}"""
        val year = "\"releaseInfo\": \"2014\""
        fake.pages["catalog/movie/popular.json"] = metas(
            own(1, "El niño", year), own(2, "Twice", year), own(3, "Other year", year), own(4, "No year", "\"genres\": []"),
            own(5, "Released", "\"released\": \"2014-05-01T00:00:00.000Z\""), own(6, "Known", year), film(60, "Known"),
        )
        titles.ask(MediaType.MOVIE, 1, again = true)
        assertEquals("no key", listOf(listOf(60)), shown())
        fun result(id: Int, title: String, year: Int, original: String = title) = """{"id": $id, "title": "$title", "original_title": "$original", "release_date": "$year-01-01"}"""
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        assertTrue(titles.needsKey(on[0]))
        tmdb = { path ->
            asked += path
            JSONObject("""{"results": [${when {
                "query=El" in path -> result(10, "The Kid", 2015, original = "EL NINO") + "," + result(11, "El niño perdido", 2014)
                "query=Twice" in path -> result(20, "Twice", 2014) + "," + result(21, "Twice", 2015)
                "query=Other" in path -> result(30, "Other year", 2012)
                "query=Released" in path -> result(50, "Released", 2014)
                "query=Known" in path -> result(60, "Known", 2014)
                else -> ""
            }}]}""")
        }
        titles.ask(MediaType.MOVIE, 1, again = true)
        assertEquals(listOf(listOf(10, 50, 60)), shown())
        assertFalse("one without a year isn't looked for", asked.any { "query=No" in it })
        assertEquals("own:1", titles.ownId(on[0], MediaType.MOVIE, 10))
        assertEquals("the addon's own word has the place", null, titles.ownId(on[0], MediaType.MOVIE, 60))
        asked.clear()
        titles.keepOnly(on.map { it.id })
        now += 25L * 60 * 60_000
        titles.ask(MediaType.MOVIE, 1, again = true)
        assertEquals("what it said is kept, also that it knows none", emptyList<String>(), asked.toList())
        assertEquals(listOf(listOf(10, 50, 60)), shown())
        now += 31L * 24 * 60 * 60_000
        titles.ask(MediaType.MOVIE, 1, again = true)
        assertEquals("a miss is asked again after 30 days", 2, asked.count { it.startsWith("search/movie") })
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
