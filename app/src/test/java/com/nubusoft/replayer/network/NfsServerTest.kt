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

/** Against the NFS server of replayer-standard's testservers, through native/nfs built for this machine: native/nfs/mac.sh. Skipped otherwise. */
class NfsServerTest {
    private val address = System.getenv("REPLAYER_NFS_TEST")?.split(':').orEmpty()
    private val mountPort get() = address[2].toInt()
    private fun server(path: String, port: Int = address[1].toInt()) = NetworkServer(Protocol.NFS, address[0], port = port, path = path)
    private fun reason(call: () -> Unit) = assertThrows(NetworkFailure::class.java) { call() }.reason
    private fun names(vararg parts: String) = parts.map(::FileName)

    @Before fun needsIt() = assumeTrue(address.size == 3)

    /** The same with each version: openNfs goes on to 3 only when 4 fails. */
    private fun mounted(version: Int, check: (ServerFiles) -> Unit) {
        if (version == 4) return openNfs(server("/media"), mountPort).use(check)
        assertTrue(NfsNative.available)
        val out = LongArray(1)
        assertEquals(0, NfsNative.open(address[0].toByteArray(), address[1].toInt(), mountPort, 3, "/media".toByteArray(), 10_000, out))
        nfsFiles(out[0]).use(check)
    }

    private fun ServerRead.all(): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(300_000)
        while (true) { val n = read(buffer, 0, buffer.size); if (n < 0) break; out.write(buffer, 0, n) }
        return out.toByteArray()
    }

    private fun lists(version: Int) = mounted(version) { files ->
        val root = files.list(emptyList(), 100).associate { it.name.text to it.folder }
        // There may be others: the media is shared with the other app's tests.
        val own = mapOf("Movies" to true, "Series" to true, "Music" to true, "Películas ñ" to true, "Many files" to true, "Large" to true, "Empty folder" to true, "Library" to true, "notes.txt" to false, ".hidden" to false)
        assertEquals(own, root.filterKeys { it in own })
        assertEquals(emptyList<ServerEntry>(), files.list(names("Empty folder"), 100))
        val start = System.nanoTime()
        assertEquals(10_001, files.list(names("Many files"), 10_001).size)
        assertEquals(12_000, files.list(names("Many files"), 20_000).map { it.name }.toSet().size)
        println("NFS $version: the 12000 files twice in ${(System.nanoTime() - start) / 1_000_000} ms")
        assertEquals(5_368_709_120, files.list(names("Large"), 10).single().size)
        files.list(names("Large"), 10).single().changed!!.let { assertTrue("$it", it in 1_577_836_800..System.currentTimeMillis() / 1000 + 60) }
        assertEquals(FailureReason.PATH, reason { files.list(names("Nothing here"), 10) })
        // A failure leaves the connection as it was.
        assertEquals(3, files.list(names("Series", "Test Show", "Season 01"), 100).count { it.name.text.endsWith(".mkv") })
    }

    @Test fun `lists with version 4`() = lists(4)
    @Test fun `lists with version 3`() = lists(3)

    /** Each 16 bytes of the last MiB are their own offset (the test servers' README). */
    private fun reads(version: Int) = mounted(version) { files ->
        val file = names("Large", "Past 4 GB.mkv")
        val from = 5_368_709_120 - 1_048_576 + 4096
        val pattern = (from until from + 1024 step 16).joinToString("") { "%015x\n".format(it) }
        files.read(file, from, 1024).use { assertEquals(5_368_709_120, it.size); assertEquals(pattern, String(it.all())) }
        println("NFS $version: 1 KB at $from is ${pattern.take(15)}...")
        files.read(file, from - 4096 - 600_000, 1_000_000).use { r -> val b = r.all(); assertEquals(1_000_000, b.size); assertTrue(b.take(600_000).all { it == 0.toByte() } && b[600_014] == '0'.code.toByte()) }
        files.read(file, 5_368_709_120 - 32, null).use { assertEquals("00000013fffffe0\n00000013ffffff0\n", String(it.all())) }
        files.read(file, 5_368_709_120, null).use { assertEquals(-1, it.read(ByteArray(10), 0, 10)) }
        assertEquals(FailureReason.PATH, reason { files.read(names("Large", "no.mkv"), 0) })
        assertEquals(FailureReason.PATH, reason { files.read(names("Large"), 0) })
        // Several at once on the one connection.
        val whole = files.read(file, from, 500_000).use { it.all() }
        val parts = arrayOfNulls<ByteArray>(8)
        parts.indices.map { i -> thread { parts[i] = files.read(file, from, 500_000).use { it.all() } } }.forEach { it.join() }
        parts.forEach { assertArrayEquals(whole, it) }
    }

    @Test fun `reads past 4 GB with version 4`() = reads(4)
    @Test fun `reads past 4 GB with version 3`() = reads(3)

    @Test fun `a folder of the export can be the starting one`() = openNfs(server("/media/Series/Test Show"), mountPort).use { files ->
        assertEquals(listOf("Season 01"), files.list(emptyList(), 10).map { it.name.text })
    }

    /** F132. */
    @Test fun `a refused export and a missing one are NFS_PORT`() {
        assertEquals(FailureReason.NFS_PORT, reason { openNfs(server("/media-secure"), mountPort) })
        assertEquals(FailureReason.NFS_PORT, reason { openNfs(server("/nothing"), mountPort) })
    }

    @Test fun `nobody there, and somebody who says nothing`() {
        val free = ServerSocket(0).use { it.localPort }
        assertEquals(FailureReason.UNREACHABLE, reason { openNfs(server("/media", free), mountPort) })
        assertEquals(FailureReason.UNREACHABLE, reason { openNfs(server("/media").copy(host = "nowhere.invalid"), mountPort) })
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { silent ->
            val start = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { openNfs(server("/media", silent.localPort).copy(host = "127.0.0.1"), mountPort) })
            val ms = (System.nanoTime() - start) / 1_000_000
            println("NFS: a silent server is given up after $ms ms")
            assertTrue(ms in 9_000..11_000)
        }
    }

    /** ServerFiles.close comes from any thread, whatever is under way. */
    @Test fun `closing ends what is under way`() {
        repeat(20) {
            val files = openNfs(server("/media"), mountPort)
            val threads = List(6) {
                thread {
                    try {
                        while (true) files.read(names("Large", "Past 4 GB.mkv"), it * 100_000_000L).use { r -> repeat(20) { r.read(ByteArray(500_000), 0, 500_000) } }
                    } catch (_: NetworkFailure) { }
                }
            }
            Thread.sleep(15)
            files.close()
            threads.forEach { it.join(5_000); assertTrue(!it.isAlive) }
            assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 1) })
        }
    }
}
