// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import com.nubusoft.replayer.remote.RemoteConfigServer
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Against a small server of its own, for what a real one doesn't do when asked: LiveServerTest has the real one. Without Robolectric:
 * its TLS, which is Android's, gives no session to go on with when it is the server.
 */
class FtpTest {
    /**
     * Out of the way until the end of each test, and before [ftp] is made. Any Robolectric test before this one leaves it there, and as a
     * server it gives nothing to go on with in TLS 1.3, and tells the time of its sessions in seconds: new ones would look like the same.
     */
    private val conscryptAt = Security.getProviders().indexOfFirst { it.name == "Conscrypt" }
    private val conscrypt = Security.getProviders().getOrNull(conscryptAt)?.also { Security.removeProvider(it.name) }

    private val film = Random(2).nextBytes(3_000_000)
    private val made = RemoteConfigServer.certificate()
    private val ftp = Fake()
    @After fun stop() {
        ftp.close()
        conscrypt?.let { Security.insertProviderAt(it, conscryptAt + 1) }
    }

    /** One thread for each connection. [answers] go before what it would say. */
    private inner class Fake(certificate: Pair<PrivateKey, X509Certificate> = made) : AutoCloseable {
        private val welcome = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port get() = welcome.localPort
        val commands: MutableList<String> = Collections.synchronizedList(ArrayList())
        /** When the TLS session of each connection began: a session that goes on keeps its time. */
        val sessions: MutableSet<Long> = Collections.synchronizedSet(HashSet())
        @Volatile var answers = mapOf<String, String>()
        @Volatile var greeting = "220 secret words"
        @Volatile var features = "UTF8\r\n MLST type*;size*;"
        /** The next command gets no answer, nor do those after it on its connection. */
        @Volatile var asleep = false
        /** Its disks: so long until it says where it is, and what is in a folder. */
        @Volatile var waking = 0L to 0L
        /** What a data connection ends with. */
        @Volatile var ending = "226 ok"
        /** Said again every tenth of a second for as long as it is listened to, instead of [listing]. */
        @Volatile var endless: String? = null
        @Volatile var listing = "type=cdir; .\r\ntype=dir; Año 1\r\ntype=file;size=3000000; a.mkv\r\n"
        /** Of the data connections, when it isn't the same. */
        @Volatile var dataTls: SSLContext? = null
        @Volatile var version = "TLSv1.3"
        private val tls = context(certificate)
        private val sockets = Collections.synchronizedList(ArrayList<Socket>())

        init { thread(isDaemon = true) { runCatching { while (true) { val s = welcome.accept(); sockets += s; thread(isDaemon = true) { runCatching { talk(s) }.onFailure { leave(s) }; s.close() } } } } }

        /** Closing with something unread, as the client's half of a TLS refused at once, would reset the connection: it is told of the end, and heard out. */
        private fun leave(socket: Socket) = runCatching { socket.shutdownOutput(); while (socket.getInputStream().read() >= 0) Unit }

        fun context(with: Pair<PrivateKey, X509Certificate>): SSLContext = SSLContext.getInstance("TLS").apply {
            init(arrayOf(object : X509KeyManager {
                override fun getClientAliases(type: String?, issuers: Array<Principal>?) = null
                override fun chooseClientAlias(types: Array<String>?, issuers: Array<Principal>?, socket: Socket?) = null
                override fun getServerAliases(type: String?, issuers: Array<Principal>?) = arrayOf("a")
                override fun chooseServerAlias(type: String?, issuers: Array<Principal>?, socket: Socket?) = if (type?.startsWith("EC") == true) "a" else null
                override fun getCertificateChain(alias: String?) = arrayOf(with.second)
                override fun getPrivateKey(alias: String?) = with.first
            }), null, null)
        }

        private fun secured(socket: Socket, with: SSLContext, closes: Boolean = true) =
            (with.socketFactory.createSocket(socket, "127.0.0.1", socket.port, closes) as SSLSocket).apply { useClientMode = false; enabledProtocols = arrayOf(version); startHandshake(); sessions += session.creationTime }

        private fun talk(first: Socket) {
            var socket = first
            lateinit var data: ServerSocket
            var from = 0
            var private = false
            fun say(line: String) { socket.getOutputStream().run { write("$line\r\n".toByteArray()); flush() } }
            say(greeting)
            while (true) {
                val line = buildString { while (true) { val c = socket.getInputStream().read(); if (c < 0) return; if (c == 10) break; append(c.toChar()) } }.trimEnd('\r')
                if (asleep) { asleep = false; while (socket.getInputStream().read() >= 0) Unit; return }
                commands += line
                val command = line.substringBefore(' ')
                val argument = String(line.substringAfter(' ', "").toByteArray(Charsets.ISO_8859_1))
                (answers[line] ?: answers[command])?.let { if (it.isEmpty()) { socket.close(); return }; say(it) } ?: when (command) {
                    "AUTH" -> { say("234 ok"); socket = secured(socket, tls, closes = false) }
                    "USER" -> say("331 ok")
                    "PASS" -> say(if (argument == "pá" || argument == "anonymous") "230 ok" else "530 secret words")
                    "FEAT" -> say("211-these\r\n $features\r\n211 end")
                    "PROT" -> { private = argument == "P"; say("200 ok") }
                    "PWD" -> { Thread.sleep(waking.first); say("257 \"/home\" secret words") }
                    "CWD" -> say(if (argument.substringAfterLast('/') in listOf("home", "Año 1", "")) "250 ok" else "550 $argument: secret words")
                    "SIZE" -> say(if (argument == "/home/a.mkv") "213 ${film.size}" else "550 secret words")
                    "REST" -> { from = argument.toInt(); say("350 ok") }
                    "EPSV", "PASV" -> {
                        data = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
                        val p = data.localPort
                        // Another machine's address, which must not be followed.
                        say(if (command == "EPSV") "229 ok (|||$p|)" else "227 ok (192,0,2,1,${p / 256},${p % 256})")
                    }
                    "MLSD", "LIST", "RETR" -> {
                        val bytes = if (command == "RETR") film.copyOfRange(from, film.size) else listing.toByteArray()
                        from = 0
                        val plain = data.accept().also { sockets += it }
                        data.close()
                        say("150 ok")
                        if (command != "RETR") Thread.sleep(waking.second)
                        say(runCatching { (if (private) secured(plain, dataTls ?: tls) else plain).use { s -> s.getOutputStream().run { endless?.takeIf { command != "RETR" }?.let { while (true) { write(it.toByteArray()); flush(); Thread.sleep(100) } } ?: write(bytes) } } }.fold({ ending }, { "426 secret words" }))
                    }
                    else -> say("200 ok")
                }
            }
        }

        fun hangUp() = synchronized(sockets) { sockets.forEach { it.close() }; sockets.clear() }
        override fun close() { welcome.close(); hangUp() }
    }

