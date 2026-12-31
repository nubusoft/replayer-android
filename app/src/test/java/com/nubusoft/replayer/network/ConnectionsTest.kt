// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.app.Application
import android.net.Uri
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class ConnectionsTest {
    private val film = Random(1).nextBytes(3_000_000)
    private val server = NetworkServer(Protocol.SMB, "nas")
    private val path = listOf(FileName("Cine"), FileName("a.mkv"))
    private val opened = ArrayList<FakeFiles>()
    private val clock = TestScope(StandardTestDispatcher())
    private var parallel = true
    private val connections = Connections(scope = clock) { _, _ -> FakeFiles(mapOf("Cine/a.mkv" to film), parallel).also(opened::add) }
    private val file = NetworkFile(server, path, connections)

    private fun readAll(from: Long, length: Long = -1): ByteArray {
        val source = NetworkDataSource(file)
        val said = source.open(DataSpec.Builder().setUri(Uri.EMPTY).setPosition(from).setLength(length).build())
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(70_000)
        while (true) { val n = source.read(buffer, 0, buffer.size); if (n < 0) break; out.write(buffer, 0, n) }
        source.close()
        assertEquals(said, out.size().toLong())
        return out.toByteArray()
    }

    /** F136 */
    @Test fun `a connection is shared, and closed a minute after its last use`() {
        connections.list(server, emptyList())
        clock.advanceTimeBy(40_000)
        connections.list(server, path.take(1))
        clock.advanceTimeBy(59_000)
        assertEquals(1, opened.size)
        assertFalse(opened[0].closed)
        clock.advanceTimeBy(2_000)
        assertTrue(opened[0].closed)
    }

    /** F136 */
    @Test fun `one that is being read is not idle, but the app going back closes it`() {
        val read = connections.read(server, path, 0, null)
        clock.advanceTimeBy(600_000)
        assertFalse(opened[0].closed)
        connections.closeAll()
        assertTrue(opened[0].closed)
        read.close()
        connections.list(server, emptyList())
        assertEquals(2, opened.size)
    }

    @Test fun `one that died while idle is opened again, and only then`() {
        connections.list(server, emptyList())
        opened[0].failures += NetworkFailure(FailureReason.UNREACHABLE)
        connections.list(server, emptyList())
        assertEquals(2, opened.size)
        opened[1].failures += NetworkFailure(FailureReason.DENIED)
        assertEquals(FailureReason.DENIED, assertThrows(NetworkFailure::class.java) { connections.list(server, emptyList()) }.reason)
        assertEquals(2, opened.size)
    }

    private fun <T> seconds(call: () -> T): Pair<T, Double> { val began = System.nanoTime(); return call() to (System.nanoTime() - began) / 1e9 }
    private fun failure(call: () -> Unit) = assertThrows(NetworkFailure::class.java) { call() }.reason

    /** F136: a server that slept, or dropped what it had. */
    @Test fun `one from before that says nothing is given up soon, and another is opened`() {
        val quick = Connections(scope = clock, quietMs = 300) { _, _ -> FakeFiles(mapOf("Cine/a.mkv" to film), parallel).also(opened::add) }
        quick.list(server, emptyList())
        opened[0].mute = true
        val (listed, took) = seconds { quick.list(server, path.take(1)) }
        assertEquals(listOf("a.mkv"), listed.map { it.name.text })
        assertEquals(0.3, took, 0.2)
        assertTrue(opened[0].closed)
        // F136: what went by on the first is out of the 30 s there are in all.
        assertEquals((FIRST_TIMEOUT_MS - 300).toDouble(), opened[1].left.single().toDouble(), 200.0)
        // To read a file too.
        opened[1].mute = true
        assertEquals(film.size.toLong(), quick.read(server, path, 0, null).use { it.size })
        assertEquals(3, opened.size)
        // Once: the other one has nobody to follow it.
        opened[2].failures += NetworkFailure(FailureReason.UNREACHABLE)
        quick.list(server, emptyList())
        assertEquals(4, opened.size)
    }

    /** F136 */
    @Test fun `on a new one nothing is asked twice, and a slow one from before has all its time`() {
        fun files(work: (FakeFiles) -> Unit) = Connections(scope = clock, quietMs = 100) { _, _ -> FakeFiles(mapOf("Cine/a.mkv" to film)).also(opened::add).let { all -> object : ServerFiles by all {
            override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer) = if (folder.isEmpty()) all.list(folder, most) else { work(all); throw NetworkFailure(FailureReason.UNREACHABLE) }
        } } }
        // The first use: it takes its time, longer than one from before may say nothing.
        assertEquals(FailureReason.UNREACHABLE, failure { files { Thread.sleep(300) }.list(server, path.take(1)) })
        assertEquals(1, opened.size)
        opened.clear()
        // From before, with something coming all along: it is ended by its own limit, and that is all.
        val endless = files { all -> repeat(10) { Thread.sleep(30); all.heard++ } }
        endless.list(server, emptyList())
        val (why, took) = seconds { failure { endless.list(server, path.take(1)) } }
        assertEquals(FailureReason.UNREACHABLE to 1, why to opened.size)
        assertEquals(0.3, took, 0.2)
        opened.clear()
        // Dead, and so is the next: 100 ms of the first and then all of the second.
        val dead = files { all -> if (opened.size == 1) all.run { mute = true; list(emptyList(), 1) } else Thread.sleep(300) }
        dead.list(server, emptyList())
        assertEquals(FailureReason.UNREACHABLE, failure { dead.list(server, path.take(1)) })
        assertEquals(2, opened.size)
    }

    /** F136: 40 s at the most, and 30 where there was a connection. */
    @Test fun `connecting has its own time only where there was no connection`() {
        val toConnect = ArrayList<Long>()
        val slow = Connections(scope = clock, quietMs = 300) { _, wait -> toConnect += wait.toConnect(); Thread.sleep(200); FakeFiles(mapOf("Cine/a.mkv" to film)).also(opened::add) }
        slow.list(server, emptyList())
        assertEquals("not counted", FIRST_TIMEOUT_MS.toDouble(), opened[0].left.single().toDouble(), 100.0)
        opened[0].mute = true
        slow.list(server, emptyList())
        assertEquals("counted", (FIRST_TIMEOUT_MS - 500).toDouble(), opened[1].left.single().toDouble(), 200.0)
        assertEquals(listOf(CONNECT_TIMEOUT_MS, CONNECT_TIMEOUT_MS), toConnect)
    }

    private fun onScreen(of: Connections, folder: List<FileName>, waking: (Boolean) -> Unit = {}) = CoroutineScope(Dispatchers.Default).async { of.listOnScreen(server, folder, waking) }
    private fun until(what: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!what()) { assertTrue("in time", System.nanoTime() < end); Thread.sleep(5) } }

    /** F136 */
    @Test fun `a listing on screen that is left ends at once, with its connection and nobody else's`() = runBlocking {
        connections.list(server, emptyList())
        assertEquals(1, onScreen(connections, path.take(1)).await().size)
        assertEquals("the one there was, and it is there for the next", 1, opened.size)
        val film = connections.read(server, path, 0, null)
        assertEquals(1, onScreen(connections, emptyList()).await().size)
        assertEquals("not the one in use", 2, opened.size)
        assertTrue("one too many", opened[1].closed)
        film.close()
        opened[0].mute = true
        val left = onScreen(connections, path.take(1))
        until { opened[0].asked.count { it == "list Cine/" } == 2 }
        val (_, took) = seconds { runBlocking { left.cancelAndJoin() } }
        assertTrue("$took", took < 1)
        until { opened[0].closed }
        assertEquals("nothing is asked again", 2, opened.size)
        assertEquals(1, onScreen(connections, path.take(1)).await().size)
        assertEquals(3, opened.size)
        // The app going back closes it too.
        opened[2].mute = true
        val back = onScreen(Connections(scope = clock) { _, _ -> opened[2] }.also { of -> Thread { Thread.sleep(200); of.closeAll() }.start() }, emptyList())
        assertTrue(runCatching { back.await() }.exceptionOrNull() is NetworkFailure)
    }

    /** F136 */
    @Test fun `one left while it connects doesn't stay connected`() = runBlocking {
        val door = java.util.concurrent.CountDownLatch(1)
        val slow = Connections(scope = clock) { _, _ -> door.awaitUninterruptibly(); FakeFiles(mapOf("Cine/a.mkv" to film)).also(opened::add) }
        val left = onScreen(slow, emptyList())
        Thread.sleep(100)
        left.cancel(); Thread.sleep(100)
        door.countDown()
        left.join()
        until { opened.size == 1 && opened[0].closed }
        assertTrue(opened[0].asked.isEmpty())
    }

    private fun java.util.concurrent.CountDownLatch.awaitUninterruptibly() { while (true) try { return await() } catch (_: InterruptedException) { } }

    /** F136 */
    @Test fun `a server that takes the connection and is silent is waking up, until it says something`() = runBlocking {
        val quick = Connections(scope = clock, quietMs = 600) { _, _ -> FakeFiles(mapOf("Cine/a.mkv" to film)).also { it.mute = opened.isEmpty(); opened += it } }
        val said = java.util.Collections.synchronizedList(ArrayList<Boolean>())
        val listed = onScreen(quick, emptyList(), said::add)
        until { true in said }
        assertFalse(said.first())
        opened[0].heard++
        until { !said.last() }
        opened[0].mute = false
        assertEquals(1, listed.await().size)
    }

    @Test fun `any stretch of a file is read exactly`() {
        assertArrayEquals(film, readAll(0))
        assertArrayEquals(film.copyOfRange(1_234_567, film.size), readAll(1_234_567))
        assertArrayEquals(film.copyOfRange(1_000, 700_000), readAll(1_000, 699_000))
        assertEquals(0, readAll(film.size.toLong()).size)
        assertThrows(java.io.IOException::class.java) { readAll(film.size + 1L) }
        assertEquals(film.size.toLong(), file.size)
    }

    @Test fun `a stretch that breaks goes on where it was`() {
        connections.list(server, emptyList())
        opened[0].breaksAfter = 1_500_000
        assertArrayEquals(film, readAll(0))
        assertNull(file.failure)
    }

    @Test fun `what fails is said once, without a name`() {
        connections.list(server, emptyList())
        opened[0].failures += NetworkFailure(FailureReason.PATH)
        val e = assertThrows(NetworkFailure::class.java) { readAll(0) }
        assertEquals("PATH", e.message)
        assertEquals(e, file.failure)
    }

    /** F138: one piece for a look or a seek, then up to four of 1 MB at once; closing drops them. */
    @Test fun `a file is asked for ahead in pieces, more of them as it is read`() {
        val long = Random(2).nextBytes(9_500_000)
        val fake = FakeFiles(mapOf("Cine/a.mkv" to long))
        val read = Connections(scope = clock) { _, _ -> fake }.read(server, path, 500_000, null)
        val buffer = ByteArray(100_000)
        fun take(n: Int) { var left = n; while (left > 0) left -= read.read(buffer, 0, minOf(left, buffer.size)).also { assertTrue(it > 0) } }
        fun asked() = synchronized(fake) { fake.asked.filter { it.startsWith("read") }.map { it.split(' ')[2].toInt() }.sorted() }
        fun expect(vararg pieces: Int) { val until = System.nanoTime() + 5_000_000_000; while (asked().size < pieces.size && System.nanoTime() < until) Thread.sleep(5); assertEquals(pieces.map { 500_000 + (it shl 20) }, asked()) }
        take(10)
        expect(0)
        take((1 shl 20) - 10)
        expect(0, 1, 2)
        take(1 shl 20)
        expect(0, 1, 2, 3, 4, 5)
        read.close()
        Thread.sleep(50)
        assertEquals(0, fake.openStretches)
        assertEquals(6, asked().size)
        assertThrows(NetworkFailure::class.java) { read.read(buffer, 0, 1) }
    }

    @Test fun `several pieces come at once and in order`() {
        connections.list(server, emptyList())
        opened[0].slow = 50
        val long = readAll(0)
        assertArrayEquals(film, long)
        assertTrue("${opened[0].mostStretches}", opened[0].mostStretches in 2..5)
    }

    /** FTP and SFTP: one stretch for each opening, whole. */
    @Test fun `a server of one stretch at a time is asked for one`() {
        parallel = false
        assertArrayEquals(film, readAll(0))
        assertEquals(listOf("read Cine/a.mkv 0 end"), opened[0].asked)
        assertEquals(1, opened[0].mostStretches)
    }

    @Test fun `closing ends a read that waits for its piece`() {
        connections.list(server, emptyList())
        val read = connections.read(server, path, 0, null)
        while (read.read(ByteArray(100_000), 0, 100_000).let { synchronized(opened[0]) { opened[0].asked.count { a -> a.startsWith("read") } } < 2 }) Unit
        opened[0].slow = 60_000
        val ended = java.util.concurrent.FutureTask { runCatching { while (true) read.read(ByteArray(100_000), 0, 100_000) } }
        Thread(ended).apply { isDaemon = true }.start()
        Thread.sleep(100)
        read.close()
        assertTrue(ended.get(5, java.util.concurrent.TimeUnit.SECONDS).exceptionOrNull() is NetworkFailure)
    }
}
