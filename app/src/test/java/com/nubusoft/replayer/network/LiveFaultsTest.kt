// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * What a server does wrong (F135, F136, B915), with the real ones of replayer-standard's testservers behind a relay that can fall silent
 * or slow down, so that they aren't touched. Each protocol only when its address is given, by the variables of LiveServerTest,
 * SftpTest, NfsServerTest and SmbServerTest; the last two need the code built by native/nfs/mac.sh and native/smb/mac.sh.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class LiveFaultsTest {
    /** Between the app and [port]. */
    private class Relay(private val port: Int) : AutoCloseable {
        private val door = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val at get() = door.localPort
        private val pairs = Collections.synchronizedList(ArrayList<Pair>())
        /** Bytes a second from the server; 0: as they come. */
        @Volatile var pace = 0
        /** What the server says from now on is held until so many ms after. */
        @Volatile var wakes = 0L

        private class Pair(val app: Socket, val server: Socket) { @Volatile var silent = false }

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val app = door.accept()
                        val pair = Pair(app, Socket("127.0.0.1", port).apply { tcpNoDelay = true }).also(pairs::add)
                        thread(isDaemon = true) { carry(pair, pair.app, pair.server) { 0 } }
                        thread(isDaemon = true) { carry(pair, pair.server, pair.app) { pace } }
                    }
                }
            }
        }

        private fun carry(pair: Pair, from: Socket, to: Socket, pace: () -> Int) {
            runCatching {
                val buffer = ByteArray(65_536)
                while (true) {
                    val n = from.getInputStream().read(buffer)
                    if (n < 0) break
                    if (from === pair.server) while (System.nanoTime() / 1_000_000 < wakes && !pair.silent) Thread.sleep(20)
                    var sent = 0
                    while (sent < n && !pair.silent) {
                        val some = if (pace() == 0) n - sent else minOf(n - sent, pace() / 10)
                        to.getOutputStream().write(buffer, sent, some)
                        sent += some
                        if (pace() > 0) Thread.sleep(100)
                    }
                }
            }
            if (!pair.silent) runCatching { from.close(); to.close() }
        }

        /** The connections there are say nothing more, and aren't closed: a server that slept, or forgot them. New ones work. */
        fun silence() = synchronized(pairs) { pairs.forEach { it.silent = true } }

        override fun close() { door.close(); synchronized(pairs) { pairs.forEach { it.app.close(); it.server.close() } } }
    }

    private var relay: Relay? = null
    @After fun close() { relay?.close() }

    private fun address(variable: String) = System.getenv(variable)?.split(':').also { assumeTrue("$variable isn't set", it != null) }!!
    private val mountPort get() = address("REPLAYER_NFS_TEST")[2].toInt()
    private fun open(server: NetworkServer, wait: FirstAnswer = FirstAnswer()) = if (server.protocol == Protocol.NFS) openNfs(server, mountPort, wait) else server.protocol.open(server, wait)

    // Those servers' own user, written in their README.
    private fun server(protocol: Protocol, relayed: Boolean = true): NetworkServer {
        val (host, port) = address(when (protocol) { Protocol.SMB -> "REPLAYER_SMB_TEST"; Protocol.NFS -> "REPLAYER_NFS_TEST"; Protocol.SFTP -> "REPLAYER_SFTP"; else -> "REPLAYER_TEST_${protocol.name}" })
        val at = if (relayed) Relay(port.toInt()).also { relay = it }.at else port.toInt()
        val server = NetworkServer(protocol, if (relayed) "127.0.0.1" else host, port = at, path = if (protocol == Protocol.SMB || protocol == Protocol.NFS) "/media" else "/", user = "tester", password = "tester-dev-password")
        return try { open(server).close(); server } catch (e: UntrustedServer) { server.copy(trusted = e.fingerprint) }
    }

    private fun names(vararg parts: String) = parts.map(::FileName)
    private fun reason(call: () -> Unit) = assertThrows(NetworkFailure::class.java) { call() }.reason
    private fun <T> seconds(call: () -> T): Pair<T, Double> { val began = System.nanoTime(); return call() to (System.nanoTime() - began) / 1e9 }

    private fun silent(protocol: Protocol) {
        val server = server(protocol)
        val relay = relay!!
        var opened = 0
        val connections = Connections { it, wait -> opened++; open(it, wait) }
        assertEquals(12_000, connections.list(server, names("Many files"), 20_000).size)
        // FTP asks its sign-in whether it is there, for 2 s.
        val ftp = protocol == Protocol.FTP || protocol == Protocol.FTPS
        val wait = if (ftp) 2.0 else 5.0
        relay.silence()
        val (listed, first) = seconds { connections.list(server, names("Many files"), 20_000).size }
        relay.silence()
        val at = 5_368_709_120 - 1024
        val (bytes, second) = seconds { connections.read(server, names("Large", "Past 4 GB.mkv"), at, 16).use { r -> ByteArray(16).also { assertEquals(16, r.read(it, 0, 16)) } } }
        println("${protocol.label}: silent on the second use, listed again after $first s, opened a file after $second s, $opened connections")
        assertEquals(12_000, listed)
        assertArrayEquals("%015x\n".format(at).toByteArray(), bytes)
        assertEquals(wait, first, 1.5)
        assertEquals(wait, second, 1.5)
        connections.closeAll()
        // To FTP a sign-in that is there is one from before, whoever made it.
        if (ftp) return
        // A new one that falls silent once it is signed in: nothing is asked twice, and it has all its time.
        opened = 0
        val new = Connections { it, wait -> opened++; open(it, wait).also { relay.silence() } }
        val (why, took) = seconds { reason { new.list(server, names("Movies")) } }
        println("${protocol.label}: a new one, silent: $why after $took s")
        assertEquals(FailureReason.UNREACHABLE to 1, why to opened)
        assertEquals(30.0, took, 1.5)
        new.closeAll()
        // Nor after one from before that fell silent: the 30 s are of both.
        opened = 0
        val both = Connections { it, wait -> open(it, wait).also { if (++opened > 1) relay.silence() } }
        both.list(server, names("Movies"))
        relay.silence()
        val (end, all) = seconds { reason { both.list(server, names("Movies")) } }
        println("${protocol.label}: silent twice: $end after $all s")
        assertEquals(FailureReason.UNREACHABLE to 2, end to opened)
        assertEquals(30.0, all, 1.5)
        both.closeAll()
    }

    @Test fun `silent SMB`() = silent(Protocol.SMB)
    @Test fun `silent NFS`() = silent(Protocol.NFS)
    @Test fun `silent SFTP`() = silent(Protocol.SFTP)
    @Test fun `silent FTP`() = silent(Protocol.FTP)
    @Test fun `silent FTPS`() = silent(Protocol.FTPS)
    @Test fun `silent WebDAV`() = silent(Protocol.WEBDAV)

    /** F136: 12 000 files that take more than 15 s to come, then the same with a silence in the middle. FTP's data connections don't go by the relay: FtpTest has it. */
    private fun slow(protocol: Protocol, pace: Int) {
        val server = server(protocol)
        val relay = relay!!
        var opened = 0
        val connections = Connections { it, wait -> opened++; open(it, wait) }
        connections.list(server, names("Movies"))
        relay.pace = pace
        val (size, took) = seconds { connections.list(server, names("Many files"), Int.MAX_VALUE - 1).size }
        println("${protocol.label}: a slow listing: $size after $took s")
        assertEquals(12_000 to 1, size to opened)
        assertTrue("$took", took > 18)
        val cut = thread { Thread.sleep(17_000); relay.silence() }
        val (why, ended) = seconds { reason { connections.list(server, names("Many files"), Int.MAX_VALUE - 1) } }
        cut.join()
        println("${protocol.label}: silent after 17 s of it: $why after $ended s")
        assertEquals(FailureReason.UNREACHABLE to 1, why to opened)
        assertEquals(32.0, ended, 1.5)
        connections.closeAll()
    }

    @Test fun `slow SMB`() = slow(Protocol.SMB, 50_000)
    @Test fun `slow NFS`() = slow(Protocol.NFS, 50_000)
    @Test fun `slow SFTP`() = slow(Protocol.SFTP, 60_000)
    @Test fun `slow WebDAV`() = slow(Protocol.WEBDAV, 4_000)

    /** F136: its disks were asleep. Then left while it is silent, which ends it at once. */
    private fun asleep(protocol: Protocol) {
        val server = server(protocol)
        val relay = relay!!
        open(server).use { files ->
            relay.wakes = System.nanoTime() / 1_000_000 + 20_000
            val (size, took) = seconds { files.list(names("Many files"), 20_000).size }
            println("${protocol.label}: asleep for 20 s: $size after $took s")
            assertEquals(12_000, size)
            assertEquals(20.0, took, 2.0)
        }
        val connections = Connections { it, wait -> open(it, wait) }
        connections.list(server, names("Movies"))
        relay.wakes = System.nanoTime() / 1_000_000 + 25_000
        runBlocking {
            val listed = async(Dispatchers.Default) { connections.listOnScreen(server, names("Many files")) {} }
            Thread.sleep(2_000)
            val (_, took) = seconds { runBlocking { listed.cancelAndJoin() } }
            println("${protocol.label}: left while silent: over after $took s")
            assertTrue("$took", took < 1)
        }
        connections.closeAll()
    }

    @Test fun `asleep SMB`() = asleep(Protocol.SMB)
    @Test fun `asleep NFS`() = asleep(Protocol.NFS)
    @Test fun `asleep SFTP`() = asleep(Protocol.SFTP)
    @Test fun `asleep WebDAV`() = asleep(Protocol.WEBDAV)

    /** F136: the `links` of REPLAYER_TEST_BOUNDS, coming all along with nothing to show. Not SMB, whose server leaves them out itself. */
    private fun nothing(protocol: Protocol) {
        val folder = System.getenv("REPLAYER_TEST_BOUNDS")
        assumeTrue("REPLAYER_TEST_BOUNDS isn't set", folder != null)
        val server = server(protocol)
        open(server).use { files ->
            relay!!.pace = 500_000
            val (why, took) = seconds { reason { files.list(names(*folder!!.split('/').toTypedArray(), "links"), Int.MAX_VALUE - 1) } }
            println("${protocol.label}: only links: $why after $took s")
            assertEquals(FailureReason.UNREACHABLE, why)
            assertEquals(15.0, took, 1.5)
        }
    }

    @Test fun `nothing to show by NFS`() {
        val folder = System.getenv("REPLAYER_TEST_BOUNDS")
        assumeTrue("REPLAYER_TEST_BOUNDS isn't set", folder != null)
        val (_, port, mount) = address("REPLAYER_NFS_TEST")
        val out = LongArray(1)
        for (version in listOf(4, 3)) Relay(port.toInt()).use { relay ->
            assertEquals(0, NfsNative.open("127.0.0.1".toByteArray(), relay.at, mount.toInt(), version, "/media".toByteArray(), 10_000, out))
            relay.pace = 500_000
            val (result, took) = seconds { NfsNative.list(out[0], "/$folder/links".toByteArray(), Int.MAX_VALUE, 30_000, 15_000, arrayOfNulls(1)) }
            println("NFS $version: only links: $result after $took s")
            NfsNative.stop(out[0]); NfsNative.free(out[0])
            assertEquals(NfsNative.UNREACHABLE, result)
            assertEquals(15.0, took, 1.5)
        }
    }
    @Test fun `nothing to show by SFTP`() = nothing(Protocol.SFTP)

    /**
     * REPLAYER_TEST_BOUNDS is a folder with, in names of 255 bytes, 30 000 empty files in `fits`, 58 500 in `kotlin` and 80 000 in `native`,
     * 260 000 links to nothing in `links`, and `way`, a link to `fits`.
     */
    private fun bounds(protocol: Protocol) {
        val folder = System.getenv("REPLAYER_TEST_BOUNDS")
        assumeTrue("REPLAYER_TEST_BOUNDS isn't set", folder != null)
        val at = folder!!.split('/')
        fun inside(name: String) = names(*at.toTypedArray(), name)
        val server = server(protocol, relayed = false)
        val native = protocol == Protocol.SMB || protocol == Protocol.NFS
        fun said(name: String, files: ServerFiles) {
            val (what, took) = seconds { try { files.list(inside(name), Int.MAX_VALUE - 1).size.toString() } catch (e: NetworkFailure) { e.reason.name } }
            println("${protocol.label}: $name: $what in $took s")
            when (name) {
                "fits" -> assertEquals("30000", what)
                "native" -> assertEquals(FailureReason.TOO_LARGE.name, what)
                // What comes from the native code takes that memory too while it is read.
                "kotlin" -> assertEquals(if (native) FailureReason.TOO_LARGE.name else "58500", what)
            }
        }
        for (name in listOf("fits", "kotlin", "native", "links")) open(server).use { said(name, it) }
        // The folders beside it go on, by the same connections.
        val connections = Connections { it, wait -> open(it, wait) }
        val files = ArrayList<Explored>()
        val unread = ArrayList<FailureReason>()
        explore(names(*at.dropLast(1).toTypedArray()), { connections.list(server, it, Int.MAX_VALUE - 1) }, { _, why -> unread += why }) { files += it }
        assertTrue("$unread", FailureReason.TOO_LARGE in unread)
        println("${protocol.label}: exploring told ${files.size} files")
        assertTrue(files.size >= 30_000)
        connections.closeAll()
    }

    @Test fun `bounds of SMB`() = bounds(Protocol.SMB)
    @Test fun `bounds of NFS`() = bounds(Protocol.NFS)
    @Test fun `bounds of SFTP`() = bounds(Protocol.SFTP)
    @Test fun `bounds of FTP`() = bounds(Protocol.FTP)
    @Test fun `bounds of WebDAV`() = bounds(Protocol.WEBDAV)

    /** Which of the bounds it is: the native ones say it themselves, before anything comes to Kotlin. */
    @Test fun `the native code stops by itself`() {
        val folder = System.getenv("REPLAYER_TEST_BOUNDS")
        assumeTrue("REPLAYER_TEST_BOUNDS isn't set", folder != null)
        val nfs = address("REPLAYER_NFS_TEST")
        val smb = address("REPLAYER_SMB_TEST")
        val out = LongArray(1)
        fun list(what: String, call: (Array<ByteArray?>) -> Int): Int {
            val to = arrayOfNulls<ByteArray>(1)
            val (result, took) = seconds { call(to) }
            println("$what: $result, ${to[0]?.size} bytes, in $took s")
            return result
        }
        assertTrue(NfsNative.available && SmbNative.available)
        for (version in listOf(4, 3)) for ((name, said) in listOf("kotlin" to 0, "native" to NfsNative.TOO_LARGE, "links" to NfsNative.TOO_LARGE, "way" to 0)) {
            assertEquals(0, NfsNative.open(nfs[0].toByteArray(), nfs[1].toInt(), nfs[2].toInt(), version, "/media".toByteArray(), 10_000, out))
            val result = list("NFS $version $name") { NfsNative.list(out[0], "/$folder/$name".toByteArray(), Int.MAX_VALUE, 60_000, 60_000, it) }
            NfsNative.stop(out[0]); NfsNative.free(out[0])
            assertEquals("NFS $version $name", said, minOf(result, 0))
        }
        for ((name, said) in listOf("kotlin" to 0, "native" to SmbNative.TOO_LARGE)) {
            assertEquals(0, SmbNative.open("${smb[0]}:${smb[1]}".toByteArray(), "media".toByteArray(), "tester".toByteArray(), "tester-dev-password".toByteArray(), ByteArray(0), SmbNative.ANY, 10_000, out))
            val result = list("SMB $name") { SmbNative.list(out[0], "$folder/$name".toByteArray(), Int.MAX_VALUE, 60_000, 60_000, it) }
            SmbNative.stop(out[0]); SmbNative.free(out[0])
            assertEquals("SMB $name", said, minOf(result, 0))
        }
    }
}