    private val plain get() = NetworkServer(Protocol.FTP, "127.0.0.1", port = ftp.port, user = "má", password = "pá")
    private val secure get() = plain.copy(protocol = Protocol.FTPS, trusted = ServerTrust.fingerprint(made.second.encoded))
    private val a = listOf(FileName("a.mkv"))
    private fun reason(call: () -> Unit) = assertThrows(NetworkFailure::class.java) { call() }.also { assertEquals(it.reason.name to null, it.message to it.cause) }.reason
    private fun List<ServerEntry>.said() = map { "${it.name.text} ${it.folder} ${it.size}" }
    private fun ServerRead.bytes(count: Int) = use { r -> ByteArray(count).also { var n = 0; while (n < count) n += r.read(it, n, count - n).also { got -> check(got > 0) } } }
    private fun count(command: String) = synchronized(ftp.commands) { ftp.commands.count { it.substringBefore(' ') == command } }

    @Test fun `lists a folder and reads any stretch of a file`() {
        for (server in listOf(plain, secure)) openFor(server).use { files ->
            assertEquals(listOf("Año 1 true null", "a.mkv false 3000000"), files.list(emptyList(), 100).said())
            assertEquals(1, files.list(listOf(FileName("Año 1")), 1).size)
            assertArrayEquals(film, files.read(a, 0, null).bytes(film.size))
            assertArrayEquals(film.copyOfRange(1000, 251_000), files.read(a, 1000, 250_000).bytes(250_000))
            assertEquals(-1, files.read(a, film.size.toLong(), null).use { it.read(ByteArray(9), 0, 9) })
            files.read(a, film.size - 5L, 8_000_000).use { r -> assertEquals(5, r.read(ByteArray(9), 0, 9)); assertEquals(-1, r.read(ByteArray(9), 0, 9)) }
        }
    }
    private fun openFor(server: NetworkServer) = server.protocol.open(server)

