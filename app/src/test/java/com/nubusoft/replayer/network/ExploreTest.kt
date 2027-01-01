// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.app.Application
import com.nubusoft.replayer.catalog.MediaType
import org.json.JSONArray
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
import java.io.IOException
import java.net.URLDecoder

/** A TMDB of a few titles, that answers a search as TMDB does: by words, whatever the year beside it. */
internal class FakeTmdb(vararg titles: JSONObject) {
    private val all = titles.toList()
    val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    var down = false

    fun ask(path: String): JSONObject? {
        asked += path
        if (down) throw IOException("down")
        val (what, query) = path.split('?')
        val kind = if ("tv" in what.split('/')) "series" else "movie"
        val english = query.endsWith("language=en-US")
        fun JSONObject.seen() = JSONObject(toString()).apply { if (english && has("english")) put("title", getString("english")) }
        if (!what.startsWith("search/")) return all.firstOrNull { it.getString("kind") == kind && it.getLong("id") == what.substringAfter('/').toLong() }?.seen()
        val text = folded(URLDecoder.decode(query.substringAfter("query=").substringBefore('&'), "UTF-8"))
        return JSONObject().put("results", JSONArray(all.filter { t ->
            t.getString("kind") == kind && listOf("title", "original_title", "name", "english").any { text in folded(t.optString(it)) }
        }.map { it.seen() }))
    }

    companion object {
        fun film(id: Long, title: String, date: String, original: String = title, english: String? = null, popularity: Double = 1.0, rating: Double = 0.0) = JSONObject()
            .put("kind", "movie").put("id", id).put("title", title).put("original_title", original).putOpt("english", english).put("release_date", date)
            .put("popularity", popularity).put("vote_average", rating).put("poster_path", "/p$id.jpg").put("overview", "About $title")
        fun series(id: Long, name: String, date: String = "2010-01-01", popularity: Double = 1.0) =
            JSONObject().put("kind", "series").put("id", id).put("name", name).put("original_name", name).put("first_air_date", date).put("popularity", popularity)
    }
}

