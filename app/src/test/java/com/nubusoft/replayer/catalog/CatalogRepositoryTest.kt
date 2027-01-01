// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

import com.nubusoft.replayer.nebula.CatalogDb
import com.nubusoft.replayer.nebula.NebulaError
import com.nubusoft.replayer.nebula.NebulaException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

/** Synthetic rows in the real catalog's column set (rb_titles, rb_movie_links, rb_episode_links). */
class CatalogRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var file: File
    private lateinit var repo: CatalogRepository
    private val recent = LocalDate.now().minusMonths(2).toString()

    private val linkCols = "id INTEGER PRIMARY KEY, title_id INTEGER, tmdb_id TEXT, url TEXT, fragment TEXT, file_size INTEGER, " +
        "filename TEXT, quality TEXT, raw_quality TEXT, hdr INTEGER, remux INTEGER, audio TEXT, info TEXT, mediainfo TEXT, " +
        "previous_url TEXT, created_at TEXT"

    @Before
    fun setUp() {
        file = File(tmp.root, "nebula.sqlite")
        CatalogDb.open(file).use { db ->
            db.exec(
                "CREATE TABLE rb_titles (id INTEGER PRIMARY KEY, media_type TEXT, tmdb_id TEXT, imdb_id TEXT, title TEXT, " +
                    "original_title TEXT, year INTEGER, release_date TEXT, category TEXT, genres TEXT, overview TEXT, poster TEXT, " +
                    "backdrop TEXT, rating REAL, popularity REAL, duration_sec INTEGER, collection TEXT, seasons TEXT, links INTEGER)",
            )
            db.exec("CREATE TABLE rb_movie_links ($linkCols)")
            db.exec("CREATE TABLE rb_episode_links ($linkCols, season INTEGER, episode INTEGER)")
            fun title(id: Int, type: String, name: String, orig: String, year: Int, date: String, cat: String, genres: String,
                      rating: Double, pop: Double, coll: String = "", seasons: String = "[]") = db.exec(
                "INSERT INTO rb_titles VALUES ($id, '$type', '${9000 + id}', 'tt$id', '$name', '$orig', $year, '$date', '$cat', " +
                    "'$genres', 'Overview $id', '/p$id.jpg', '/b$id.jpg', $rating, $pop, 7200, '$coll', '$seasons', 1)",
            )
            title(1, "movie", "Acción total", "Total Action", 2001, "2001-05-01", "Película", "Acción, Drama", 6.0, 100.0, "Total - Colección")
            title(2, "movie", "Acción total 2", "Total Action 2", 2004, "2004-05-01", "Película", "Acción", 8.0, 50.0, "Total - Colección")
            title(3, "movie", "Nuevo estreno", "Brand New", 2026, recent, "Anime", "Animación", 7.0, 80.0)
            title(4, "movie", "Sin ficheros", "No Files", 2020, "2020-01-01", "Película", "Drama", 9.9, 999.0)
            title(5, "series", "Serie larga", "Long Show", 2010, "2010-01-01", "Película", "Drama", 8.5, 70.0,
                seasons = """[{"name":"Temporada 1","number":1,"poster":"/s1.jpg","air_date":"2010-01-01","episode_count":10}]""")
            // Old shows: 6 has a new season, 7 only new specials (season 0), which don't count as a release.
            title(6, "series", "Serie renovada", "Renewed Show", 2005, "2005-01-01", "Película", "Drama", 7.0, 60.0,
                seasons = """[{"number":1,"air_date":"2005-01-01"},{"number":9,"air_date":"$recent"}]""")
            title(7, "series", "Solo especiales", "Specials Only", 2005, "2005-01-01", "Película", "Drama", 7.0, 50.0,
                seasons = """[{"number":0,"air_date":"$recent"},{"number":1,"air_date":"2005-01-01"}]""")
            for (t in 6..7) db.exec(
                "INSERT INTO rb_episode_links VALUES (${40 + t}, $t, '', 'nebula://x$t', '', 5, 'x', '1080p', '1080p', 0, 0, 'spa', " +
                    "'', '', '', '2026-01-01 10:00:00', 1, 1)",
            )
            fun movie(id: Int, title: Int, q: String, hdr: Int, remux: Int, audio: String, info: String, size: Long, at: String) = db.exec(
                "INSERT INTO rb_movie_links VALUES ($id, $title, '', 'nebula://m$id', '', $size, 'x', '$q', '$q', $hdr, $remux, " +
                    "'$audio', '$info', '{}', '', '$at')",
            )
            movie(10, 1, "1080p", 0, 0, "spa", "AC3", 1, "2026-12-01 10:00:00")
            movie(11, 1, "4K", 1, 1, "spa, eng", "EAC3 Atmos,EAC3", 2, "2026-12-02 10:00:00")
            movie(12, 2, "720p", 0, 0, "eng", "AAC", 3, "2026-12-14 10:00:00")
            movie(13, 3, "HD", 0, 0, "jpn", "", 4, "2026-12-10 10:00:00")
            for (ep in 1..2) db.exec(
                "INSERT INTO rb_episode_links VALUES (${20 + ep}, 5, '', 'nebula://e$ep', '', 5, 'x', '1080p', '1080p', 0, 0, 'spa', " +
                    "'DTSHD-MA', '', '', '2026-12-05 10:00:00', 1, $ep)",
            )
            db.exec("INSERT INTO rb_episode_links VALUES (30, 5, '', 'nebula://s2', '', 5, 'x', '720p', '720p', 0, 0, 'spa', '', '', '', '2026-12-05', 2, 1)")
            db.writeMeta(mapOf("titles_table" to "rb_titles", "movie_links_table" to "rb_movie_links", "episode_links_table" to "rb_episode_links"))
            db.rebuildSearch("rb_titles")
        }
        repo = CatalogRepository.open(file)!!
    }

    @After fun tearDown() = repo.close()

    private fun ids(cards: List<TitleCard>) = cards.map { it.titleId }

    @Test
    fun rowsListOnlyPlayableTitles() {
        assertEquals(listOf(1L, 3L, 2L), ids(repo.row(RowKind.POPULAR, MediaType.MOVIE)))
        assertEquals(listOf(2L, 3L, 1L), ids(repo.row(RowKind.TOP_RATED, MediaType.MOVIE)))
        assertEquals(listOf(3L), ids(repo.row(RowKind.NEW_RELEASES, MediaType.MOVIE)))
        assertEquals(listOf(2L, 3L, 1L), ids(repo.row(RowKind.RECENTLY_ADDED, MediaType.MOVIE)))
        assertEquals(listOf(5L, 6L, 7L), ids(repo.row(RowKind.POPULAR, MediaType.SERIES)))
    }

    @Test
    fun seriesReleasesAreRecentSeasons() {
        assertEquals(listOf(6L), ids(repo.row(RowKind.NEW_RELEASES, MediaType.SERIES)))
    }

    @Test
    fun cardsCarryTheBestQuality() {
        val c = repo.card(1)!!
        assertEquals(Quality.UHD, c.best)
        assertTrue(c.hasHdr)
        assertEquals(9001L, c.tmdbId)
        assertEquals(Quality.FHD, repo.card(5)!!.best)
        assertEquals(Quality.HD, repo.card(3)!!.best)
        assertEquals(1L, repo.card(MediaType.MOVIE, 9001)!!.titleId)
        assertNull("not playable", repo.card(MediaType.MOVIE, 9004))
        assertNull("wrong type", repo.card(MediaType.SERIES, 9001))
    }

    /** Films 901 to 903 in each of Origin's lists, kept from before: it doesn't answer. */
    private fun withOrigin(nebula: Boolean): CatalogRepository {
        val base = "https://127.0.0.1:1"
        val kept = File(tmp.root, "catalog.sqlite")
        val api = com.nubusoft.replayer.origin.Origin(base, "key")
        CatalogRepository(null, api, kept).close()
        CatalogDb.open(kept).use { db ->
            for (id in 901..903) {
                db.exec("""INSERT INTO titles VALUES ('movie', $id, '$base', '{"tmdbid":$id,"title":"Origin $id","year":2015}')""")
                for (list in listOf("popular", "new", "recent")) db.exec("INSERT INTO pages VALUES ('$base', '$list', 'movie', ${id - 901}, $id)")
            }
        }
        return CatalogRepository(if (nebula) NebulaReader.open(file) else null, api, kept)
    }

    /** B264 */
    @Test
    fun anOrderOriginHasNoListForShowsNebulasTitlesAlone() = withOrigin(nebula = true).use { both ->
        assertEquals(Sort.entries, both.sorts)
        for ((sort, order) in mapOf(Sort.TITLE to listOf(1L, 2L, 3L), Sort.RATING to listOf(2L, 3L, 1L), Sort.NEWEST to listOf(3L, 2L, 1L))) {
            // One at a time: what comes later never changes what came before.
            assertEquals("$sort", order, (0..3).flatMap { ids(both.browse(BrowseFilter(MediaType.MOVIE, sort = sort), it, 1)) })
        }
        val popular = both.browse(BrowseFilter(MediaType.MOVIE), 0, 10).map { it.tmdbId }
        assertTrue("$popular", popular.containsAll(listOf(901L, 902L, 903L, 9001L, 9002L, 9003L)))
    }

    /** F117: Origin's word counts for a title that Nebula has too, wherever its card is. */
    @Test
    fun aCardSaysTheBestOfEveryProvider() {
        withOrigin(nebula = true).close()
        CatalogDb.open(File(tmp.root, "catalog.sqlite")).use { db ->
            db.exec("""INSERT INTO titles VALUES ('movie', 9002, 'https://127.0.0.1:1', '{"tmdbid":9002,"title":"R","quality":"2160p","hdr":true}')""")
        }
        CatalogRepository(NebulaReader.open(file), com.nubusoft.replayer.origin.Origin("https://127.0.0.1:1", "key"), File(tmp.root, "catalog.sqlite")).use { both ->
            both.hasKey = { false }
            val cards = both.row(RowKind.POPULAR, MediaType.MOVIE) + both.browse(BrowseFilter(MediaType.MOVIE, sort = Sort.TITLE), 0, 9) + both.collection("Total - Colección") +
                both.search("accion total 2") + listOf(both.card(2)!!, both.corrected(both.card(2)!!.copy(best = Quality.HD, hasHdr = false)))
            val told = cards.filter { it.tmdbId == 9002L }
            assertEquals(6, told.size)
            assertTrue("$told", told.all { it.best == Quality.UHD && it.hasHdr })
            assertEquals("what Origin hasn't", Quality.HD, both.card(3)!!.best)
        }
        // Switched off, it says nothing.
        CatalogRepository(NebulaReader.open(file), null, File(tmp.root, "catalog.sqlite")).use { assertEquals(Quality.HD, it.card(2)!!.best) }
    }

    /** B352 */
    @Test
    fun aSearchPutsFirstWhatBeginsWithItAndThenThePopular() {
        withOrigin(nebula = true).close()
        val kept = File(tmp.root, "catalog.sqlite")
        CatalogDb.open(kept).use { db ->
            db.exec("""INSERT INTO metadata VALUES ('movie', 950, 'en-US', -1, '{"popularity":75.0,"original_title":"x"}'), ('movie', 951, 'en-US', -1, '{"popularity":900.0}')""")
        }
        fun release(id: Long, name: String, quality: String) = com.nubusoft.replayer.origin.Release("r$id$quality", name, MediaType.MOVIE, id, mapOf("resolution" to quality))
        val origin = object : com.nubusoft.replayer.origin.Origin("https://127.0.0.1:1", "key") {
            override fun search(query: String) = listOf(
                release(951, "El total", "720p"), release(953, "Total b", "720p"), release(952, "Tótal: a", "720p"), release(950, "Total nuevo", "720p"), release(950, "Total nuevo", "2160p"), release(9002, "Total 2", "720p"),
            )
        }
        CatalogRepository(NebulaReader.open(file), origin, kept).use { both ->
            // Nebula's begin with it in their original titles.
            val found = both.search("TOTAL")
            assertEquals(listOf(9001L, 950L, 9002L, 953L, 952L, 951L), found.map { it.tmdbId })
            assertEquals("the best of its releases", Quality.UHD, found[1].best)
            assertEquals(listOf(9001L, 950L), both.search("total", limit = 2).map { it.tmdbId })
        }
        // One that begins with it isn't left out for the more popular ones.
        repo.close()
        CatalogDb.open(file).use { db ->
            db.exec("UPDATE rb_titles SET original_title='Nada', title='Un total' WHERE id = 1")
            db.rebuildSearch("rb_titles")
        }
        repo = CatalogRepository.open(file)!!
        assertEquals(listOf(2L), ids(repo.search("total", limit = 1)))
        assertEquals(listOf(2L, 1L), ids(repo.search("total")))
    }

    /** F117, B352: the larger TMDB id is the newer title. 9003 has the lowest row of the two that tie, and ids compare as numbers. */
    @Test
    fun equalPopularitiesGoByTheLargerTmdbId() {
        repo.close()
        CatalogDb.open(file).use { db ->
            db.exec("UPDATE rb_titles SET popularity = 80, title = 'Total', tmdb_id = CASE id WHEN 1 THEN '10001' WHEN 2 THEN '9002' ELSE '9003' END, release_date = '$recent', rating = 7, genres = '' WHERE id IN (1, 2, 3)")
            db.rebuildSearch("rb_titles")
        }
        repo = CatalogRepository.open(file)!!
        val order = listOf(1L, 3L, 2L)
        for (kind in listOf(RowKind.POPULAR, RowKind.TOP_RATED, RowKind.NEW_RELEASES)) assertEquals("$kind", order, ids(repo.row(kind, MediaType.MOVIE)))
        for (sort in listOf(Sort.POPULAR, Sort.RATING, Sort.NEWEST)) assertEquals("$sort", order, ids(repo.browse(BrowseFilter(MediaType.MOVIE, sort = sort), 0, 9)))
        assertEquals(order, ids(repo.search("total")))
        CatalogDb.open(file).use { it.exec("DROP TABLE _nbx_titles_fts") }
        assertEquals("without its index", order, CatalogRepository.open(file)!!.use { ids(it.search("total")) })
    }

    /** B264: a page at a time, a joined list is the same as read at once, whatever the filter. */
    @Test
    fun aFilteredListOfTwoProvidersSkipsNothingAndNothingComesLate() {
        repo.close()
        CatalogDb.open(file).use { db ->
            db.exec("DROP TABLE ${CatalogDb.SOUNDS}") // Worked out again on opening.
            // 40 of Nebula's: one in two of 2015, one in three in 4K HDR with Atmos.
            for (i in 200..239) {
                val (quality, hdr, info) = if (i % 3 == 0) Triple("4K", 1, "EAC3 Atmos") else Triple("1080p", 0, "AC3")
                db.exec("INSERT INTO rb_titles VALUES ($i, 'movie', '${9000 + i}', '', 'N$i', 'N$i', ${if (i % 2 == 0) 2015 else 1999}, '2015-01-01', '', '${if (i % 4 == 0) "Terror" else ""}', '', '', '', 5.0, ${1000 - i}, 0, '', '[]', 1)")
                db.exec("INSERT INTO rb_movie_links VALUES ($i, $i, '', 'nebula://$i', '', 1, 'x', '$quality', '$quality', $hdr, 0, '', '$info', '{}', '', '2026-12-01 10:00:$i')")
            }
        }
        repo = CatalogRepository.open(file)!!
        withOrigin(nebula = true).close()
        CatalogDb.open(File(tmp.root, "catalog.sqlite")).use { db ->
            // 60 of Origin's, those that pass a filter far apart; one in five is Nebula's too, from its last to its first.
            for (pos in 3..62) {
                val id = if (pos % 5 == 0) 9239 - pos / 2 else 1000 + pos
                db.exec("""INSERT OR REPLACE INTO titles VALUES ('movie', $id, 'https://127.0.0.1:1', '{"tmdbid":$id,"title":"R$id","year":${if (pos % 7 == 0) 2015 else 1980},"quality":"${if (pos % 6 == 0) "2160p" else "720p"}","hdr":${pos % 8 == 0}}')""")
                for (list in listOf("popular", "recent")) db.exec("INSERT INTO pages VALUES ('https://127.0.0.1:1', '$list', 'movie', $pos, $id)")
            }
        }
        val filters = listOf(
            BrowseFilter(MediaType.MOVIE), BrowseFilter(MediaType.MOVIE, minYear = 2015, maxYear = 2015), BrowseFilter(MediaType.MOVIE, uhdOnly = true),
            BrowseFilter(MediaType.MOVIE, hdrOnly = true), BrowseFilter(MediaType.MOVIE, genre = "Terror"), BrowseFilter(MediaType.MOVIE, sound = SoundChoice.ANY_ATMOS),
        )
        CatalogRepository(NebulaReader.open(file), com.nubusoft.replayer.origin.Origin("https://127.0.0.1:1", "key"), File(tmp.root, "catalog.sqlite")).use { both ->
            both.hasKey = { false }
            for (f in filters) for (sort in listOf(Sort.POPULAR, Sort.RECENTLY_ADDED)) {
                val filter = f.copy(sort = sort)
                val whole = both.browse(filter, 0, 200).map { it.tmdbId }
                val pages = ArrayList<Long>()
                // As the grid does: a page that isn't full is the last one.
                while (true) { val page = both.browse(filter, pages.size, 5).map { it.tmdbId }; pages += page; if (page.size < 5) break }
                assertEquals("$filter", whole, pages)
                assertTrue("$filter: ${whole.size}", whole.size > 9 && whole.size == whole.toSet().size)
            }
        }
    }

    /** B264 */
    @Test
    fun originAloneOffersOnlyTheOrdersItHas() = withOrigin(nebula = false).use { origin ->
        assertEquals(listOf(Sort.POPULAR, Sort.RECENTLY_ADDED), origin.sorts)
        for (sort in origin.sorts) assertEquals(listOf(901L, 902L, 903L), origin.browse(BrowseFilter(MediaType.MOVIE, sort = sort), 0, 10).map { it.tmdbId })
    }

    @Test
    fun browseFiltersAndSorts() {
        assertEquals(listOf(1L, 2L), ids(repo.browse(BrowseFilter(MediaType.MOVIE, genre = "Acción"), 0, 10)))
        assertEquals(listOf(1L), ids(repo.browse(BrowseFilter(MediaType.MOVIE, genre = "Drama"), 0, 10)))
        assertEquals(listOf(1L), ids(repo.browse(BrowseFilter(MediaType.MOVIE, uhdOnly = true), 0, 10)))
        assertEquals(listOf(3L, 2L), ids(repo.browse(BrowseFilter(MediaType.MOVIE, minYear = 2002), 0, 10)))
        assertEquals(listOf(3L, 2L, 1L), ids(repo.browse(BrowseFilter(MediaType.MOVIE, sort = Sort.NEWEST), 0, 10)))
        assertEquals(listOf(3L), ids(repo.browse(BrowseFilter(MediaType.MOVIE, sort = Sort.NEWEST), 0, 1)))
        assertEquals(listOf(2L), ids(repo.browse(BrowseFilter(MediaType.MOVIE, sort = Sort.NEWEST), 1, 1)))
        assertTrue(repo.browse(BrowseFilter(MediaType.MOVIE, genre = "%"), 0, 10).isEmpty())
    }

    @Test
    fun rowsGoOnAPageAtATime() {
        repo.close()
        CatalogDb.open(file).use { db ->
            // The same popularity, rating and date: only a fixed order keeps the pages apart.
            for (i in 100..169) {
                db.exec("INSERT INTO rb_titles VALUES ($i, 'movie', '${9000 + i}', '', 'M$i', 'M$i', 2026, '$recent', 'Anime', '', '', '', '', 5.0, 10.0, 0, '', '[]', 1)")
                db.exec("INSERT INTO rb_movie_links VALUES ($i, $i, '', 'nebula://$i', '', 1, 'x', '4K', '4K', 0, 0, '', '', '{}', '', '2025-01-01')")
            }
        }
        repo = CatalogRepository.open(file)!!
        for (kind in RowKind.entries) {
            val pages = repo.row(kind, MediaType.MOVIE).toMutableList()
            while (true) pages += checkNotNull(repo.rowPage(kind, MediaType.MOVIE, pages.size)).ifEmpty { break }
            assertEquals("$kind", ids(repo.row(kind, MediaType.MOVIE, 1000)), ids(pages))
            assertEquals("$kind repeats none", pages.size, ids(pages).toSet().size)
            assertTrue("$kind", pages.size >= 70)
        }
        assertEquals(71, (0..60 step 30).flatMap { repo.category("Anime", offset = it) }.map { it.titleId }.toSet().size)
    }

    @Test
    fun soundsAreFilteredInBrowseAndSearch() {
        fun browse(sound: SoundChoice, type: MediaType = MediaType.MOVIE) = ids(repo.browse(BrowseFilter(type, sound = sound), 0, 10))
        assertEquals(listOf(1L), browse(SoundChoice.DDP_ATMOS))
        assertEquals(listOf(1L), browse(SoundChoice.ANY_ATMOS))
        assertEquals(emptyList<Long>(), browse(SoundChoice.TRUEHD_ATMOS))
        assertEquals(listOf(5L), browse(SoundChoice.DTS_HD, MediaType.SERIES))
        assertEquals(listOf(1L), ids(repo.search("accion", SearchFilter(sound = SoundChoice.ANY_ATMOS))))
        assertEquals(listOf(1L), ids(repo.browse(BrowseFilter(MediaType.MOVIE, genre = "Drama", uhdOnly = true, sound = SoundChoice.ANY_ATMOS), 0, 10)))
    }

    @Test
    fun genresCategoriesAndCollections() {
        assertEquals("Acción", repo.genres(MediaType.MOVIE).first())
        assertTrue("Drama" in repo.genres(MediaType.SERIES))
        assertEquals(listOf("Película", "Anime"), repo.categories())
        assertEquals(listOf(3L), ids(repo.category("Anime")))
        val coll = repo.collections(0, 10).single()
        assertEquals("Total", coll.displayName)
        assertEquals(2, coll.count)
        assertEquals("/p1.jpg", coll.posterPath)
        assertEquals(listOf(1L, 2L), ids(repo.collection(coll.name)))
    }

    @Test
    fun searchIgnoresAccentsAndMatchesPrefixes() {
        assertEquals(listOf(1L, 2L), ids(repo.search("accion")))
        assertEquals(listOf(2L), ids(repo.search("acc tot 2")))
        assertEquals(listOf(3L), ids(repo.search("brand")))
        assertTrue(repo.search("files").isEmpty())
        assertTrue(repo.search("\"*)(").isEmpty())
        assertTrue(repo.search("  ").isEmpty())
    }

    @Test
    fun detailAndSources() {
        val d = repo.detail(1)!!
        assertEquals("Total Action", d.originalTitle)
        assertEquals(listOf("Acción", "Drama"), d.genres)
        assertEquals(7200, d.durationSec)
        val s = repo.movieSources(1).associateBy { it.linkId }
        assertEquals(listOf("es", "en"), s.getValue(11).languages)
        assertEquals(listOf("DD+ Atmos", "DD+"), s.getValue(11).audioCodecs)
        assertTrue(s.getValue(11).atmos && s.getValue(11).remux && s.getValue(11).hdr)
        assertNull(repo.detail(99))
    }

    @Test
    fun seasonsMergeMetadataWithFiles() {
        val seasons = repo.detail(5)!!.seasons
        assertEquals(listOf(1, 2), seasons.map { it.number })
        assertEquals("Temporada 1", seasons[0].name)
        assertEquals(10, seasons[0].episodeCount)
        assertEquals(1, seasons[1].episodeCount)
        val eps = repo.episodes(5, 1)
        assertEquals(listOf(1, 2), eps.map { it.episode })
        assertEquals("nebula://e2", eps[1].sources.single().uri)
        assertEquals(listOf("DTS-HD MA"), eps[0].sources.single().audioCodecs)
    }

    @Test
    fun noCatalogYetIsNull() {
        assertNull(CatalogRepository.open(File(tmp.root, "missing.sqlite")))
    }

    @Test
    fun anUnknownFormatIsRefused() {
        CatalogDb.open(file).use { it.exec("ALTER TABLE rb_titles DROP COLUMN seasons") }
        try {
            CatalogRepository.open(file)
            fail("expected CORRUPT")
        } catch (e: NebulaException) {
            assertEquals(NebulaError.CORRUPT, e.error)
        }
    }

    @Test
    fun aSavedCardFindsItsTitleAfterASync() {
        CatalogDb.open(file).use { db ->
            db.exec("UPDATE rb_titles SET tmdb_id = '' WHERE id IN (2, 3)")
            db.exec("UPDATE rb_titles SET title = 'Acción total 2' WHERE id = 3")
        }
        CatalogRepository.open(file)!!.use { r ->
            val saved = r.card(2)!!
            assertEquals(0L, saved.tmdbId)
            assertEquals(2L, r.find(saved.copy(titleId = 0))?.titleId)
            assertEquals("the year tells them apart", 3L, r.find(saved.copy(titleId = 0, year = 2026))?.titleId)
            assertEquals("its row is another title's now", 2L, r.find(saved.copy(titleId = 1))?.titleId)
            assertEquals(null, r.find(saved.copy(titleId = 0, title = "Otra")))
            assertEquals(1L, r.find(r.card(1)!!.copy(titleId = 0))?.titleId)
        }
    }

    /** F180 */
    @Test
    fun whatTheCatalogLeavesEmptyComesFromTheReleasesName() {
        fun said(id: Long) = repo.movieSources(1).single { it.linkId == id }.run { listOf(quality, hdr, remux, audioCodecs, atmos) }
        fun put(sql: String) { repo.close(); CatalogDb.open(file).use { it.exec("UPDATE $sql") }; repo = CatalogRepository.open(file)!! }
        put("rb_movie_links SET quality = '', audio = '', info = '' WHERE id = 10")
        val nothing = listOf(Quality.UNKNOWN, false, false, emptyList<String>(), false)
        for (empty in listOf("NULL", "''", "'TMDB 1480720.mkv'", "'Sunny Dancer.mkv'")) {
            put("rb_movie_links SET raw_quality = $empty WHERE id = 10")
            assertEquals(empty, nothing, said(10))
        }
        put("rb_movie_links SET filename = 'seg-4k5431ldntccc-dd61.DTS.REMUX.mkv' WHERE id = 10")
        assertEquals("a scrambled name is never read", nothing, said(10))
        put("rb_movie_links SET raw_quality = 'A Fondo (2024) [AMZN WEB-DL 1080p AVC ES DD+ 5.1][HDO].mkv' WHERE id = 10")
        assertEquals(listOf(Quality.FHD, false, false, listOf("DD+"), false), said(10))
        val own = said(11)
        put("rb_movie_links SET raw_quality = 'Otra (2001) [720p DTS].mkv' WHERE id = 11")
        assertEquals("the catalog's own first", own, said(11))
        put("rb_episode_links SET raw_quality = '01x01 - Uno [tmdbid=87108] DV HDR10 [spa] [DTS] [6ch] (h265)', info = '' WHERE id = 21")
        val episode = repo.episodes(5, 1).first()
        assertEquals(listOf(1, 1, true, listOf("DTS")), episode.sources.single().run { listOf(season, this.episode, hdr, audioCodecs) })
    }

    @Test
    fun aFileIn3dIsNeverChosenByItself() {
        repo.close()
        CatalogDb.open(file).use { it.exec("UPDATE rb_movie_links SET raw_quality = '4K (3D)' WHERE id = 11") }
        repo = CatalogRepository.open(file)!!
        val files = repo.movieSources(1).associateBy { it.linkId }
        assertTrue(files.getValue(11).threeD && !files.getValue(11).plays(stereo2d = true))
        assertTrue(files.getValue(10).playable)
        assertEquals(10L, SourcePicker.best(files.values.toList(), PlaybackPrefs(), DeviceCaps(Quality.UHD, true))?.linkId)
    }
}
