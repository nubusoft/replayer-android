// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.nubusoft.replayer.data.KeptStore
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.usenet.DecodedPart
import com.nubusoft.replayer.usenet.NntpClient
import com.nubusoft.replayer.usenet.NzbFile
import com.nubusoft.replayer.usenet.NzbSegment
import com.nubusoft.replayer.usenet.UsenetAccount
import com.nubusoft.replayer.usenet.UsenetStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import kotlin.concurrent.thread

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class KeptDataSourceTest {
    @get:Rule val dir = TemporaryFolder()
    private lateinit var store: KeptStore
    private var film = ByteArray(5 * KEPT_BLOCK + 123) { (it * 31 / 7).toByte() }
    private var online = true
    private var says = true
    private val opens = mutableListOf<Long>()

    @Before fun open() { store = KeptStore(dir.root, { 1L shl 30 }, { 1L shl 40 }) }

    private inner class Server : DataSource {
        private var pos = 0
        override fun addTransferListener(transferListener: TransferListener) {}
        override fun open(dataSpec: DataSpec): Long {
            if (!online) throw IOException("offline")
            opens += dataSpec.position
            pos = dataSpec.position.toInt()
            return if (says) film.size - dataSpec.position else C.LENGTH_UNSET.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= film.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, film.size - pos, 70_000)
            film.copyInto(buffer, offset, pos, pos + n)
            pos += n
            return n
        }
        override fun getUri(): Uri? = null
        override fun close() {}
    }

    private fun read(from: Int, count: Int, keeping: Keeping? = null): ByteArray {
        val s = KeptDataSource({ store }, "nebula://1", { Server() }, keeping)
        val length = s.open(DataSpec.Builder().setUri("https://cdn/x").setPosition(from.toLong()).build())
        if (says) assertEquals(film.size.toLong() - from, length)
        val out = ByteArray(count)
        var got = 0
        while (got < count) {
            val n = s.read(out, got, count - got)
            if (n < 0) break
            got += n
        }
        s.close()
        return out.copyOf(got)
    }

    @Test fun whatWasKeptIsReadWithoutTheServer() {
        val keeping = Keeping(store)
        read(0, 1000, keeping)
        read(3 * KEPT_BLOCK + 5, KEPT_BLOCK, keeping)
        online = false
        assertArrayEquals(film.copyOfRange(10, 500), read(10, 490))
        assertArrayEquals(film.copyOfRange(3 * KEPT_BLOCK + 9, 3 * KEPT_BLOCK + 9 + KEPT_BLOCK), read(3 * KEPT_BLOCK + 9, KEPT_BLOCK))
        assertThrows(IOException::class.java) { read(KEPT_BLOCK, 10) }
    }

    /** F168 */
    @Test fun `nothing is kept of what isn't the film, and what was goes`() {
        fun first(isFilm: Boolean, keeping: Keeping?) = KeptDataSource({ store }, "nebula://1", { Server() }, keeping) { isFilm }.run {
            open(DataSpec.Builder().setUri("https://cdn/x").build())
            ByteArray(10).also { read(it, 0, 10); close() }
        }
        assertArrayEquals(film.copyOf(10), first(false, Keeping(store)))
        assertEquals(null, KeptFilm.find(store, "nebula://1"))
        first(true, Keeping(store))
        assertEquals(film.size.toLong(), KeptFilm.find(store, "nebula://1")?.length)
        first(false, null)
        assertEquals(null, KeptFilm.find(store, "nebula://1"))
    }

    /** B610: a player asks for a fresh link only if it is told that this one failed. */
    @Test fun aConnectionThatFailsIsClosedWithoutAnotherError() {
        online = false
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {}
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = throw AssertionError("it never started")
        }
        val spec = DataSpec.Builder().setUri("https://127.0.0.1:1/film").build()
        for (s in listOf(KeptDataSource({ store }, "nebula://1", { Server() }), ParallelHttpDataSource.Factory(androidx.media3.datasource.DefaultHttpDataSource.Factory()).createDataSource())) {
            s.addTransferListener(listener)
            assertThrows(IOException::class.java) { s.open(spec) }
            s.close()
        }
    }

    @Test fun theRestComesFromTheServerFromWhereItIsMissing() {
        read(0, KEPT_BLOCK, Keeping(store))
        opens.clear()
        assertArrayEquals(film, read(0, film.size))
        assertEquals(listOf(KEPT_BLOCK.toLong()), opens)
    }

    @Test fun playingKeepsNothing() {
        assertArrayEquals(film, read(0, film.size))
        assertEquals(0L, store.used)
    }

    @Test fun keepsTheEndOfTheFileToo() {
        read(5 * KEPT_BLOCK, 123, Keeping(store))
        online = false
        assertArrayEquals(film.copyOfRange(5 * KEPT_BLOCK, film.size), read(5 * KEPT_BLOCK, 500))
    }

    @Test fun anotherFileUnderTheSameLinkIsNotMixedWithTheOldOne() {
        read(0, 1000, Keeping(store))
        film = ByteArray(3 * KEPT_BLOCK) { 9 }
        val s = KeptDataSource({ store }, "nebula://1", { Server() })
        s.open(DataSpec.Builder().setUri("https://cdn/x").setPosition(KEPT_BLOCK.toLong()).build())
        assertThrows(IOException::class.java) { s.read(ByteArray(10), 0, 10) }
        assertNull(KeptFilm.find(store, "nebula://1"))
        assertArrayEquals(film, read(0, film.size))
    }

    /** B804, F120: what is kept is of one file. A shorter one has nothing where the old one's index sends the player, so its length is never told. */
    @Test fun aServerWithoutThatPlaceHasAnotherFile() {
        read(0, 1000, Keeping(store))
        film = ByteArray(KEPT_BLOCK) { 9 }
        val server = RangeServer { film }
        try {
            fun open(from: Long) = KeptDataSource({ store }, "nebula://1", videoHttpFactory())
                .also { it.open(DataSpec.Builder().setUri(server.url).setPosition(from).build()) }
            val s = open(3L * KEPT_BLOCK)
            val error = assertThrows(IOException::class.java) { s.read(ByteArray(10), 0, 10) }
            s.close()
            assertEquals(listOf(416), server.answers)
            assertTrue("not tried again with the old index", DataSourceException.isCausedByPositionOutOfRange(error))
            assertNull(KeptFilm.find(store, "nebula://1"))
            assertArrayEquals(film, open(0).readBytes())
        } finally { server.stop() }
    }

    private fun DataSource.readBytes() = androidx.media3.datasource.DataSourceUtil.readToEnd(this).also { close() }

    @Test fun withoutRoomItStillReads() {
        store = KeptStore(dir.newFolder(), { 4L * KEPT_BLOCK }, { 1L shl 40 })
        val keeping = Keeping(store)
        assertEquals(1, keeping.most)
        assertArrayEquals(film, read(0, film.size, keeping))
        assertNotNull(KeptFilm.find(store, "nebula://1"))
        assertTrue(store.used < 2L * KEPT_BLOCK)
    }

    @Test fun aServerThatDoesNotSayTheLengthIsReadAsItIs() {
        says = false
        assertArrayEquals(film, read(0, film.size, Keeping(store)))
        assertEquals(0L, store.used)
    }

    @Test fun aNewPlaceTakesTheRoomOfTheOldOne() {
        store = KeptStore(dir.newFolder(), { 8L * KEPT_BLOCK }, { 1L shl 40 })
        read(0, 2 * KEPT_BLOCK, Keeping(store))
        read(3 * KEPT_BLOCK, 2 * KEPT_BLOCK, Keeping(store))
        online = false
        assertArrayEquals(film.copyOfRange(3 * KEPT_BLOCK, 5 * KEPT_BLOCK), read(3 * KEPT_BLOCK, 2 * KEPT_BLOCK))
        assertThrows(IOException::class.java) { read(0, 10) }
    }

    /** B648 */
    @Test(timeout = 20_000) fun whatIsKeptIsReadBeforeTheLinkComesAndTheRestWaitsForIt() {
        com.nubusoft.replayer.data.Kept.init(dir.root) { 1L shl 30 }
        store = com.nubusoft.replayer.data.Kept.store
        read(0, 1000, Keeping(store))
        opens.clear()
        val asked = mutableListOf<Uri>()
        val http = DataSource.Factory { val server = Server(); object : DataSource by server { override fun open(dataSpec: DataSpec) = server.open(dataSpec).also { asked += dataSpec.uri } } }
        fun opened(late: Future<ResolvedLink>) = videoSource(ResolvedLink.awaited("nebula://1", late), { http }).createDataSource()
            .also { it.open(DataSpec(Uri.parse("https:///"))) }
        fun DataSource.take(count: Int): ByteArray {
            val out = ByteArray(count)
            var got = 0
            while (got < count) got += read(out, got, count - got)
            return out
        }
        val late = CompletableFuture<ResolvedLink>()
        val s = opened(late)
        assertArrayEquals(film.copyOf(KEPT_BLOCK), s.take(KEPT_BLOCK))
        assertEquals(emptyList<Long>(), opens)
        thread { Thread.sleep(200); late.complete(ResolvedLink("https://cdn/film", null)) }
        assertArrayEquals(film.copyOfRange(KEPT_BLOCK, film.size), s.take(film.size - KEPT_BLOCK))
        assertEquals(listOf(Uri.parse("https://cdn/film")), asked)
        s.close()

        for (end in listOf<(CompletableFuture<ResolvedLink>) -> Unit>({ it.completeExceptionally(IOException("dead")) }, { it.cancel(false) })) {
            val dead = CompletableFuture<ResolvedLink>()
            val d = opened(dead)
            d.take(KEPT_BLOCK)
            thread { Thread.sleep(200); end(dead) }
            assertThrows(IOException::class.java) { d.take(1) }
            d.close()
        }
    }

    /** B648 */
    @Test(timeout = 20_000) fun aUsenetReleaseIsReadFromTheDiskBeforeItsFirstArticleComes() {
        com.nubusoft.replayer.data.Kept.init(dir.root) { 1L shl 30 }
        store = com.nubusoft.replayer.data.Kept.store
        read(0, 1000, Keeping(store)) // Under the same key.
        val part = 100_000
        val segments = List((film.size + part - 1) / part) { NzbSegment(it + 1, "<$it@x>") }
        val client = { account: UsenetAccount ->
            object : NntpClient(account) {
                override fun connect() = Unit
                override fun fetch(segment: NzbSegment, output: ByteArray): DecodedPart {
                    val from = (segment.number - 1) * part
                    val n = minOf(part, film.size - from)
                    film.copyInto(output, 0, from, from + n)
                    return DecodedPart(film.size.toLong(), from.toLong(), n)
                }
            }
        }
        UsenetStream(NzbFile("a.mkv", segments, film.size.toLong()), listOf(UsenetAccount("example.org", "a", "fixture")), 32 shl 20, 4, client).use { stream ->
            val s = videoSource(ResolvedLink("usenet:video", "a.mkv", "Usenet", stream, "nebula://1"), { error("not from the web") }).createDataSource()
            s.open(DataSpec(Uri.parse("usenet:video")))
            val out = ByteArray(film.size)
            var got = 0
            while (got < KEPT_BLOCK) got += s.read(out, got, KEPT_BLOCK - got)
            assertEquals("not started", 0, stream.partSize)
            thread { Thread.sleep(200); stream.start() }
            while (got < film.size) got += s.read(out, got, film.size - got)
            assertArrayEquals(film, out)
            s.close()
        }
    }
}
