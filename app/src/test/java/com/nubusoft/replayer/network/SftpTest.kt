// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.app.Application
import net.schmizz.concurrent.Promise
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.common.LoggerFactory
import net.schmizz.sshj.common.SSHException
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.Response.StatusCode
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.TransportException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Base64
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * What can be asked without an SSH server, and against the shared standard's own (its `testservers/up.sh`) where these say where it is:
 * `REPLAYER_SFTP=127.0.0.1:<port> REPLAYER_SFTP_FINGERPRINT=SHA256:… ./gradlew :app:testDebugUnitTest --tests '*SftpTest' --rerun`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SftpTest {
    private fun reason(call: () -> Unit) = assertThrows(NetworkFailure::class.java) { call() }.also { assertNull(it.cause); assertEquals(it.reason.name, it.message) }.reason
    private fun names(vararg parts: String) = parts.map(::FileName)

    /** F134: by what kind of failure it is, however deep, and never by the server's words. */
    @Test fun `each failure has its reason`() {
        fun status(code: StatusCode) = sshReason(SFTPException(code, "secret words of the server"))
        assertEquals(FailureReason.PATH, status(StatusCode.NO_SUCH_FILE))
        assertEquals(FailureReason.PATH, status(StatusCode.NOT_A_DIRECTORY))
        assertEquals(FailureReason.DENIED, status(StatusCode.PERMISSION_DENIED))
        assertEquals(FailureReason.UNREACHABLE, status(StatusCode.CONNECITON_LOST))
        assertEquals(FailureReason.OTHER, status(StatusCode.FAILURE))
        assertEquals(FailureReason.UNREACHABLE, sshReason(SFTPException(TimeoutException())))
        assertEquals(FailureReason.UNREACHABLE, sshReason(SFTPException(TransportException(SocketException("host")))))
        assertEquals(FailureReason.UNREACHABLE, sshReason(TransportException("Broken transport; encountered EOF")))
        assertEquals(FailureReason.PROTOCOL, sshReason(TransportException(DisconnectReason.PROTOCOL_VERSION_NOT_SUPPORTED, "x")))
        assertEquals(FailureReason.OTHER, sshReason(SSHException("x")))
        assertEquals(FailureReason.OTHER, sshReason(IllegalStateException("x")))
    }

    /** A server that says [first] and then nothing more. */
    private fun answering(first: ByteArray, test: (NetworkServer) -> Unit) = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { socket ->
        thread(isDaemon = true) {
            runCatching {
                while (true) socket.accept().use { it.getOutputStream().write(first); it.getOutputStream().flush(); it.shutdownOutput(); it.getInputStream().readBytes() }
            }
        }
        test(NetworkServer(Protocol.SFTP, "127.0.0.1", port = socket.localPort, user = "u", password = "p"))
    }

    @Test fun `a server that hangs up, or speaks only what is no longer safe`() {
        answering(ByteArray(0)) { assertEquals(FailureReason.UNREACHABLE, reason { openSftp(it) }) }
        answering("SSH-1.5-old\r\n".toByteArray()) { assertEquals(FailureReason.PROTOCOL, reason { openSftp(it) }) }
        val offer = Buffer.PlainBuffer().putByte(20).putRawBytes(ByteArray(16))
        for (list in listOf("diffie-hellman-group1-sha1", "ssh-rsa", "3des-cbc", "3des-cbc", "hmac-sha1", "hmac-sha1", "none", "none", "", "")) offer.putString(list)
        offer.putBoolean(false).putUInt32(0)
        val padding = 8 - (5 + offer.available()) % 8 + 8
        val packet = Buffer.PlainBuffer().putUInt32(1L + offer.available() + padding).putByte(padding.toByte()).putRawBytes(offer.compactData).putRawBytes(ByteArray(padding))
        answering("SSH-2.0-old\r\n".toByteArray() + packet.compactData) { assertEquals(FailureReason.PROTOCOL, reason { openSftp(it) }) }
    }

    /** F132: what the server is told this app speaks, so that no change of sshj's own list goes unseen. */
    @Test fun `offers nothing outdated`() {
        val said = ByteArrayOutputStream()
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { socket ->
            val server = thread {
                socket.accept().use {
                    it.getOutputStream().write("SSH-2.0-x\r\n".toByteArray())
                    it.soTimeout = 1_000
                    val buffer = ByteArray(8_192)
                    runCatching { while (true) { val n = it.getInputStream().read(buffer); if (n < 0) break; said.write(buffer, 0, n) } }
                }
            }
            reason { openSftp(NetworkServer(Protocol.SFTP, "127.0.0.1", port = socket.localPort, user = "u", password = "p")) }
            server.join()
        }
        val bytes = said.toByteArray()
        // After the line of its version: the packet's length and padding, the kind of message and 16 bytes of chance.
        val offer = Buffer.PlainBuffer(bytes.copyOfRange(bytes.indexOf('\n'.code.toByte()) + 1 + 4 + 1 + 1 + 16, bytes.size))
        val lists = List(8) { offer.readString().split(',') }
        println("SFTP offers $lists")
        val outdated = Regex("sha1|md5|ssh-rsa|ssh-dss|cbc|arcfour|3des|group1-|none", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), lists.take(6).flatten().filter { outdated.containsMatchIn(it) })
        assertTrue(lists.take(6).all { it.isNotEmpty() })
    }

    private val film = Random(3).nextBytes(3_000_000)
    private fun promise() = Promise<Response, SFTPException>("test", SFTPException.chainer, LoggerFactory.DEFAULT)
    private fun reply(type: PacketType, about: Buffer.PlainBuffer.() -> Unit): Promise<Response, SFTPException> {
        val packet = Buffer.PlainBuffer().putByte(type.toByte()).putUInt32(1).apply(about).compactData
        return promise().apply { deliver(Response(net.schmizz.sshj.sftp.SFTPPacket<Response>().putRawBytes(packet), 3)) }
    }
    private fun part(vararg names: String) = reply(PacketType.NAME) {
        putUInt32(names.size.toLong())
        // A folder's mode and nothing else.
        for (n in names) { putString(n); putString(""); putUInt32(4); putUInt32(0x4000) }
    }.retrieve()

    /** F135 */
    @Test fun `a listing whose parts are empty for ever ends`() {
        val parts = ArrayDeque(listOf(part("a"), part(), part("..", "b"), reply(PacketType.STATUS) { putUInt32(1); putString(""); putString("") }.retrieve()))
        assertEquals(listOf("a", "b"), sftpEntries(10) { parts.removeFirst() }.map { it.name.text })
        var asked = 0
        assertEquals(FailureReason.OTHER, reason { sftpEntries(10) { asked++; part() } })
        assertEquals(101, asked)
        assertEquals("only what is left out", FailureReason.TOO_LARGE, reason { sftpEntries(10) { part(*Array(2_000) { "." }) } })
        val names = Array(2_000) { "a.mkv" }
        assertEquals("B915: what is kept", FailureReason.TOO_LARGE, reason { sftpEntries(Int.MAX_VALUE) { part(*names) } })
    }

    private fun data(from: Long, n: Int, says: Long = n.toLong()) = reply(PacketType.DATA) { putUInt32(says); putRawBytes(film, from.toInt(), n) }
    private fun ServerRead.all(): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(50_000)
        while (true) { val n = read(buffer, 0, buffer.size); if (n < 0) return out.toByteArray(); out.write(buffer, 0, n) }
    }

    @Test fun `asks for few pieces at first and for more as it is read, and never past what was wanted`() {
        var asked = 0
        var last = 0L
        val read = SftpRead(film.size.toLong(), 1000, 2_900_000, { from, n -> asked++; last = from + n; data(from, n) }) {}
        read.read(ByteArray(10), 0, 10)
        assertEquals(4, asked)
        val rest = read.all()
        assertEquals(2_900_000, last)
        assertArrayEquals(film.copyOfRange(1010, 2_900_000), rest)
    }

    @Test fun `a server that gives less than was asked leaves no gap`() {
        var asked = 0
        val read = SftpRead(film.size.toLong(), 0, film.size.toLong(), { from, n -> asked++; data(from, minOf(n, 16_384)) }) {}
        assertArrayEquals(film, read.all())
        assertTrue("$asked", asked < film.size / 16_384 + 10)
    }

    /** F135 */
    @Test fun `a server that says it gives more than was asked, or nothing, is refused`() {
        assertEquals(FailureReason.OTHER, reason { SftpRead(5000, 0, 100, { from, _ -> data(from, 500) }) {}.all() })
        assertEquals(FailureReason.OTHER, reason { SftpRead(5000, 0, 100, { from, _ -> data(from, 10, says = 100) }) {}.all() })
        assertEquals(FailureReason.OTHER, reason { SftpRead(5000, 0, 100, { from, _ -> data(from, 0) }) {}.all() })
        assertEquals(FailureReason.OTHER, reason { SftpRead(5000, 0, 100, { from, _ -> data(from, 1, says = 0xffffffff) }) {}.all() })
        assertEquals(0, SftpRead(5000, 0, 100, { _, _ -> reply(PacketType.STATUS) { putUInt32(1); putString("end") } }) {}.all().size)
    }

    @Test fun `closing ends a read that waits`() {
        var closed = 0
        val read = SftpRead(5000, 0, 5000, { _, _ -> promise() }) { closed++ }
        thread { Thread.sleep(200); read.close(); read.close() }
        val from = System.nanoTime()
        assertEquals(FailureReason.UNREACHABLE, reason { read.read(ByteArray(10), 0, 10) })
        assertTrue(System.nanoTime() - from < 5_000_000_000)
        assertEquals(1, closed)
    }

    // Against the test server.

    /** As this app keeps it, from how `ssh-keygen -l` says it. */
    private fun trusted() = System.getenv("REPLAYER_SFTP_FINGERPRINT")?.let { "sha256:" + Base64.getDecoder().decode(it.removePrefix("SHA256:")).joinToString("") { b -> "%02x".format(b) } }

    private fun live(path: String = "/", password: String = "tester-dev-password", trusted: String? = trusted()): NetworkServer {
        val at = System.getenv("REPLAYER_SFTP")
        assumeTrue(at != null)
        return NetworkServer(Protocol.SFTP, at!!.substringBeforeLast(':'), port = at.substringAfterLast(':').toInt(), path = path, user = "tester", password = password, trusted = trusted)
    }

    /** F132, B912 */
    @Test fun `live, the key is trusted once and another is refused`() {
        val new = live(trusted = null)
        val asked = assertThrows(UntrustedServer::class.java) { openSftp(new) }
        assertEquals(System.getenv("REPLAYER_SFTP_FINGERPRINT"), asked.shown)
        assertEquals("SSH ssh-ed25519", asked.kind)
        assertEquals(FailureReason.CHANGED, reason { openSftp(live(trusted = "sha256:" + "0".repeat(64))) })
        // The key comes before the password: a wrong one isn't even sent.
        assertThrows(UntrustedServer::class.java) { openSftp(live(password = "wrong", trusted = null)) }
    }

    @Test fun `live, lists folders`() {
        openSftp(live()).use { files ->
            val root = files.list(emptyList(), MAX_ENTRIES + 1).associateBy { it.name.text }
            println("root: ${root.values.map { "${it.name.text}${if (it.folder) "/" else " ${it.size}"}" }.sorted()}")
            assertTrue(root.getValue("Movies").folder && root.getValue("Películas ñ").folder)
            assertTrue(root.getValue("notes.txt").changed!! in 1_577_836_800..System.currentTimeMillis() / 1000 + 60)
            assertTrue(!root.getValue("notes.txt").folder && root.getValue("notes.txt").size!! > 0)
            assertTrue("." !in root && ".." !in root)
            println("season: ${listing(files.list(names("Series", "Test Show", "Season 01"), 100)).files.map { it.name.text }}")
            assertTrue(files.list(names("Películas ñ"), 100).isNotEmpty())
            assertEquals(0, files.list(names("Empty folder"), 100).size)
            val from = System.nanoTime()
            assertEquals(MAX_ENTRIES + 1, files.list(names("Many files"), MAX_ENTRIES + 1).size)
            println("10001 of 12000 files: ${(System.nanoTime() - from) / 1_000_000} ms")
            assertEquals(12_000, files.list(names("Many files"), 20_000).size)
            assertEquals(FailureReason.PATH, reason { files.list(names("No such folder"), 100) })
            assertEquals(FailureReason.PATH, reason { files.read(names("No such file.mkv"), 0) })
        }
        openSftp(live(path = "Series/Test Show")).use { assertEquals(listOf("Season 01"), it.list(emptyList(), 100).map { e -> e.name.text }) }
    }

    @Test fun `live, reads past 4 GB`() {
        openSftp(live(path = "/Large")).use { files ->
            val size = 5L shl 30
            // The last MiB: lines of 16 bytes, each its own offset.
            fun pattern(from: Long, n: Int) = (from / 16..(from + n) / 16).joinToString("") { "%015x\n".format(it * 16) }.drop((from % 16).toInt()).take(n).toByteArray()
            for (from in listOf(size - (1 shl 20), size - 500_003, size - 1024)) {
                files.read(names("Past 4 GB.mkv"), from, 1024).use { assertEquals(size, it.size); assertArrayEquals(pattern(from, 1024), it.all()) }
            }
            files.read(names("Past 4 GB.mkv"), size - (1 shl 20)).use { assertArrayEquals(pattern(size - (1 shl 20), 1 shl 20), it.all()) }
            assertArrayEquals(ByteArray(1024), files.read(names("Past 4 GB.mkv"), (1L shl 32) + 5, 1024).use { it.all() })
            assertEquals(0, files.read(names("Past 4 GB.mkv"), size).use { it.all().size })
            println("1 KB at ${size - 1024}: ${String(files.read(names("Past 4 GB.mkv"), size - 1024, 32).use { it.all() }).trim().lines()}")
            val from = System.nanoTime()
            val buffer = ByteArray(512 * 1024)
            var read = 0
            files.read(names("Past 4 GB.mkv"), 0, 200L shl 20).use { while (true) { val n = it.read(buffer, 0, buffer.size); if (n < 0) break; read += n } }
            assertEquals(200 shl 20, read)
            println("${read shr 20} MB in ${(System.nanoTime() - from) / 1_000_000} ms")
            // Two at a time, one closed halfway, and the connection still serves.
            val first = files.read(names("Past 4 GB.mkv"), 0)
            files.read(names("Past 4 GB.mkv"), size - 1024).use { second ->
                first.read(ByteArray(100_000), 0, 100_000)
                first.close()
                assertArrayEquals(pattern(size - 1024, 1024), second.all())
            }
        }
    }

    @Test fun `live, says why it can't connect`() {
        val wrong = live(password = "wrong")
        assertEquals(FailureReason.SIGNIN, reason { openSftp(wrong) })
        assertEquals(FailureReason.PATH, reason { openSftp(live(path = "/No such folder")) })
        assertEquals(FailureReason.PATH, reason { openSftp(live(path = "/notes.txt")) })
        val free = ServerSocket(0).use { it.localPort }
        assertEquals(FailureReason.UNREACHABLE, reason { openSftp(live().copy(port = free)) })
        val files = openSftp(live())
        files.close()
        assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 100) })
    }

    /** F136, 10 s: only here because it takes them. */
    @Test fun `live, doesn't wait for a server that says nothing`() {
        live()
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { silent ->
            val from = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { openSftp(live().copy(host = "127.0.0.1", port = silent.localPort)) })
            val ms = (System.nanoTime() - from) / 1_000_000
            println("silent server: $ms ms")
            assertTrue("$ms", ms in 9_000..12_000)
        }
    }
}