/** As exploring [folder] with these files does. */
internal fun NetworkTitles.save(folder: String, files: List<LibraryFile>) { put(folder, files); save(folder) }

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class ExploreTest {
    private fun names(path: String) = path.split('/').filter { it.isNotEmpty() }.map(::FileName)
    private fun List<Explored>.paths() = map { f -> f.path.joinToString("/") { it.text } }

    private fun explored(start: String, list: (List<FileName>) -> List<ServerEntry>) = ArrayList<Explored>().also { all -> explore(names(start), list) { all += it } }

    /** B915 */
    @Test fun `the folder and those inside it, however deep`() {
        val deep = (1..40).joinToString("/")
        val files = FakeFiles(mapOf("M/a.mkv" to ByteArray(3), "M/1/b.mp3" to ByteArray(1), "M/1/x.txt" to ByteArray(1), "M/$deep/d.mkv" to ByteArray(1), "Other/e.mkv" to ByteArray(1)))
        val found = explored("M") { files.list(it, Int.MAX_VALUE - 1) }
        assertEquals(listOf("M/a.mkv", "M/1/b.mp3", "M/$deep/d.mkv"), found.paths())
        assertEquals(3L, found[0].size)
    }

    /** B915 */
    @Test fun `however many files, a folder at a time`() {
        fun list(folder: List<FileName>) = if (folder.size == 1) (0..9).map { ServerEntry(FileName("$it"), true, null) } else (0 until 12_000).map { ServerEntry(FileName("$it.mkv"), false, 1) }
        var count = 0
        var most = 0
        explore(names("M"), ::list) { count += it.size; most = maxOf(most, it.size) }
        assertEquals(120_000 to 12_000, count to most)
    }

    /** B915 */
    @Test fun `a link back to a folder above isn't gone into again`() {
        // What the server gives of a path is what it gives without the links it goes through.
        fun server(tree: Map<String, List<ServerEntry>>, links: Map<String, String>): (List<FileName>) -> List<ServerEntry> = { path ->
            assertTrue("for ever", path.size < 50)
            var at = ""
            for (n in path.map { it.text }) at = "$at/$n".trimStart('/').let { links[it] ?: it }
            tree.getValue(at)
        }
        fun folder(name: String, changed: Long? = null) = ServerEntry(FileName(name), true, null, changed)
        fun file(name: String) = ServerEntry(FileName(name), false, 5)
        val tree = mapOf("M" to listOf(folder("A", 7), folder("B", 8)), "M/A" to listOf(folder("up", 9), folder("toB", 8), file("a.mkv")), "M/B" to listOf(folder("toA", 7), file("b.mkv")))
        val found = explored("M", server(tree, mapOf("M/A/up" to "M", "M/A/toB" to "M/B", "M/B/toA" to "M/A"))).paths()
        assertEquals(setOf("a.mkv", "b.mkv"), found.map { it.substringAfterLast('/') }.toSet())
        assertEquals("by a link to one beside it, once more", listOf("M/A/a.mkv", "M/A/toB/b.mkv", "M/B/b.mkv", "M/B/toA/a.mkv"), found)
        // With nothing to tell it by, it ends all the same.
        assertEquals(emptyList<String>(), explored("M", server(mapOf("M" to listOf(folder("up"))), mapOf("M/up" to "M"))).paths())
        // One of the same name inside another, neither with a date, isn't a link.
        assertEquals(listOf("M/M/M/x.mkv"), explored("M") { if (it.size < 3) listOf(folder("M")) else listOf(file("x.mkv")) }.paths())
    }

    /** B918 */
    @Test fun `a folder inside that can't be read is told and passed over, and a server that has gone ends it`() {
        var asked = 0
        fun list(reason: FailureReason, gone: Boolean = false): (List<FileName>) -> List<ServerEntry> = { folder ->
            if (folder.last().text == "Private") throw NetworkFailure(reason)
            if (folder.size == 1 && gone && asked++ > 0) throw NetworkFailure(FailureReason.UNREACHABLE)
            if (folder.size == 1) listOf(ServerEntry(FileName("Private"), true, null), ServerEntry(FileName("a.mkv"), false, 1)) else emptyList()
        }
        for (reason in FailureReason.entries) {
            assertEquals(listOf("M/a.mkv"), explored("M", list(reason)).paths())
            val unread = ArrayList<Pair<String, FailureReason>>()
            explore(names("M"), list(reason), { path, why -> unread += path.joinToString("/") { it.text } to why }) {}
            assertEquals("B934", listOf("M/Private" to reason), unread)
        }
        assertThrows(NetworkFailure::class.java) { explored("M", list(FailureReason.UNREACHABLE, gone = true)) }
        assertThrows(NetworkFailure::class.java) { explored("Private", list(FailureReason.DENIED)) }
    }

    /** B919 */
    @Test fun `it stops when it is interrupted`() {
        Thread.currentThread().interrupt()
        try { assertThrows(InterruptedException::class.java) { explored("M") { emptyList() } } } finally { Thread.interrupted() }
    }

    // F140's search

    private fun find(tmdb: FakeTmdb, n: Named, language: String = "es-ES") = TitleSearch(language, tmdb::ask).find(n)
    private fun film(title: String, year: Int?, id: Long? = null) = Named(MediaType.MOVIE, title, year, id)

    @Test fun `the first with the same title and about the same year`() {
        val tmdb = FakeTmdb(FakeTmdb.film(1, "Heat Wave", "1995-01-01"), FakeTmdb.film(2, "Héat!", "1986-01-01"), FakeTmdb.film(3, "Heat", "1996-02-01"), FakeTmdb.film(4, "Heat", "1995-02-01"))
        assertEquals(3L, find(tmdb, film("HEAT", 1995))?.id)
        assertEquals("search/movie?query=HEAT&year=1995&language=es-ES", tmdb.asked.single())
        assertEquals(2L, find(tmdb, film("heat", 1985))?.id)
        assertNull(find(tmdb, film("Heat", 1990)))
        assertNull(find(tmdb, film("Hea", 1995)))
    }

    @Test fun `a film without a year only when it is the only one`() {
        val tmdb = FakeTmdb(FakeTmdb.film(1, "Dune", "2021-09-15"), FakeTmdb.film(2, "Dune", "1984-12-14"), FakeTmdb.film(3, "Dune World", "2021-01-01"), FakeTmdb.film(4, "Origen", "2010-07-16", original = "Inception"))
        assertNull(find(tmdb, film("Dune", null)))
        assertEquals("two in the first language settle it", listOf("search/movie?query=Dune&language=es-ES"), tmdb.asked)
        assertEquals(3L, find(tmdb, film("dune world", null))?.id)
        assertEquals(4L, find(tmdb, film("Inception", null))?.id)
        assertNull(find(tmdb, film("Dun", null)))
        assertEquals(listOf("es-ES", "en-US"), tmdb.asked.takeLast(2).map { it.substringAfterLast('=') })
    }

    @Test fun `by the original title, and by the English one`() {
        val tmdb = FakeTmdb(FakeTmdb.film(129, "El viaje de Chihiro", "2001-07-20", original = "千と千尋の神隠し", english = "Spirited Away"))
        assertEquals("El viaje de Chihiro", find(tmdb, film("千と千尋の神隠し", 2001))?.title)
        assertEquals(1, tmdb.asked.size)
        // Shown in the app's language even so.
        assertEquals("El viaje de Chihiro", find(tmdb, film("Spirited Away", 2001))?.title)
        assertNull(find(FakeTmdb(), film("Spirited Away", 2001)))
    }

    @Test fun `a series, and an id`() {
        val tmdb = FakeTmdb(FakeTmdb.series(5, "Dark"), FakeTmdb.film(5, "Another", "2000-01-01"))
        assertEquals("Dark", find(tmdb, Named(MediaType.SERIES, "dark", season = 1, episode = 1))?.title)
        assertEquals("Dark", find(tmdb, Named(MediaType.SERIES, "x", id = 5, season = 1, episode = 1))?.title)
        assertEquals("Another", find(tmdb, film("", null, 5))?.title)
        assertNull(find(tmdb, film("", null, 6)))
    }

    /** What comes from outside is checked. */
    @Test fun `an answer that isn't as it should`() {
        fun of(o: JSONObject?) = TitleSearch("en-US") { o }.find(film("Heat", 1995))
        fun one(change: JSONObject.() -> Unit) = JSONObject().put("results", JSONArray(listOf(FakeTmdb.film(3, "Heat", "1995-01-01").apply(change))))
        assertEquals(3L, of(one { })?.id)
        assertNull(of(JSONObject()))
        assertNull(of(one { put("id", -1) }))
        assertNull(of(one { put("release_date", "soon") }))
        assertNull(of(one { put("release_date", JSONObject.NULL) }))
        assertNull(of(one { put("title", ""); put("original_title", "Heat") }))
        assertEquals(null to 0.0, of(one { put("vote_average", "many"); put("popularity", "a lot") })!!.let { it.rating to it.popularity })
        assertFalse(of(one { put("overview", "x".repeat(9_000)) })!!.overview.length > 4_000)
        assertTrue(of(one { put("poster_path", JSONObject.NULL) })!!.poster == null)
    }
}