    /** A seek costs a data connection, not a sign-in; two files at once, one sign-in each. */
    @Test fun `a sign-in is kept for the next file, and another made when the server closed it`() {
        openFtp(plain).use { files ->
            repeat(10) { assertArrayEquals(film.copyOfRange(it * 1000, it * 1000 + 10), files.read(a, it * 1000L, null).bytes(10)) }
            assertEquals(1, count("USER"))
            files.read(a, 0, null).use { files.list(emptyList(), 10) }
            assertEquals(2, count("USER"))
            ftp.hangUp()
            assertEquals(2, files.list(emptyList(), 10).size)
            assertEquals(3, count("USER"))
        }
    }

    /** F132: many servers refuse a data connection that doesn't go on with the session of the commands. */
    @Test fun `data connections go on with the TLS session of their sign-in`() {
        for (version in listOf("TLSv1.2", "TLSv1.3")) {
            ftp.version = version
            ftp.sessions.clear()
            openFtps(secure).use { files -> repeat(5) { files.read(a, 1000L * it, null).bytes(10) } }
            assertEquals(version, 1, ftp.sessions.size)
        }
        assertEquals(listOf(2, 2), listOf("PBSZ 0", "PROT P").map { said -> ftp.commands.count { it == said } })
    }

    /** F132, B912 */
    @Test fun `an unknown certificate asks first, and a wrong one is refused, before anything is sent`() {
        val asks = assertThrows(UntrustedServer::class.java) { openFtps(secure.copy(trusted = null)) }
        assertEquals("TLS" to ServerTrust.fingerprint(made.second.encoded), asks.kind to asks.fingerprint)
        val other = ServerTrust.fingerprint(RemoteConfigServer.certificate().second.encoded)
        assertEquals(FailureReason.CHANGED, reason { openFtps(secure.copy(trusted = other)) })
        assertEquals(setOf("AUTH TLS"), ftp.commands.toSet())
    }

