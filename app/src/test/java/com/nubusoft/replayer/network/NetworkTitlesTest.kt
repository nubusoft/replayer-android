// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.BrowseFilter
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.NebulaReader
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.RowKind
import com.nubusoft.replayer.catalog.SearchFilter
import com.nubusoft.replayer.catalog.Sort
import com.nubusoft.replayer.catalog.SoundChoice
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.player.FileFacts
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.player.PlayRequest
import com.nubusoft.replayer.origin.Origin
import com.nubusoft.replayer.ui.nextEpisode
import com.nubusoft.replayer.ui.smallCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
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
import java.time.LocalDate

/** Folders in the catalog: exploring them, what is kept, and its titles among the other providers'. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class NetworkTitlesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val recent = LocalDate.now().minusMonths(2).toString()
    private val tmdb = FakeTmdb(
        FakeTmdb.film(438631, "Dune", "2021-09-15", popularity = 90.0, rating = 7.8), FakeTmdb.film(949, "Heat", "1995-12-15", popularity = 50.0, rating = 8.5),
        FakeTmdb.film(7, "Ámbar nuevo", recent, popularity = 10.0), FakeTmdb.series(70523, "Dark", popularity = 60.0),
    )
    private var server = FakeFiles(mapOf(
        "M/Dune (2021)/Dune.2021.2160p.HDR.TrueHD.Atmos.REMUX.mkv" to ByteArray(9), "M/Dune (2021)/Dune.2021.1080p.mkv" to ByteArray(5), "M/Dune (2021)/Trailers/Dune (2021).mkv" to ByteArray(1),
        "M/Heat (1995).mkv" to ByteArray(3), "M/Ambar_Nuevo_${recent.take(4)}.mkv" to ByteArray(3), "M/holidays.mkv" to ByteArray(3), "M/Nobody knows (1999).mkv" to ByteArray(3), "M/song.mp3" to ByteArray(3),
        "S/Dark/Season 1/S01E01.mkv" to ByteArray(1), "S/Dark/Season 1/S01E02.mkv" to ByteArray(1), "S/Dark/Season 2/Dark 2x01.mkv" to ByteArray(1),
    ))
    private var now = 1_000_000L
    private var on = true
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private lateinit var titles: NetworkTitles
    private lateinit var prefs: UserPrefs
    private lateinit var explorer: NetworkExplorer
    private var changes = 0
    private val headers = ArrayList<String>()
    private val films = LibraryFolder(NetworkAddress.parse("net:a/M")!!, id = "films")
    private val series = LibraryFolder(NetworkAddress.parse("net:a/S")!!, id = "series")

    @Before fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Playback.secrets = Secrets(context.getSharedPreferences("titles", Context.MODE_PRIVATE))
        Playback.device = com.nubusoft.replayer.player.DeviceAnswers(context)
        FileFactsStore.init(context)
        prefs = UserPrefs(context.getSharedPreferences("titles-prefs", Context.MODE_PRIVATE))
        titles = NetworkTitles(File(tmp.root, "network.sqlite"), { on }) { now }
        prefs.networkLibrary = listOf(films, series)
        explorer = NetworkExplorer(
            scope, prefs, titles, { listOf(NetworkServer(Protocol.WEBDAV, "nas.test", id = "a", name = "NAS")) }, { TitleSearch("es-ES", tmdb::ask) },
            { uri, _ -> headers += uri; FileFacts(Quality.HD, null, emptyList(), emptyList(), emptyList(), true, emptyList(), false) }, { changes++ }, Connections { _, _ -> server },
        )
    }
    @After fun close() { scope.cancel(); titles.close() }

    private fun until(what: () -> Boolean) { repeat(500) { if (what()) return; Thread.sleep(10) }; assertTrue(what()) }
    private fun explored() { explorer.start(null); until { explorer.seen.isEmpty() && titles.result("films")?.pending == false && titles.result("series")?.pending == false } }
    private fun again(folder: LibraryFolder) { explorer.explore(folder); until { explorer.seen.isEmpty() } }
    private fun repo(nebula: File? = null) = CatalogRepository(nebula?.let { NebulaReader.open(it) }, null, File(tmp.root, "catalog.sqlite"), titles)

    /** B909 */
    @Test fun `a file played as a file is looked up once, for its card alone`() {
        server = FakeFiles(mapOf(
            "Dune.2021.mkv" to ByteArray(1), "Dark/Season 1/Dark S01E02.mkv" to ByteArray(1), "Nobody knows (1999).mkv" to ByteArray(1), "Heat (1995).mp3" to ByteArray(1),
            // Its folder's id is a series', which only the files around say.
            "Dark {tmdb-949}/Bonus.mkv" to ByteArray(1), "Dark {tmdb-949}/More/S01E01.mkv" to ByteArray(1), "Heat {tmdb-949}/film.mkv" to ByteArray(1),
        ))
        fun play(path: String) { explorer.played("net:a/$path"); Thread.sleep(300) }
        play("Dune.2021.mkv"); play("Dark/Season 1/Dark S01E02.mkv"); play("Heat {tmdb-949}/film.mkv")
        until { titles.played().size == 3 }
        assertEquals("Dune" to "/p438631.jpg", titles.played()["net:a/Dune.2021.mkv"]!!.card.let { it.title to it.posterPath })
        assertEquals(Triple("Dark", 1, 2), titles.played()["net:a/Dark/Season 1/Dark S01E02.mkv"]!!.let { Triple(it.card.title, it.season, it.episode) })
        assertEquals("Heat", titles.played()["net:a/Heat {tmdb-949}/film.mkv"]!!.card.title)
        val asked = tmdb.asked.size
        play("Dune.2021.mkv")
        assertEquals("not again", asked, tmdb.asked.size)
        for (other in listOf("Nobody knows (1999).mkv", "Heat (1995).mp3", "Dark {tmdb-949}/Bonus.mkv")) play(other)
        val once = tmdb.asked.size
        play("Nobody knows (1999).mkv")
        assertEquals("what found nothing is kept too", once, tmdb.asked.size)
        assertEquals(3, titles.played().size)
        // It is in no list.
        assertNull(titles.of("net:a/Dune.2021.mkv"))
        assertFalse(titles.shows)
    }

    /** B909, B910 */
    @Test fun `without an answer it is asked the next time, and a server that goes takes them`() {
        tmdb.down = true
        explorer.played("net:a/Dune.2021.mkv")
        until { tmdb.asked.isNotEmpty() }
        Thread.sleep(200)
        assertTrue(titles.played().isEmpty())
        tmdb.down = false
        explorer.played("net:a/Dune.2021.mkv")
        until { titles.played().size == 1 }
        titles.keepPlayed(listOf("a"))
        assertEquals(1, titles.played().size)
        titles.keepPlayed(listOf("b"))
        assertTrue(titles.played().isEmpty())
    }

    /** B915, F142 */
    @Test fun `what is recognised becomes titles, and the rest is told`() {
        explored()
        assertEquals(listOf(3, 2), titles.result("films")!!.let { listOf(it.titles, it.left) })
        assertEquals(listOf("net:a/M/Nobody knows (1999).mkv", "net:a/M/holidays.mkv"), titles.leftOut("films").sorted())
        assertEquals(1 to 0, titles.result("series")!!.let { it.titles to it.left })
        assertEquals("Dark" to (2 to 1), titles.of("net:a/S/Dark/Season 2/Dark 2x01.mkv")!!.let { it.card.title to (it.season to it.episode) })
        assertNull(titles.of("net:a/M/Dune (2021)/Trailers/Dune (2021).mkv"))
        assertEquals(setOf("net:a/S/Dark/Season 1/S01E01.mkv", "net:a/S/Dark/Season 1/S01E02.mkv"), titles.inFolder("a", listOf("S", "Dark", "Season 1").map(::FileName)).keys)
        assertTrue(titles.inFolder("a", emptyList()).isEmpty())
        // A series once, whatever its episodes.
        assertEquals(1, tmdb.asked.count { "tv" in it })
        assertEquals(2, changes)
        assertTrue(headers.isEmpty())
    }

    /** B918, F140, F142 */
    @Test fun `exploring again asks only about new names, and what is gone goes`() {
        explored()
        tmdb.asked.clear()
        server = FakeFiles(mapOf("M/Heat (1995).mkv" to ByteArray(3), "M/Nobody knows (1999).mkv" to ByteArray(3), "M/DUNE 2021.mkv" to ByteArray(3)))
        explorer = NetworkExplorer(scope, prefs, titles, { listOf(NetworkServer(Protocol.WEBDAV, "nas.test", id = "a")) }, { TitleSearch("es-ES", tmdb::ask) }, { _, _ -> null }, { changes++ }, Connections { _, _ -> server })
        explorer.start(null)
        now += 1000
        again(films)
        // Neither what was found nor what wasn't, also under another file's name.
        assertEquals(emptyList<String>(), tmdb.asked)
        assertEquals(listOf(2, 1), titles.result("films")!!.let { listOf(it.titles, it.left) })
        assertEquals(listOf("Dune", "Heat"), titles.row(RowKind.RECENTLY_ADDED, MediaType.MOVIE, 9).map { it.title })
        now += NetworkTitles.ANSWER_MS
        again(films)
        assertTrue(tmdb.asked.isNotEmpty() && tmdb.asked.all { "Nobody" in it })
    }

    /** F140 */
    @Test fun `a file taken for a film is left out once its folder is a series'`() {
        fun explorer(vararg names: String) = NetworkExplorer(scope, prefs, titles, { listOf(NetworkServer(Protocol.WEBDAV, "nas.test", id = "a")) }, { TitleSearch("es-ES", tmdb::ask) }, { _, _ -> null }, { }, Connections { _, _ -> FakeFiles(names.associateWith { ByteArray(1) }) })
        prefs.networkLibrary = listOf(films)
        for ((files, titlesThere) in listOf(arrayOf("M/x {tmdb-949}/Making.mkv") to listOf("Heat"), arrayOf("M/x {tmdb-949}/Making.mkv", "M/x {tmdb-949}/S01E01.mkv") to emptyList())) {
            explorer = explorer(*files)
            explorer.start(null)
            again(films)
            assertEquals(titlesThere, titles.row(RowKind.POPULAR, MediaType.MOVIE, 9).map { it.title })
        }
    }

    /** B918 */
    @Test fun `a server that doesn't answer leaves things as they were`() {
        explored()
        server.failures += NetworkFailure(FailureReason.SIGNIN)
        again(films)
        assertEquals(FailureReason.SIGNIN to 3, titles.result("films")!!.let { it.failure to it.titles })
        assertEquals(3, titles.row(RowKind.POPULAR, MediaType.MOVIE, 9).size)
        tmdb.down = true
        server = server.also { titles.save("films", emptyList()) }
        now += NetworkTitles.ANSWER_MS
        again(films)
        assertEquals(FailureReason.OTHER, titles.result("films")!!.failure)
    }

    /** B915, B934 */
    @Test fun `folders that can't be read are counted, and keep what they had unless they are gone`() {
        explored()
        val all = server
        var why = FailureReason.TOO_LARGE
        var failing = true
        val some = object : ServerFiles by all {
            override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer) =
                if (failing && folder.lastOrNull()?.text in setOf("Trailers", "Season 2")) throw NetworkFailure(why) else all.list(folder, most, wait)
            override fun close() {}
        }
        explorer = NetworkExplorer(scope, prefs, titles, { listOf(NetworkServer(Protocol.WEBDAV, "nas.test", id = "a")) }, { TitleSearch("es-ES", tmdb::ask) }, { _, _ -> null }, { changes++ }, Connections { _, _ -> some })
        explored()
        for (reason in listOf(FailureReason.TOO_LARGE, FailureReason.UNREACHABLE, FailureReason.DENIED, FailureReason.OTHER)) {
            why = reason
            explorer.start(null)
            again(films); again(series)
            for ((folder, n) in listOf("films" to 3, "series" to 1)) assertEquals("$folder $reason", listOf(n, 1, null), titles.result(folder)!!.let { listOf(it.titles, it.unread, it.failure) })
            assertEquals(listOf("net:a/S/Dark/Season 2"), titles.unread("series"))
            assertEquals("$reason", 2, titles.of("net:a/S/Dark/Season 2/Dark 2x01.mkv")?.season)
        }
        why = FailureReason.PATH
        again(series)
        assertNull("gone", titles.of("net:a/S/Dark/Season 2/Dark 2x01.mkv"))
        assertEquals(1 to 1, titles.result("series")!!.let { it.titles to it.unread })
        failing = false
        again(series)
        assertEquals(2 to 0, titles.of("net:a/S/Dark/Season 2/Dark 2x01.mkv")?.season to titles.result("series")!!.unread)
    }

    /** B919 */
    @Test fun `leaving stops it, and it starts over`() {
        explorer.stop()
        explorer.explore(films)
        until { titles.result("films")?.pending == true }
        assertTrue(explorer.seen.isEmpty() && server.asked.isEmpty())
        explored()
        assertEquals(3, titles.result("films")!!.titles)
    }

    /** B915 */
    @Test fun `the user stops it, and what the folder had stays`() {
        explored()
        val inside = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        val slow = object : ServerFiles by FakeFiles(mapOf("M/Heat (1995).mkv" to ByteArray(3))) {
            override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer): List<ServerEntry> { inside.countDown(); go.await(); return emptyList() }
        }
        explorer = NetworkExplorer(scope, prefs, titles, { listOf(NetworkServer(Protocol.WEBDAV, "nas.test", id = "a")) }, { TitleSearch("es-ES", tmdb::ask) }, { _, _ -> null }, { changes++ }, Connections { _, _ -> slow })
        explorer.start(null)
        explorer.explore(films)
        assertTrue(inside.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(true, titles.result("films")!!.pending)
        explorer.cancel(films)
        assertTrue(explorer.seen.isEmpty())
        until { titles.result("films")?.pending == false }
        assertEquals(3 to null, titles.result("films")!!.let { it.titles to it.failure })
        assertEquals(3, titles.row(RowKind.POPULAR, MediaType.MOVIE, 9).size)
        // It isn't one left half done.
        explorer.start(null)
        assertTrue(explorer.seen.isEmpty())
        go.countDown()
        again(films)
        assertEquals("and can be asked for again", 0, titles.result("films")!!.titles)
    }

    /** B915: more than a page of them. */
    @Test fun `thousands of files, and the ones left out by pages`() {
        server = FakeFiles((1..1_234).associate { "M/%04d/clip %04d.mkv".format(it % 7, it) to ByteArray(1) } + ("M/Heat (1995).mkv" to ByteArray(1)))
        explorer.start(null)
        until { explorer.seen.isEmpty() && titles.result("films")?.pending == false }
        assertEquals(1 to 1_234, titles.result("films")!!.let { it.titles to it.left })
        val pages = generateSequence(titles.leftOut("films")) { titles.leftOut("films", it.last()) }.takeWhile { it.isNotEmpty() }.toList()
        assertEquals(listOf(500, 500, 234), pages.map { it.size })
        assertEquals(1_234, pages.flatten().toSet().size)
    }

    /** B918, B443 */
    @Test fun `with the catalog's update only those set to it`() {
        explored()
        server.asked.clear()
        prefs.networkLibrary = listOf(films, series.copy(auto = true))
        explorer.catalogUpdated()
        until { explorer.seen.isEmpty() && server.asked.isNotEmpty() }
        assertTrue(server.asked.toString(), server.asked.all { it.startsWith("list S") })
        // Without Nebula, once it is due.
        server.asked.clear()
        explorer.start { false }
        assertTrue(server.asked.isEmpty())
        explorer.start { true }
        until { server.asked.isNotEmpty() && explorer.seen.isEmpty() }
        assertTrue(server.asked.all { it.startsWith("list S") })
    }

    /** F141, B934 */
    @Test fun `each new file's header is read when it is asked for`() {
        prefs.networkLibrary = listOf(films.copy(headers = true), series)
        explorer.start(null)
        until { explorer.seen.isEmpty() && headers.size == 4 }
        assertEquals("the header over the name", listOf(Quality.HD, false), titles.card(MediaType.MOVIE, 438631)!!.let { listOf(it.best, it.hasHdr) })
        assertTrue(headers.none { "holidays" in it })
    }

    /** F121 */
    @Test fun `a header read anywhere corrects the title's card`() {
        explored()
        repo().use { repo ->
            fun heat() = titles.card(MediaType.MOVIE, 949)!!
            val before = heat().copy(best = Quality.FHD)
            assertEquals("nothing read", before, repo.corrected(before))
            val uri = "net:a/M/Heat (1995).mkv"
            val facts = FileFacts(Quality.SD, "HDR10", listOf("TrueHD 7.1"), emptyList(), emptyList(), true, emptyList(), false)
            FileFactsStore.onRead = titles::correct
            try { FileFactsStore.put(uri, facts) } finally { FileFactsStore.onRead = { _, _ -> } }
            assertEquals(listOf(Quality.SD, true), repo.corrected(before).let { listOf(it.best, it.hasHdr) })
            assertEquals(listOf(Quality.SD, true), heat().let { listOf(it.best, it.hasHdr) })
            fun sound(s: SoundChoice) = repo.browse(BrowseFilter(MediaType.MOVIE, sound = s), 0, 9).map { it.title }
            assertEquals("by its header, and by its name", listOf("Heat") to listOf("Dune"), sound(SoundChoice.TRUEHD) - "Dune" to sound(SoundChoice.TRUEHD_ATMOS))
            assertEquals(listOf("Heat"), repo.search("heat", SearchFilter(sound = SoundChoice.TRUEHD)).map { it.title })
        }
    }

    /** F120, F141 */
    @Test fun `one connection serves all the headers, and a replaced file's is read again`() {
        prefs.networkLibrary = listOf(films.copy(headers = true))
        val inside = mapOf("M/Heat (1995).mkv" to ByteArray(3), "M/DUNE 2021.mkv" to ByteArray(3))
        var opened = 0
        val read = ArrayList<String>()
        fun again(changed: Map<String, Long>): List<String> {
            read.clear()
            server = FakeFiles(inside, changed = changed)
            opened = 0
            val done = changes
            explorer = NetworkExplorer(scope, prefs, titles, { listOf(NetworkServer(Protocol.WEBDAV, "nas.test", id = "a")) }, { TitleSearch("es-ES", tmdb::ask) }, { uri, link ->
                link.network!!.open(0, null).use { it.read(ByteArray(3), 0, 3) }
                read += uri
                FileFacts(Quality.HD, null, emptyList(), emptyList(), emptyList(), true, emptyList(), false).also { FileFactsStore.put(uri, it) }
            }, { changes++ }, Connections { _, _ -> opened++; server })
            explorer.start(null)
            explorer.explore(prefs.networkLibrary.single())
            until { changes > done && explorer.seen.isEmpty() }
            return read.sorted()
        }
        val both = listOf("net:a/M/DUNE 2021.mkv", "net:a/M/Heat (1995).mkv")
        val dates = mapOf("M/Heat (1995).mkv" to 100L, "M/DUNE 2021.mkv" to 200L)
        assertEquals(both to 1, again(dates) to opened)
        assertEquals("the folder, once", listOf("list M/"), server.asked.filter { it.startsWith("list") })
        assertEquals(emptyList<String>(), again(dates))
        assertEquals(both.take(1), again(dates + ("M/DUNE 2021.mkv" to 201L)))
    }

    /** F142 */
    @Test fun `what was kept before the date of change is still there`() {
        val old = File(tmp.root, "old.sqlite")
        androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(old.path).use { db ->
            for (sql in listOf(
                "CREATE TABLE files(folder TEXT, uri TEXT, size INTEGER, kind TEXT, tmdb INTEGER, season INTEGER, episode INTEGER, added INTEGER, quality INTEGER, hdr INTEGER, PRIMARY KEY(folder,uri))",
                "INSERT INTO files VALUES('f','net:a/x DTS-X.mkv',1,NULL,NULL,NULL,NULL,1,0,0)",
            )) db.prepare(sql).use { it.step() }
        }
        repeat(2) { NetworkTitles(old).use { assertEquals(listOf("net:a/x DTS-X.mkv"), it.leftOut("f")) } }
        NetworkTitles(old).use { t ->
            t.save("f", listOf(LibraryFile("net:a/y.mkv", 1, null, null, null, NamedFacts(Quality.UNKNOWN, false, false, emptyList(), false), 7)))
            assertEquals(listOf("net:a/y.mkv"), t.leftOut("f"))
        }
    }

    /** B934 */
    @Test fun `a folder that leaves takes its titles`() {
        explored()
        explorer.remove(films)
        until { titles.result("films") == null }
        assertEquals(listOf("series"), prefs.networkLibrary.map { it.id })
        assertTrue(titles.row(RowKind.POPULAR, MediaType.MOVIE, 9).isEmpty())
        prefs.forgetServer("a")
        explorer.dropped()
        until { !titles.shows }
    }

    /** F117, B352 */
    @Test fun `equal popularities go by the larger TMDB id`() {
        titles.save("f", listOf(5L, 12L, 7L).mapIndexed { i, id -> LibraryFile("net:a/$i.mkv", 1, FoundTitle(MediaType.MOVIE, id, "Duna", "x", null, null, null, null, 3.0, ""), null, null, null) })
        val order = listOf(12L, 7L, 5L)
        assertEquals(order, titles.row(RowKind.POPULAR, MediaType.MOVIE, 9).map { it.tmdbId })
        repo().use { repo -> assertEquals(order, repo.search("duna").map { it.tmdbId }) }
    }

    /** B352 */
    @Test fun `a search puts first what begins with it, whatever its popularity`() {
        titles.save("f", listOf(
            FoundTitle(MediaType.MOVIE, 5, "La duna", "x", null, null, null, null, 90.0, ""), FoundTitle(MediaType.MOVIE, 4, "Otra", "Duna y más", null, null, null, null, 1.0, ""),
            FoundTitle(MediaType.MOVIE, 3, "Dúna", "x", null, null, null, null, 1.0, ""), FoundTitle(MediaType.SERIES, 6, "Dunas", "x", null, null, null, null, 2.0, ""),
        ).mapIndexed { i, t -> LibraryFile("net:a/$i.mkv", 1, t, null, null, null) })
        repo().use { repo ->
            assertEquals(listOf(6L, 4L, 3L, 5L), repo.search("duna").map { it.tmdbId })
            assertEquals(listOf(6L, 4L), repo.search("duna", limit = 2).map { it.tmdbId })
        }
    }

    /** B916, B209, B264 */
    @Test fun `alone it is a whole catalog`() {
        explored()
        repo().use { repo ->
            assertTrue(repo.hasNetwork)
            fun row(kind: RowKind, type: MediaType = MediaType.MOVIE) = repo.row(kind, type).map { it.title }
            assertEquals(listOf("Dune", "Heat", "Ámbar nuevo"), row(RowKind.POPULAR))
            assertEquals(listOf("Ámbar nuevo"), row(RowKind.NEW_RELEASES))
            assertEquals(listOf("Heat", "Dune"), row(RowKind.TOP_RATED))
            assertEquals(listOf("Dark"), row(RowKind.RECENTLY_ADDED, MediaType.SERIES))
            assertEquals(Sort.entries, repo.sorts)
            fun browse(f: BrowseFilter) = repo.browse(f, 0, 9).map { it.title }
            assertEquals(listOf("Dune", "Heat", "Ámbar nuevo"), browse(BrowseFilter(MediaType.MOVIE, sort = Sort.TITLE)))
            assertEquals(listOf("Ámbar nuevo", "Dune", "Heat"), browse(BrowseFilter(MediaType.MOVIE, sort = Sort.NEWEST)))
            assertEquals(listOf("Dune"), browse(BrowseFilter(MediaType.MOVIE, uhdOnly = true, hdrOnly = true)))
            assertEquals(listOf("Heat"), browse(BrowseFilter(MediaType.MOVIE, maxYear = 2000)))
            assertEquals(listOf("Ámbar nuevo"), repo.search("nue ambar").map { it.title })
            assertEquals(listOf("Dark"), repo.search("DAR").map { it.title })
            assertTrue(repo.search("ark").isEmpty())

            val dune = repo.find(repo.search("dune").single().copy(titleId = 0))!!
            assertEquals(listOf(Quality.UHD, true, 438631L), listOf(dune.best, dune.hasHdr, dune.tmdbId))
            val detail = repo.detail(dune.titleId)!!
            assertEquals(listOf("About Dune", "2021-09-15", false), listOf(detail.overview, detail.releaseDate, detail.filesFailed))
            val files = repo.movieSources(dune.titleId).associateBy { it.quality }
            assertEquals(setOf(Quality.UHD, Quality.FHD), files.keys)
            files.getValue(Quality.UHD).run { assertEquals(listOf(true, true, true, listOf("TrueHD Atmos"), 9L), listOf(hdr, remux, atmos, audioCodecs, sizeBytes)) }

            val dark = repo.search("dark").single()
            assertEquals(listOf(1 to 2, 2 to 1), repo.detail(dark.titleId)!!.seasons.map { it.number to it.episodeCount })
            assertEquals(listOf(1, 2), repo.episodes(dark.titleId, 1).map { it.episode })
        }
        on = false
        assertFalse(titles.shows)
        repo().use { assertTrue(it.row(RowKind.POPULAR, MediaType.MOVIE).isEmpty() && it.search("dune").isEmpty()) }
        assertEquals("the same file from the Network tab", "Heat", titles.of("net:a/M/Heat (1995).mkv")!!.card.title)
    }

    /** B917 */
    @Test fun `an episode of a server has a next one`() {
        explored()
        repo().use { repo ->
            val dark = repo.search("dark").single()
            val next = nextEpisode(repo, PlayRequest(dark, "net:a/S/Dark/Season 1/S01E02.mkv", 1, 2), com.nubusoft.replayer.catalog.PlaybackPrefs())
            assertEquals(listOf("net:a/S/Dark/Season 2/Dark 2x01.mkv", "s:70523:2:1"), next!!.let { listOf(it.uri, it.key) })
        }
    }

    /** B264, B917, F118 */
    @Test fun `genres and sagas of the servers' titles and of Origin's are TMDB's`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        fun JSONObject.told(saga: String?, vararg genres: String) = put("genres", JSONArray(genres.map { JSONObject().put("name", it) })).putOpt("belongs_to_collection", saga?.let { JSONObject().put("name", it) })
        val said = FakeTmdb(
            FakeTmdb.film(438631, "Dune", "2021-09-15", popularity = 90.0).told("Dune - Colección", "Aventura"), FakeTmdb.film(949, "Heat", "1995-12-15").told(null, "Crimen"),
            FakeTmdb.film(693134, "Dune 2", "2024-02-27").told("Dune - Colección", "Aventura", "Drama"), FakeTmdb.series(70523, "Dark").told(null, "Misterio"),
        )
        explored()
        val api = object : Origin("https://127.0.0.1:1", "key") {
            override fun page(list: String, type: MediaType, offset: Int, limit: Int) =
                if (type == MediaType.MOVIE && offset == 0) listOf(JSONObject("{\"tmdbid\": 693134, \"title\": \"Dune 2\", \"year\": 2024}")) else emptyList()
        }
        CatalogRepository(null, api, File(tmp.root, "catalog.sqlite"), titles).use { repo ->
            repo.askTmdb = { path, _ -> said.ask(path) }
            fun genre(g: String, sort: Sort = Sort.POPULAR) = repo.browse(BrowseFilter(MediaType.MOVIE, genre = g, sort = sort), 0, 9).map { it.title }
            repo.refreshRow(RowKind.POPULAR, MediaType.MOVIE)
            repo.learn()
            assertEquals("without a key it isn't asked", emptyList<String>(), said.asked)
            assertEquals(emptyList<String>(), repo.genres(MediaType.MOVIE) + genre("Aventura"))

            Playback.secrets.setTmdbKey("0123456789abcdef0123456789abcdef")
            said.down = true
            repo.learn()
            assertEquals("it doesn't answer", listOf(1, 0), listOf(said.asked.size, repo.learned.intValue))
            said.down = false
            repo.learn()
            // Of the five, one that it doesn't know.
            assertEquals(6, said.asked.size)
            repo.learn()
            assertEquals("each once", listOf(6, 1), listOf(said.asked.size, repo.learned.intValue))
            assertEquals(setOf("Aventura", "Crimen", "Drama"), repo.genres(MediaType.MOVIE).toSet())
            assertEquals("the most common first", "Aventura", repo.genres(MediaType.MOVIE).first())
            assertEquals(listOf("Misterio"), repo.genres(MediaType.SERIES))
            assertTrue(repo.allGenres().containsAll(listOf("Misterio", "Crimen")))
            assertEquals(setOf("Dune", "Dune 2"), genre("Aventura").toSet())
            assertEquals("an order that Origin hasn't", listOf("Dune"), genre("Aventura", Sort.TITLE))
            assertEquals(listOf("Dune 2"), genre("Drama"))
            assertEquals(listOf("Heat"), repo.search("heat", SearchFilter(genre = "Crimen")).map { it.title })
            assertEquals(emptyList<String>(), repo.search("heat", SearchFilter(genre = "Drama")).map { it.title })
            assertEquals(listOf("Dune - Colección" to 2), repo.collections(0, 9).map { it.name to it.count })
            assertEquals(listOf("Dune", "Dune 2"), repo.collection("Dune - Colección").map { it.title })
            assertEquals("Dune - Colección", repo.detail(repo.card(MediaType.MOVIE, 438631)!!.titleId)!!.collection)
            Playback.secrets.setTmdbKey(null)
            assertEquals(emptyList<Any>(), repo.collections(0, 9) + repo.genres(MediaType.MOVIE))
        }
    }

    /** B252, B917 */
    @Test fun `a genre is the same one whoever says it, in another language too`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val before = Playback.language
        Playback.language = { "en" }
        val asked = ArrayList<String>()
        fun genres(vararg all: Pair<Int, String>) = JSONObject().put("genres", JSONArray(all.map { (id, name) -> JSONObject().put("id", id).put("name", name) }))
        explored()
        val nebula = smallCatalog(File(tmp.root, "nebula.sqlite"), 3)
        com.nubusoft.replayer.nebula.CatalogDb.open(nebula).use { it.exec("UPDATE rb_titles SET genres = 'Ciencia ficción, Acción'") }
        try {
            Playback.secrets.setTmdbKey("0123456789abcdef0123456789abcdef")
            repo(nebula).use { repo ->
                repo.askTmdb = { path, _ ->
                    asked += path
                    when {
                        path.startsWith("genre/movie") -> genres(878 to "Ciencia ficción", 28 to "Acción", 80 to "Crimen")
                        path.startsWith("genre/tv") -> genres(10765 to "Sci-Fi & Fantasy")
                        path.startsWith("movie/438631") -> genres(878 to "Science Fiction", 80 to "Crime")
                        path.startsWith("tv/") -> genres(10765 to "Sci-Fi & Fantasy")
                        else -> null
                    }
                }
                repo.learn()
                repo.learn()
                assertEquals(2, asked.count { it.startsWith("genre/") && it.endsWith("list?language=es-ES") })
                assertEquals(listOf("Crime"), repo.genres(MediaType.MOVIE) - setOf("Ciencia ficción", "Acción"))
                assertEquals(1, repo.allGenres().count { "cien" in it.lowercase() || "scien" in it.lowercase() })
                assertTrue("Dune" in repo.browse(BrowseFilter(MediaType.MOVIE, genre = "Ciencia ficción"), 0, 9).map { it.title })
                assertEquals(listOf("Dune"), repo.browse(BrowseFilter(MediaType.MOVIE, genre = "Crime"), 0, 9).map { it.title })
            }
        } finally { Playback.language = before; Playback.secrets.setTmdbKey(null) }
    }

    /** B660 */
    @Test fun `after a season comes the next there is, and nothing around the specials`() {
        server = FakeFiles(mapOf("S/Dark/Specials/Dark S00E01.mkv" to ByteArray(1), "S/Dark/Specials/Dark S00E02.mkv" to ByteArray(1), "S/Dark/Season 2/Dark S02E03.mkv" to ByteArray(1), "S/Dark/Season 4/Dark S04E02.mkv" to ByteArray(1)))
        prefs.networkLibrary = listOf(series)
        explorer.start(null)
        until { explorer.seen.isEmpty() && titles.result("series")?.pending == false }
        repo().use { repo ->
            val dark = repo.search("dark").single()
            fun after(season: Int, episode: Int) = nextEpisode(repo, PlayRequest(dark, "x", season, episode), com.nubusoft.replayer.catalog.PlaybackPrefs())?.let { it.season to it.episode }
            assertEquals(listOf(4 to 2, null, null), listOf(after(2, 3), after(4, 2), after(0, 1)))
        }
    }

    /** F117, B264 */
    @Test fun `with Nebula each title is one, and an order holds`() {
        explored()
        // Its films are 9001 to 9003.
        val nebula = smallCatalog(File(tmp.root, "nebula.sqlite"), 3)
        repo(nebula).use { both ->
            val alone = NebulaReader.open(nebula)!!.use { it.browse(BrowseFilter(MediaType.MOVIE), 0, 50) }
            val all = both.browse(BrowseFilter(MediaType.MOVIE), 0, 50)
            assertEquals(alone.map { it.tmdbId }.toSet() + setOf(438631L, 949L, 7L), all.map { it.tmdbId }.toSet())
            assertEquals(all.size, all.map { it.tmdbId }.toSet().size)
            for (sort in Sort.entries) {
                val whole = both.browse(BrowseFilter(MediaType.MOVIE, sort = sort), 0, 50)
                assertEquals("$sort, a page at a time", whole, (0..50 step 2).flatMap { both.browse(BrowseFilter(MediaType.MOVIE, sort = sort), it, 2) })
                if (sort == Sort.NEWEST) assertEquals(whole.map { it.year ?: 0 }.sortedDescending(), whole.map { it.year ?: 0 })
                if (sort == Sort.RATING) assertEquals(whole.map { it.rating ?: 0.0 }.sortedDescending(), whole.map { it.rating ?: 0.0 })
            }
        }
        // One that both have: Nebula's card, with the best of both, and everybody's files.
        val shared = NebulaReader.open(nebula)!!.use { it.browse(BrowseFilter(MediaType.MOVIE), 0, 1).single() }
        val found = FoundTitle(MediaType.MOVIE, shared.tmdbId, "Other name", "", "1990-01-01", null, null, 9.9, 1e6, "")
        titles.save("films", listOf(LibraryFile("net:a/M/x.mkv", 1, found, null, null, NamedFacts(Quality.UHD, true, false, emptyList(), false))))
        repo(nebula).use { both ->
            val card = both.row(RowKind.POPULAR, MediaType.MOVIE).single { it.tmdbId == shared.tmdbId }
            assertEquals(listOf(shared.titleId, shared.title, Quality.UHD, true), listOf(card.titleId, card.title, card.best, card.hasHdr))
            both.detail(card.titleId)
            val files = both.movieSources(card.titleId).map { it.uri }
            assertTrue("$files", "net:a/M/x.mkv" in files && files.any { it.startsWith("nebula://") })
        }
    }
}
