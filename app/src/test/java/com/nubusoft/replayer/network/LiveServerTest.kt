// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.app.Application
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ServerSocket

/**
 * Against the shared standard's test servers (`testservers/up.sh` there prints the ports), only when their addresses are given:
 * `REPLAYER_TEST_FTP=127.0.0.1:<port> REPLAYER_TEST_FTPS=127.0.0.1:<port> REPLAYER_TEST_WEBDAV=127.0.0.1:<port> ./gradlew :app:testDebugUnitTest
 * --tests '*LiveServerTest' --rerun`. The others have their own: SftpTest, NfsServerTest and SmbServerTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class LiveServerTest {
    // Those servers' own, written in their README.
    private fun server(protocol: Protocol, variable: String): NetworkServer {
        val address = System.getenv(variable)
        assumeTrue("$variable isn't set", address != null)
        return NetworkServer(protocol, address!!.substringBeforeLast(':'), port = address.substringAfterLast(':').toInt(), user = "tester", password = "tester-dev-password")
    }

    private fun reason(call: () -> Unit) = assertThrows(NetworkFailure::class.java) { call() }.reason
    private fun names(vararg parts: String) = parts.map(::FileName)

    @Test fun `plain FTP`() = whole(server(Protocol.FTP, "REPLAYER_TEST_FTP"))

    @Test fun `FTPS asks for its certificate, then works`() = certified(server(Protocol.FTPS, "REPLAYER_TEST_FTPS"))
    @Test fun `WebDAV asks for its certificate, then works`() = certified(server(Protocol.WEBDAV, "REPLAYER_TEST_WEBDAV"))

    /** B915, B916: their `Movies` and `Series` as folders in the catalog, with a TMDB that isn't the real one. */
    @Test fun `the folders of films and series become titles`() {
        val server = server(Protocol.FTP, "REPLAYER_TEST_FTP")
        val tmdb = FakeTmdb(
            FakeTmdb.film(1, "Big Buck Test", "2008-01-01"), FakeTmdb.film(2, "HEVC Test", "2015-01-01"), FakeTmdb.film(3, "DVD Test", "1999-01-01"), FakeTmdb.series(4, "Test Show"),
        )
        val search = TitleSearch("en-US", tmdb::ask)
        val files = Connections().run {
            try { buildList { for (it in listOf("Movies", "Series")) explore(names(it), { folder -> list(server, folder) }) { files -> addAll(files) } } } finally { closeAll() }
        }
        val found = files.filter { f -> mayBeTitle(f.path.map { it.text }) }.map { f ->
            val name = named(f.path.map { it.text }, 2026)
            println("${f.path.joinToString("/") { it.text }}: ${name?.let(search::find)?.title} ${name?.season ?: ""} ${name?.episode ?: ""}")
            name to name?.let(search::find)
        }
        assertEquals(setOf("Big Buck Test", "HEVC Test", "DVD Test", "Test Show"), found.mapNotNull { it.second?.title }.toSet())
        assertEquals(listOf(1, 2, 10), found.filter { it.second?.id == 4L }.map { it.first?.episode }.sortedBy { it })
    }

    /** B915: 12000 files in one folder, explored whole twice, and what that takes. */
    @Test fun `a very large folder is explored whole`() {
        val server = server(Protocol.FTP, "REPLAYER_TEST_FTP").copy(id = "a")
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        com.nubusoft.replayer.player.FileFactsStore.init(context)
        val prefs = com.nubusoft.replayer.data.UserPrefs(context.getSharedPreferences("live", 0))
        val folder = LibraryFolder(NetworkAddress("a", names("Many files")), id = "many")
        prefs.networkLibrary = listOf(folder)
        val file = java.io.File(context.cacheDir, "live.sqlite")
        val connections = Connections()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        NetworkTitles(file).use { titles ->
            val explorer = NetworkExplorer(scope, prefs, titles, { listOf(server) }, { TitleSearch("en-US", FakeTmdb()::ask) }, { _, _ -> null }, {}, connections)
            fun used() = Runtime.getRuntime().run { totalMemory() - freeMemory() }
            explorer.start(null)
            repeat(2) {
                explorer.explore(folder)
                System.gc()
                val before = used()
                var most = before
                val began = System.nanoTime()
                while (explorer.seen.isNotEmpty()) { most = maxOf(most, used()); Thread.sleep(5) }
                println("Many files: ${titles.result("many")} in ${(System.nanoTime() - began) / 1_000_000} ms, at most ${(most - before) shr 20} MB more, garbage included; ${file.length() shr 10} KB kept")
                assertEquals(12_000, titles.result("many")!!.left)
                assertEquals(null, titles.result("many")!!.failure)
            }
        }
        connections.closeAll()
    }

    private fun certified(server: NetworkServer) {
        val asks = assertThrows(UntrustedServer::class.java) { server.protocol.open(server) }
        println("${server.protocol.label}: certificate ${asks.kind} ${asks.shown}")
        assertEquals(FailureReason.CHANGED, reason { server.protocol.open(server.copy(trusted = "sha256:" + "0".repeat(64))) })
        whole(server.copy(trusted = asks.fingerprint))
    }

    private fun whole(server: NetworkServer) {
        fun said(what: String) = println("${server.protocol.label}: $what")
        var parallel = false
        var large = emptyList<FileName>()
        server.protocol.open(server).use { files ->
            val root = listing(files.list(emptyList(), MAX_ENTRIES + 1))
            said("root ${root.files.map { it.name.text }}")
            // There may be others: the media is shared with the other app's tests.
            val own = listOf("Empty folder", "Large", "Library", "Many files", "Movies", "Music", "Películas ñ", "Series")
            assertEquals(own, root.files.map { it.name.text }.filter { it in own })
            val episodes = listing(files.list(names("Series", "Test Show", "Season 01"), MAX_ENTRIES + 1)).files.map { it.name.text }
            said("episodes $episodes")
            assertEquals(listOf(1, 2, 10), episodes.map { Regex("E(\\d+)").find(it)!!.groupValues[1].toInt() })
            assertEquals(emptyList<ServerEntry>(), files.list(names("Empty folder"), MAX_ENTRIES + 1))
            val accents = files.list(names("Películas ñ"), MAX_ENTRIES + 1)
            said("accents ${accents.map { it.name.text }}")
            assertTrue(accents.isNotEmpty())
            for (f in accents) if (!f.folder) assertTrue("${f.changed}", f.changed!! in 1_577_836_800..System.currentTimeMillis() / 1000 + 86_400)

            var from = System.nanoTime()
            val many = files.list(names("Many files"), MAX_ENTRIES + 1)
            said("many files: ${many.size} read, more=${listing(many).more}, ${(System.nanoTime() - from) / 1_000_000} ms")
            assertEquals(MAX_ENTRIES + 1, many.size)

            parallel = files.parallel
            large = names("Large", "Past 4 GB.mkv")
            fun part(at: Long, length: Int) = files.read(large, at, length.toLong()).use { r ->
                assertEquals(5_368_709_120, r.size)
                val out = ByteArray(length)
                var n = 0
                while (n < length) n += r.read(out, n, length - n).also { assertTrue(it > 0) }
                assertEquals(-1, r.read(out, 0, 1))
                out
            }
            // Lines of 16 bytes, each its own offset.
            val at = 5_368_709_120 - (1 shl 20) + 4096
            assertArrayEquals((0 until 64).joinToString("") { "%015x\n".format(at + it * 16) }.toByteArray(), part(at, 1024))
            assertArrayEquals(ByteArray(1024), part(4_294_967_296 + 5, 1024))
            assertEquals(-1, files.read(large, 5_368_709_120, null).use { it.read(ByteArray(1), 0, 1) })
            from = System.nanoTime()
            repeat(20) { part(at + it * 1600, 1024) }
            said("1 KB past 4 GB is right; 20 seeks, each left halfway: ${(System.nanoTime() - from) / 20_000_000} ms each")

            assertEquals(FailureReason.PATH, reason { files.list(names("Not there"), 10) })
            assertEquals(FailureReason.PATH, reason { files.read(names("Not there.mkv"), 0, null) })
            assertEquals(root.files.map { it.name }, listing(files.list(emptyList(), MAX_ENTRIES + 1)).files.map { it.name })
        }
        // As the player reads it: ahead, where the protocol can.
        Connections().run {
            val from = 5_368_709_120 - 20_000_000
            val started = System.nanoTime()
            read(server, large, from, null).use { r ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(300_000)
                while (true) { val n = r.read(buffer, 0, buffer.size); if (n < 0) break; out.write(buffer, 0, n) }
                val bytes = out.toByteArray()
                said("the last 20 MB in ${(System.nanoTime() - started) / 1_000_000} ms, ${if (parallel) "in pieces" else "in one stretch"}")
                assertEquals(20_000_000, bytes.size)
                val pattern = 20_000_000 - (1 shl 20)
                assertTrue((0 until pattern).all { bytes[it] == 0.toByte() })
                assertArrayEquals((0 until (1 shl 16)).joinToString("") { "%015x\n".format(5_368_709_120 - (1 shl 20) + it * 16) }.toByteArray(), bytes.copyOfRange(pattern, 20_000_000))
            }
            closeAll()
        }
        assertEquals(FailureReason.SIGNIN, reason { server.protocol.open(server.copy(password = "no")) })
        assertEquals(FailureReason.SIGNIN, reason { server.protocol.open(server.copy(user = "")) })
        assertEquals(FailureReason.PATH, reason { server.protocol.open(server.copy(path = "/Not there")) })
        server.protocol.open(server.copy(path = "/Series/Test Show")).use { assertEquals("Season 01", it.list(emptyList(), 10).single().name.text) }
        val free = ServerSocket(0).use { it.localPort }
        assertEquals(FailureReason.UNREACHABLE, reason { server.protocol.open(server.copy(host = "127.0.0.1", port = free)) })
        said("wrong password SIGNIN, missing folder PATH, closed port UNREACHABLE")
    }
}