    /** F132: with the device's authorities the host's name counts too. */
    @Test fun `a known certificate needs nothing with the host's name, and asks with another`() {
        fun known(c: X509Certificate) = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("a", c) }
        assertThrows(UntrustedServer::class.java) { openFtps(secure.copy(trusted = null), known(made.second)) }
        val named = named("127.0.0.1")
        Fake(named).use {
            openFtps(secure.copy(port = it.port, trusted = null), known(named.second)).close()
            assertThrows(UntrustedServer::class.java) { openFtps(secure.copy(host = "localhost", port = it.port, trusted = null), known(named.second)) }
        }
    }

    private fun named(address: String): Pair<PrivateKey, X509Certificate> {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val name = X500Name("CN=x")
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(now - 60_000), Date(now + 3_600_000), name, keys.public)
            .addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.iPAddress, address)))
        return keys.private to JcaX509CertificateConverter().getCertificate(builder.build(JcaContentSignerBuilder("SHA256withECDSA").build(keys.private)))
    }

    /** F132: whoever answers the data connection has to be the server of the commands. */
    @Test fun `a data connection with another certificate is refused`() {
        openFtps(secure).use { files ->
            ftp.dataTls = ftp.context(RemoteConfigServer.certificate())
            assertEquals(FailureReason.CHANGED, reason { files.read(a, 0, null) })
            assertEquals(FailureReason.CHANGED, reason { files.list(emptyList(), 10) })
        }
    }

    /** F132: no TLS for the commands or for the data is no FTPS. The password isn't sent without the first. */
    @Test fun `a server that would leave something unprotected is refused`() {
        ftp.version = "TLSv1.1"
        assertEquals(FailureReason.PROTOCOL, reason { openFtps(secure) })
        ftp.commands.clear()
        ftp.answers = mapOf("AUTH" to "502 secret words")
        assertEquals(FailureReason.PROTOCOL, reason { openFtps(secure) })
        assertEquals(listOf("AUTH TLS"), ftp.commands)
        ftp.answers = mapOf("PROT" to "536 secret words")
        assertEquals(FailureReason.PROTOCOL, reason { openFtps(secure) })
    }

    @Test fun `without EPSV it asks PASV, and goes to the server whatever address that gives`() {
        ftp.answers = mapOf("EPSV" to "500 no")
        openFtp(plain).use { assertEquals(2, it.list(emptyList(), 10).size) }
        assertEquals(1, count("PASV"))
    }

    @Test fun `without MLSD it reads LIST`() {
        ftp.features = "SIZE"
        ftp.listing = "total 8\r\n-rw-r--r--   1 u g 5368709120 Jan  1  2020 a.mkv\r\n"
        openFtp(plain).use { assertEquals(listOf("a.mkv false 5368709120"), it.list(emptyList(), 10).said()) }
        assertEquals(1, count("LIST"))
        assertEquals(0, count("OPTS"))
    }

    @Test fun `a server whose FEAT is one line signs in`() {
        ftp.answers = mapOf("FEAT" to "211 no features")
        ftp.listing = "-rw-r--r--   1 u g 5 Jan  1  2020 a.mkv\r\n"
        openFtp(plain).use { assertEquals(listOf("a.mkv false 5"), it.list(emptyList(), 10).said()) }
        assertEquals(1, count("LIST"))
    }

    /** F137 */
    @Test fun `a folder refused once its listing began is one that can't be seen`() {
        ftp.listing = ""
        ftp.ending = "550 secret words"
        openFtp(plain).use { files ->
            assertEquals(FailureReason.DENIED, reason { files.list(emptyList(), 10) })
            ftp.ending = "226 ok"
            assertEquals("the sign-in is still good", emptyList<String>(), files.list(emptyList(), 10).said())
        }
        assertEquals(1, count("USER"))
    }

    /** F136 */
    @Test fun `a server that says nothing the second time is signed in to again`() {
        val nas = plain
        val connections = Connections { it, wait -> openFtp(it, wait) }
        assertEquals(2, connections.list(nas, emptyList()).size)
        for (what in listOf({ connections.list(nas, emptyList()).size }, { connections.read(nas, a, 0, 10).use { it.size } })) {
            ftp.asleep = true
            val began = System.nanoTime()
            what()
            assertEquals(2.0, (System.nanoTime() - began) / 1e9, 1.0)
        }
        assertEquals(3, count("USER"))
        connections.closeAll()
    }

    /** F136 */
    @Test fun `a server whose disks were asleep is waited for, and one that never says anything for 30 s`() {
        ftp.waking = 12_000L to 17_000L
        for (server in listOf(plain, secure)) openFor(server).use { assertEquals(2, it.list(emptyList(), 100).size) }
        ftp.waking = 0L to 60_000L
        openFtp(plain).use { files ->
            val began = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 100) })
            assertEquals(30.0, (System.nanoTime() - began) / 1e9, 2.0)
        }
        // The look at the starting folder is inside them.
        ftp.waking = 12_000L to 60_000L
        val began = System.nanoTime()
        assertEquals(FailureReason.UNREACHABLE, reason { plain.check() })
        assertEquals(30.0, (System.nanoTime() - began) / 1e9, 2.0)
    }

    /** F136 */
    @Test fun `a listing that goes on with nothing to show ends in 15 s`() {
        ftp.endless = "type=OS.unix=slink:/x; l\r\ntype=file; .a.mkv\r\ntype=dir; .b\r\n"
        openFtp(plain).use { files ->
            val began = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 10_000) })
            assertEquals(15.0, (System.nanoTime() - began) / 1e9, 2.0)
        }
    }

    /** F136 */
    @Test fun `a listing with files goes on, whether they are shown or not, past 15 s`() {
        ftp.endless = "type=file; a.jpg\r\ntype=OS.unix=slink:/x; l\r\n"
        openFtp(plain).use { files ->
            val began = System.nanoTime()
            assertEquals(180, files.list(emptyList(), 180).size)
            assertTrue((System.nanoTime() - began) / 1e9 > 17)
        }
    }

    /** F135 */
    @Test fun `a line without end, a listing without end and a reply without end are cut`() {
        ftp.listing = "type=file; " + "x".repeat(3_000_000) + "\r\ntype=file; a.mkv\r\n"
        openFtp(plain).use { assertEquals("the long line is left out", listOf("a.mkv false null"), it.list(emptyList(), 10).said()) }
        ftp.listing = "type=OS.unix=slink:/x; l\r\n".repeat(2_700_000)
        openFtp(plain).use { files -> assertEquals("only what is left out", FailureReason.TOO_LARGE, reason { files.list(emptyList(), 10) }) }
        ftp.listing = "type=file; a.mkv\r\n".repeat(400_000)
        openFtp(plain).use { files -> assertEquals("B915: what is kept", FailureReason.TOO_LARGE, reason { files.list(emptyList(), Int.MAX_VALUE) }) }
        ftp.answers = mapOf("SYST" to "x", "NOOP" to "200-" + "x".repeat(400_000), "FEAT" to "211-" + "x".repeat(400_000))
        assertEquals(FailureReason.OTHER, reason { openFtp(plain) })
    }

    @Test fun `the starting folder is the server's own, one below it, or one from the root`() {
        openFtp(plain).close()
        assertEquals(0, count("CWD"))
        openFtp(plain.copy(path = "Año 1")).close()
        openFtp(plain.copy(path = "/Año 1/")).close()
        assertEquals(listOf("CWD Año 1", "CWD /Año 1"), ftp.commands.filter { it.startsWith("CWD") }.map { String(it.toByteArray(Charsets.ISO_8859_1)) })
    }

    @Test fun `without a user it signs in as anonymous`() {
        openFtp(plain.copy(user = "", password = "")).close()
        assertTrue("USER anonymous" in ftp.commands)
    }

    /** F134 */
    @Test fun `each failure has its reason, never the server's words`() {
        assertEquals(FailureReason.SIGNIN, reason { openFtp(plain.copy(password = "no")) })
        assertEquals(FailureReason.PATH, reason { openFtp(plain.copy(path = "no")) })
        openFtp(plain).use { files ->
            assertEquals(FailureReason.PATH, reason { files.list(listOf(FileName("no")), 10) })
            assertEquals(FailureReason.PATH, reason { files.read(listOf(FileName("no.mkv")), 0, null) })
            for ((said, why) in listOf(
                "RETR" to "550 a.mkv: Permission denied" to FailureReason.DENIED, "RETR" to "451 secret words" to FailureReason.OTHER,
                "MLSD" to "550 secret words" to FailureReason.DENIED, "CWD" to "" to FailureReason.UNREACHABLE,
                "SIZE" to "213 words" to FailureReason.OTHER, "EPSV" to "229 words" to FailureReason.OTHER, "SIZE" to "words" to FailureReason.OTHER,
            )) {
                ftp.answers = mapOf(said)
                assertEquals("$said", why, reason { if (said.first in setOf("RETR", "SIZE")) files.read(a, 0, null) else files.list(emptyList(), 10) })
            }
            ftp.answers = emptyMap()
            assertEquals(2, files.list(emptyList(), 10).size)
        }
        ftp.greeting = "421 secret words"
        assertEquals(FailureReason.UNREACHABLE, reason { openFtp(plain) })
        ftp.greeting = "SSH-2.0-x"
        assertEquals(FailureReason.OTHER, reason { openFtp(plain) })
        val port = ftp.port
        ftp.close()
        assertEquals(FailureReason.UNREACHABLE, reason { openFtp(plain.copy(port = port)) })
    }

    /** A line's end in a name would be a command of its own. */
    @Test fun `a name that can't be a file's is never sent`() {
        openFtp(plain).use { files ->
            for (name in listOf("a\r\nDELE a.mkv", "..", "a/b")) assertEquals(FailureReason.PATH, reason { files.read(listOf(FileName(name)), 0, null) })
        }
        assertEquals(0, count("SIZE") + count("DELE"))
    }

    @Test fun `closing ends a read that waits, and nothing opens after`() {
        val silent = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val files = openFtp(plain)
        // It says yes and then sends nothing.
        ftp.answers = mapOf("EPSV" to "229 ok (|||${silent.localPort}|)", "RETR" to "150 ok")
        val read = files.read(a, 0, null)
        thread { Thread.sleep(200); files.close() }
        assertEquals(FailureReason.UNREACHABLE, reason { read.read(ByteArray(9), 0, 9) })
        read.close()
        assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 10) })
        silent.close()
    }

    /** F136: in all, however much it goes on saying. */
    @Test fun `a server that never finishes its greeting is left at 10 s`() {
        val welcome = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { runCatching { welcome.accept().use { while (true) { it.getOutputStream().write("220-x\r\n".toByteArray()); Thread.sleep(100) } } } }
        val from = System.nanoTime()
        assertEquals(FailureReason.UNREACHABLE, reason { openFtp(plain.copy(port = welcome.localPort)) })
        assertTrue((System.nanoTime() - from) / 1_000_000 in 9_000..12_000)
        welcome.close()
    }

    /** RFC 3659, F135 */
    @Test fun `the lines of MLSD`() {
        val names = listOf("Type=file;Size=5368709120;Modify=20200101000000; a; b=c.mkv", "type=DIR;perm=el; Año", "type=file; x", "type=file;size=-3; y", "type=file;size=z; z")
        assertEquals(listOf("a; b=c.mkv false 5368709120", "Año true null", "x false null", "y false null", "z false null"), names.map { parseFacts(it.latin())!! }.said())
        // The date of change, in UTC (F120); one written wrong is none.
        assertEquals(listOf(1577836800L, 1577836801L, null, null), listOf("20200101000000", "20200101000001.123", "2020", "x").map { parseFacts("type=file;modify=$it; a")!!.changed })
        for (line in listOf("type=cdir; /home", "type=pdir; ..", "type=dir; .", "type=OS.unix=slink:/x; l", "size=3; n", "type=file;", "type=file; ", "", "x")) assertNull(line, parseFacts(line))
        // Bytes that aren't valid text come out as they were.
        assertArrayEquals(byteArrayOf(-15, 46, 65), parseFacts("type=file; " + String(byteArrayOf(-15, 46, 65), Charsets.ISO_8859_1))!!.name.bytes())
    }

    @Test fun `the lines of LIST, as Unix and as Windows`() {
        val unix = listOf("total 12", "drwxr-xr-x    3 1000     users        4096 Dec 24 10:02 Año nuevo", "-rw-r--r--    1 0        0        5368709120 Jan 01  2020  a  b.mkv",
            "lrwxrwxrwx    1 0 0 3 Jan 01  2020 l -> x", "drwxr-xr-x 2 0 0 0 Jan 01  2020 ..", "nonsense")
        assertEquals(listOf("Año nuevo true null", " a  b.mkv false 5368709120"), listParser().let { p -> unix.mapNotNull { p(it.latin()) } }.said())
        // The same day, with its time while it is recent and without it months later.
        val now = java.time.LocalDate.now()
        val day = now.format(java.time.format.DateTimeFormatter.ofPattern("MMM dd", java.util.Locale.US))
        val dates = listOf("$day 00:01", "$day  ${now.year}").map { listParser()("-rw-r--r--    1 0        0        5 $it a.mkv")!!.changed }
        assertEquals(List(2) { now.toEpochDay() * 86_400 }, dates)
        val windows = listOf("12-24-26  10:02AM       <DIR>          Movies", "12-24-26  10:02AM           5368709120 a b.mkv")
        assertEquals(listOf("Movies true null", "a b.mkv false 5368709120"), listParser().let { p -> windows.mapNotNull { p(it) } }.said())
    }

    /** As the lines come from the connection: a character for each byte. */
    private fun String.latin() = String(toByteArray(), Charsets.ISO_8859_1)

    /** F134 */
    @Test fun `each code of the server has its reason`() {
        val codes = mapOf(530 to FailureReason.SIGNIN, 421 to FailureReason.UNREACHABLE, 425 to FailureReason.UNREACHABLE, 550 to FailureReason.PATH, 553 to FailureReason.PATH, 502 to FailureReason.OTHER, 0 to FailureReason.OTHER)
        for ((code, why) in codes) assertEquals("$code", why, reasonOf(code, "$code x"))
        for (words in listOf("a: Permission denied.", "Access is denied.", "Operation not permitted")) assertEquals(words, FailureReason.DENIED, reasonOf(550, "550 $words"))
    }
}
