// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Against the Samba server of replayer-standard's testservers, through native/smb built for this machine: native/smb/mac.sh. Skipped otherwise. */
class SmbServerTest {
    private val address = System.getenv("REPLAYER_SMB_TEST")?.split(':').orEmpty()
    // The servers' own user, written in their README.
    private fun server(path: String = "/media", user: String = "tester", password: String = "tester-dev-password", port: Int = address[1].toInt()) =
        NetworkServer(Protocol.SMB, address[0], port = port, path = path, user = user, password = password)
    private val guest get() = server("/public", user = "", password = "")
    private fun reason(call: () -> Unit) = assertThrows(NetworkFailure::class.java) { call() }.reason
    private fun names(vararg parts: String) = parts.map(::FileName)

    @Before fun needsIt() {
        assumeTrue(address.size == 2)
        assertTrue(SmbNative.available)
    }

    private fun ServerRead.all(): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(300_000)
        while (true) { val n = read(buffer, 0, buffer.size); if (n < 0) break; out.write(buffer, 0, n) }
        return out.toByteArray()
    }

    private fun lists(server: NetworkServer) = openSmb(server).use { files ->
        val root = files.list(emptyList(), 100)
        // There may be others: the media is shared with the other app's tests.
        val own = mapOf("Movies" to true, "Series" to true, "Music" to true, "Películas ñ" to true, "Many files" to true, "Large" to true, "Empty folder" to true, "Library" to true, "notes.txt" to false, ".hidden" to false)
        assertEquals(own, root.associate { it.name.text to it.folder }.filterKeys { it in own })
        println("${server.folders[0]}: root ${listing(root).files.map { it.name.text }}")
        val season = listing(files.list(names("Series", "Test Show", "Season 01"), 100)).files.map { it.name.text }
        println("${server.folders[0]}: season $season")
        assertEquals(listOf(1, 2, 10), season.map { Regex("E(\\d+)").find(it)!!.groupValues[1].toInt() })
        assertEquals(emptyList<ServerEntry>(), files.list(names("Empty folder"), 100))
        assertEquals(mapOf("Vacía" to true, "Año nuevo, canción (2010).mkv" to false), files.list(names("Películas ñ"), 100).associate { it.name.text to it.folder })
        val start = System.nanoTime()
        assertEquals(10_001, files.list(names("Many files"), 10_001).size)
        assertEquals(12_000, files.list(names("Many files"), 20_000).map { it.name }.toSet().size)
        println("${server.folders[0]}: the 12000 files twice in ${(System.nanoTime() - start) / 1_000_000} ms")
        assertEquals(5_368_709_120, files.list(names("Large"), 10).single().size)
        files.list(names("Large"), 10).single().changed!!.let { assertTrue("$it", it in 1_577_836_800..System.currentTimeMillis() / 1000 + 60) }
        assertEquals(FailureReason.PATH, reason { files.list(names("Nothing here"), 10) })
        assertEquals(FailureReason.PATH, reason { files.list(names("notes.txt"), 10) })
        assertEquals(3, files.list(names("Large"), 1).size + files.list(emptyList(), 2).size)
    }

    @Test fun `lists for a user`() = lists(server())
    @Test fun `lists for a guest`() = lists(guest)

    /** Each 16 bytes of the last MiB are their own offset (the test servers' README). */
    private fun reads(server: NetworkServer) = openSmb(server).use { files ->
        val file = names("Large", "Past 4 GB.mkv")
        val from = 5_368_709_120 - 1_048_576 + 4096
        val pattern = (from until from + 1024 step 16).joinToString("") { "%015x\n".format(it) }
        files.read(file, from, 1024).use { assertEquals(5_368_709_120, it.size); assertEquals(pattern, String(it.all())) }
        println("${server.folders[0]}: 1 KB at $from is ${pattern.take(15)}...")
        files.read(file, from - 4096 - 600_000, 1_000_000).use { r -> val b = r.all(); assertEquals(1_000_000, b.size); assertTrue(b.take(600_000).all { it == 0.toByte() } && b[600_014] == '0'.code.toByte()) }
        files.read(file, 5_368_709_120 - 32, null).use { assertEquals("00000013fffffe0\n00000013ffffff0\n", String(it.all())) }
        files.read(file, 5_368_709_120, null).use { assertEquals(-1, it.read(ByteArray(10), 0, 10)) }
        assertEquals(FailureReason.PATH, reason { files.read(names("Large", "no.mkv"), 0) })
        assertEquals(FailureReason.PATH, reason { files.read(names("Large"), 0) })
        // More at once than the server gives leave for.
        val whole = files.read(file, from, 500_000).use { it.all() }
        assertEquals(500_000, whole.size)
        val parts = arrayOfNulls<ByteArray>(12)
        files.read(file, from).use { open -> parts.indices.map { i -> thread { parts[i] = open.more(from, 500_000)!!.all() } }.forEach { it.join() } }
        parts.forEach { assertArrayEquals(whole, it) }
    }

    @Test fun `reads past 4 GB for a user`() = reads(server())
    @Test fun `reads past 4 GB for a guest`() = reads(guest)

    /** F138, as the player does it. */
    @Test fun `reads ahead in pieces`() = Connections().run {
        val length = 300_000_000L
        val start = System.nanoTime()
        read(server(), names("Large", "Past 4 GB.mkv"), 5_368_709_120 - length, null).use { r ->
            val buffer = ByteArray(512 * 1024)
            var n = 0L
            var last = ByteArray(0)
            while (true) { val k = r.read(buffer, 0, buffer.size); if (k < 0) break; n += k; last = (last + buffer.copyOf(k)).takeLast(32).toByteArray() }
            assertEquals(length, n)
            assertEquals("00000013fffffe0\n00000013ffffff0\n", String(last))
        }
        println("300 MB in ${(System.nanoTime() - start) / 1_000_000} ms")
        closeAll()
    }

    @Test fun `a folder of the share can be the starting one`() = openSmb(server("/media/Series/Test Show")).use { files ->
        assertEquals(listOf("Season 01"), files.list(emptyList(), 10).map { it.name.text })
        assertEquals(3, files.list(names("Season 01"), 10).size)
    }

    /** F134 */
    @Test fun `says why it can't connect`() {
        val said = listOf(
            "wrong password" to reason { openSmb(server(password = "wrong")) },
            "a guest where there are none" to reason { openSmb(server(user = "", password = "")) },
            "missing share" to reason { openSmb(server("/nothing")) },
            "no share" to reason { openSmb(server("/")) },
            "missing folder" to reason { openSmb(server("/media/nothing")).use { it.list(emptyList(), 1) } },
            "closed port" to reason { openSmb(server(port = ServerSocket(0).use { it.localPort })) },
        )
        println(said)
        assertEquals(listOf(FailureReason.SIGNIN, FailureReason.DENIED, FailureReason.PATH, FailureReason.PATH, FailureReason.PATH, FailureReason.UNREACHABLE), said.map { it.second })
        // One Samba doesn't know is a guest to it.
        println("unknown user: " + runCatching { openSmb(server(user = "nobody-known")).close() }.exceptionOrNull())
    }

    @Test fun `somebody who says nothing, and somebody who only knows SMB 1`() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { silent ->
            val start = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { openSmb(server(port = silent.localPort).copy(host = "127.0.0.1")) })
            val ms = (System.nanoTime() - start) / 1_000_000
            println("a silent server is given up after $ms ms")
            assertTrue(ms in 9_000..11_000)
        }
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { old ->
            thread(isDaemon = true) { runCatching { while (true) old.accept().use { it.getInputStream().read(ByteArray(1000)) } } }
            assertEquals(FailureReason.PROTOCOL, reason { openSmb(server(port = old.localPort).copy(host = "127.0.0.1")) })
            assertEquals(FailureReason.PROTOCOL, reason { openSmb(guest.copy(host = "127.0.0.1", port = old.localPort)) })
        }
    }

    /** ServerFiles.close comes from any thread, whatever is under way. */
    @Test fun `closing ends what is under way`() {
        repeat(30) {
            val files = openSmb(server())
            val threads = List(6) { i ->
                thread {
                    try {
                        while (true) if (i == 0) files.list(names("Many files"), 20_000) else files.read(names("Large", "Past 4 GB.mkv"), i * 100_000_000L).use { r -> repeat(20) { r.read(ByteArray(500_000), 0, 500_000) } }
                    } catch (_: NetworkFailure) { }
                }
            }
            Thread.sleep(5L + it)
            files.close()
            threads.forEach { it.join(5_000); assertTrue(!it.isAlive) }
            assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 1) })
        }
    }

    /** A seek: the stretch is closed under its reads, and the connection goes on. */
    @Test fun `closing a file leaves the connection`() = openSmb(server()).use { files ->
        repeat(50) {
            val read = files.read(names("Large", "Past 4 GB.mkv"), it * 50_000_000L)
            val threads = List(4) { i -> thread { runCatching { read.more(i * 1_000_000L, 1_000_000)!!.all() } } }
            Thread.sleep(it % 5L)
            read.close()
            threads.forEach { t -> t.join(5_000); assertTrue(!t.isAlive) }
        }
        assertTrue(files.list(emptyList(), 100).size >= 10)
    }
}
