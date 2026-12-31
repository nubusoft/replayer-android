// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.app.Application
import com.nubusoft.replayer.remote.RemoteConfigServer
import fi.iki.elonen.NanoHTTPD
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyStore
import kotlin.random.Random
import java.net.InetAddress
import java.net.ServerSocket

/** Against a small https server of its own: an answer of Nextcloud's, and what else can come. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class WebDavTest {
    private val made = RemoteConfigServer.certificate()
    private val film = Random(2).nextBytes(400_000)
    private val requests = ArrayList<String>()
    /** Instead of the usual answer. */
    private var answer: ((NanoHTTPD.IHTTPSession) -> NanoHTTPD.Response?) = { null }

    private inner class Dav : NanoHTTPD("127.0.0.1", 0) {
        override fun serve(session: IHTTPSession): Response {
            synchronized(requests) { requests += "${session.method} ${session.uri} ${session.headers["depth"] ?: session.headers["range"]} ${session.headers["authorization"]}" }
            session.inputStream.skip(session.headers["content-length"]?.toLong() ?: 0)
            answer(session)?.let { return it }
            if (session.headers["authorization"] != "Basic bcOhOnA=") return said(401, "")
            if (session.uri == "/dav/Mis vídeos/a.mkv" && session.method == Method.GET) {
                val (from, to) = session.headers.getValue("range").removePrefix("bytes=").split('-').let { it[0].toInt() to (it[1].toIntOrNull() ?: film.lastIndex) }
                if (from >= film.size) return said(416, "").apply { addHeader("Content-Range", "bytes */${film.size}") }
                val part = film.copyOfRange(from, minOf(to, film.lastIndex) + 1)
                return newFixedLengthResponse(status(206), "video/x-matroska", part.inputStream(), part.size.toLong()).apply { addHeader("Content-Range", "bytes $from-${from + part.size - 1}/${film.size}") }
            }
            if (session.uri != "/dav/Mis vídeos/") return said(404, "<html>secret words of the server</html>")
            return said(207, if (session.headers["depth"] == "0") multi(SELF) else multi(SELF + INSIDE))
        }
    }

    private fun status(code: Int) = object : NanoHTTPD.Response.IStatus {
        override fun getDescription() = "$code x"
        override fun getRequestStatus() = code
    }
    private fun said(code: Int, body: String) = NanoHTTPD.newFixedLengthResponse(status(code), "application/xml", body)
    private fun multi(inside: String) = """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">$inside</d:multistatus>"""

    private val dav = Dav().apply { makeSecure(RemoteConfigServer.sslServerSocketFactory(made), null); start(5_000, true) }
    @After fun stop() = dav.stop()

    private val server get() = NetworkServer(Protocol.WEBDAV, "127.0.0.1", port = dav.listeningPort, path = "/dav/Mis vídeos", user = "má", password = "p", trusted = ServerTrust.fingerprint(made.second.encoded))
    private fun reason(call: () -> Unit) = assertThrows(NetworkFailure::class.java) { call() }.reason

    /** F132: signed in from the first request, and Depth 1 to list. */
    @Test fun `lists a folder`() {
        openWebDav(server).use { files ->
            val listed = files.list(emptyList(), 100)
            assertEquals(listOf("Año 1:2 true null", "a.mkv false 400000", "100%.mp3 false null"), listed.map { "${it.name.text} ${it.folder} ${it.size}" })
            assertEquals(listOf(null, 1577836800L, null), listed.map { it.changed })
            assertEquals(2, files.list(emptyList(), 2).size)
        }
        assertEquals("PROPFIND /dav/Mis vídeos/ 0 Basic bcOhOnA=", requests[0])
        assertEquals("PROPFIND /dav/Mis vídeos/ 1 Basic bcOhOnA=", requests[1])
    }

    /** F136 */
    @Test fun `a server that says nothing the second time is connected to again`() {
        val nas = server
        var opened = 0
        val connections = Connections(quietMs = 500) { server, wait -> opened++; openWebDav(server, wait) }
        assertEquals(3, connections.list(nas, emptyList()).size)
        val asleep = java.util.concurrent.CountDownLatch(1)
        val asked = java.util.concurrent.atomic.AtomicInteger()
        answer = { if (asked.getAndIncrement() == 0) asleep.await(); null }
        val began = System.nanoTime()
        assertEquals(3, connections.list(nas, emptyList()).size)
        assertEquals(2, opened)
        assertEquals(1.0, (System.nanoTime() - began) / 1e9, 0.7)
        asked.set(0)
        assertEquals(film.size.toLong(), connections.read(nas, listOf(FileName("a.mkv")), 0, 10).use { it.size })
        assertEquals(3, opened)
        asleep.countDown()
        connections.closeAll()
    }

    /** [part], ten times a second, for as long as it is listened to. */
    private fun endless(part: String): (NanoHTTPD.IHTTPSession) -> NanoHTTPD.Response? = {
        val start = multi("|").substringBefore('|').toByteArray()
        var sent = 0
        NanoHTTPD.newChunkedResponse(status(207), "application/xml", object : java.io.InputStream() {
            override fun read() = error("in parts")
            override fun read(to: ByteArray, at: Int, most: Int): Int { val some = if (sent++ == 0) start else part.toByteArray().also { Thread.sleep(100) }; some.copyInto(to, at); return some.size }
        })
    }

    /** F136: it is taken once it has the connection, as the sign-in goes with what is asked first. */
    @Test fun `a server whose disks were asleep is waited for, and one that never says anything for 30 s`() {
        answer = { Thread.sleep(if (it.headers["depth"] == "0") 12_000 else 17_000); null }
        openWebDav(server).use { files ->
            assertEquals(3, files.list(emptyList(), 100).size)
            answer = { Thread.sleep(60_000); null }
            val began = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 100) })
            assertEquals(30.0, (System.nanoTime() - began) / 1e9, 2.0)
        }
        // Without the connection it is 10 s, as ever.
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { silent ->
            val began = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { openWebDav(server.copy(port = silent.localPort)) })
            assertEquals(10.0, (System.nanoTime() - began) / 1e9, 1.5)
        }
    }

    /** F136: once it has begun, 15 s without anything are the end, as ever. */
    @Test fun `a listing that stops halfway ends in 15 s`() {
        openWebDav(server).use { files ->
            val some = (multi("|").substringBefore('|') + SELF + "<d:response><d:href>/dav/Mis%20v%C3%ADdeos/a.mkv</d:href></d:response>".repeat(2) + " ".repeat(20_000)).toByteArray()
            var sent = false
            answer = { NanoHTTPD.newChunkedResponse(status(207), "application/xml", object : java.io.InputStream() {
                override fun read() = error("in parts")
                override fun read(to: ByteArray, at: Int, most: Int): Int { if (sent) Thread.sleep(60_000); sent = true; val n = minOf(most, some.size); some.copyInto(to, at, 0, n); return n }
            }) }
            val began = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 100) })
            assertEquals(15.0, (System.nanoTime() - began) / 1e9, 2.0)
        }
    }

    /** F136 */
    @Test fun `a listing that goes on with nothing to show ends in 15 s`() {
        openWebDav(server).use { files ->
            // Itself, and a file that is left out.
            answer = endless("$SELF<d:response><d:href>/dav/Mis%20v%C3%ADdeos/.a.mkv</d:href></d:response>")
            val began = System.nanoTime()
            assertEquals(FailureReason.UNREACHABLE, reason { files.list(emptyList(), 10_000) })
            assertEquals(15.0, (System.nanoTime() - began) / 1e9, 2.0)
        }
    }

    /** F136 */
    @Test fun `a listing with files goes on, whether they are shown or not, past 15 s`() {
        openWebDav(server).use { files ->
            answer = endless("<d:response><d:href>/dav/Mis%20v%C3%ADdeos/a.jpg</d:href></d:response>")
            val began = System.nanoTime()
            assertEquals(180, files.list(emptyList(), 180).size)
            assertTrue((System.nanoTime() - began) / 1e9 > 17)
        }
    }

    /** F135 */
    @Test fun `an entry without end is a failure, and a long listing isn't`() {
        val one = { name: String -> "<d:response><d:href>$name</d:href></d:response>" }
        openWebDav(server).use { files ->
            answer = { said(207, multi(SELF + one("/dav/Mis%20v%C3%ADdeos/" + "x".repeat(400_000)))) }
            assertEquals(FailureReason.OTHER, reason { files.list(emptyList(), 10) })
            answer = { said(207, multi(SELF + (1..9_000).joinToString("") { one("/dav/Mis%20v%C3%ADdeos/${"x".repeat(100)}$it") })) }
            assertEquals(9_000, files.list(emptyList(), 10_000).size)
            // B915: what they take in memory
            answer = { said(207, multi(SELF + one("/dav/Mis%20v%C3%ADdeos/a.mkv").repeat(400_000))) }
            assertEquals(FailureReason.TOO_LARGE, reason { files.list(emptyList(), Int.MAX_VALUE - 1) })
        }
    }

    @Test fun `reads any stretch of a file`() {
        openWebDav(server).use { files ->
            fun read(from: Long, length: Long?): ByteArray = files.read(listOf(FileName("a.mkv")), from, length).use { r ->
                assertEquals(film.size.toLong(), r.size)
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(50_000)
                while (true) { val n = r.read(buffer, 0, buffer.size); if (n < 0) break; out.write(buffer, 0, n) }
                out.toByteArray()
            }
            assertArrayEquals(film, read(0, null))
            assertArrayEquals(film.copyOfRange(1000, 251_000), read(1000, 250_000))
            assertArrayEquals(film.copyOfRange(399_000, 400_000), read(399_000, 8_000_000))
            assertEquals(0, read(400_000, null).size)
        }
    }

    /** F135 */
    @Test fun `a server that sends more than was asked gives no more, and one that sends another place is refused`() {
        openWebDav(server).use { files ->
            answer = { said(206, "x".repeat(500)).apply { addHeader("Content-Range", "bytes 0-499/5000") } }
            files.read(listOf(FileName("a.mkv")), 0, 100).use { assertEquals(100, it.read(ByteArray(1000), 0, 1000)); assertEquals(-1, it.read(ByteArray(1000), 0, 1000)) }
            assertEquals(FailureReason.OTHER, reason { files.read(listOf(FileName("a.mkv")), 200, 100) })
            // Without ranges, only from the start.
            answer = { said(200, "x".repeat(500)) }
            files.read(listOf(FileName("a.mkv")), 0, null).use { assertEquals(500, it.size) }
            assertEquals(FailureReason.OTHER, reason { files.read(listOf(FileName("a.mkv")), 200, null) })
        }
    }

    /** F138 */
    @Test fun `is asked for pieces, and one without ranges for the whole file again`() {
        val big = ByteArray(2_500_000) { (it / 7).toByte() }
        var ranges = true
        answer = { s ->
            if (s.method != NanoHTTPD.Method.GET) null
            else if (!ranges) NanoHTTPD.newFixedLengthResponse(status(200), "video/x-matroska", big.inputStream(), big.size.toLong())
            else s.headers.getValue("range").removePrefix("bytes=").split('-').map { it.toInt() }.let { (from, to) ->
                val part = big.copyOfRange(from, minOf(to + 1, big.size))
                NanoHTTPD.newFixedLengthResponse(status(206), "video/x-matroska", part.inputStream(), part.size.toLong()).apply { addHeader("Content-Range", "bytes $from-${from + part.size - 1}/${big.size}") }
            }
        }
        fun whole() = Connections().run {
            read(server, listOf(FileName("a.mkv")), 0, null).use { r ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(50_000)
                while (true) { val n = r.read(buffer, 0, buffer.size); if (n < 0) break; out.write(buffer, 0, n) }
                out.toByteArray()
            }.also { closeAll() }
        }
        assertArrayEquals(big, whole())
        assertEquals(listOf("bytes=0-1048575", "bytes=1048576-2097151", "bytes=2097152-2499999"), requests.filter { it.startsWith("GET") }.map { it.split(' ')[3] }.sorted().let { l -> l.sortedBy { it.removePrefix("bytes=").substringBefore('-').toInt() } })
        ranges = false
        requests.clear()
        assertArrayEquals(big, whole())
        assertEquals(2, requests.count { it.startsWith("GET") })
    }

    /** F134 */
    @Test fun `each failure has its reason, never the server's words`() {
        assertEquals(FailureReason.SIGNIN, reason { openWebDav(server.copy(password = "no")) })
        assertEquals(FailureReason.PATH, reason { openWebDav(server.copy(path = "no")) })
        for ((code, why) in listOf(403 to FailureReason.DENIED, 500 to FailureReason.OTHER, 503 to FailureReason.UNREACHABLE, 200 to FailureReason.OTHER)) {
            answer = { said(code, "secret words") }
            val e = assertThrows(NetworkFailure::class.java) { openWebDav(server) }
            assertEquals(why, e.reason)
            assertEquals(why.name to null, e.message to e.cause)
        }
        answer = { said(207, "not xml <") }
        assertEquals(FailureReason.OTHER, reason { openWebDav(server).use { it.list(emptyList(), 10) } })
        val port = dav.listeningPort
        dav.stop()
        assertEquals(FailureReason.UNREACHABLE, reason { openWebDav(server.copy(port = port)) })
    }

    /** F132: only https. */
    @Test fun `a server without TLS is refused`() {
        val plain = object : NanoHTTPD("127.0.0.1", 0) {}.apply { start(5_000, true) }
        try { assertEquals(FailureReason.PROTOCOL, reason { openWebDav(server.copy(port = plain.listeningPort)) }) } finally { plain.stop() }
        assertTrue(requests.isEmpty())
    }

    /** F132, B912 */
    @Test fun `an unknown certificate asks first, and another one later is refused, before anything is sent`() {
        val asks = assertThrows(UntrustedServer::class.java) { openWebDav(server.copy(trusted = null)) }
        assertEquals("TLS" to ServerTrust.fingerprint(made.second.encoded), asks.kind to asks.fingerprint)
        assertTrue(Regex("(?:[0-9A-F]{2}:){31}[0-9A-F]{2}").matches(asks.shown))
        val other = ServerTrust.fingerprint(RemoteConfigServer.certificate().second.encoded)
        assertEquals(FailureReason.CHANGED, reason { openWebDav(server.copy(trusted = other)) })
        assertTrue(requests.isEmpty())
    }

    /** F132: the device's authorities are not enough for a certificate of another host. */
    @Test fun `a known certificate of another name asks too`() {
        val known = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("a", made.second) }
        assertThrows(UntrustedServer::class.java) { openWebDav(server.copy(trusted = null), known) }
        assertTrue(requests.isEmpty())
    }

    /** F6 */
    @Test fun `a redirect goes on within the host and nowhere else`() {
        answer = { s -> if (s.uri == "/dav/Mis vídeos/") said(301, "").apply { addHeader("Location", "/new/") } else said(207, multi(SELF)) }
        openWebDav(server).close()
        assertEquals("PROPFIND /new/ 0 Basic bcOhOnA=", requests.last())
        for (away in listOf("https://localhost:${dav.listeningPort}/new/", "http://127.0.0.1:${dav.listeningPort}/new/")) {
            requests.clear()
            answer = { said(302, "").apply { addHeader("Location", away) } }
            assertEquals(FailureReason.OTHER, reason { openWebDav(server) })
            assertEquals(1, requests.size)
        }
    }

    @Test fun `without a user nothing is sent`() {
        answer = { said(207, multi(SELF)) }
        openWebDav(server.copy(user = "", password = "")).close()
        assertFalse("Basic" in requests.single())
    }

    private companion object {
        fun response(href: String, props: String) = "<d:response><d:href>$href</d:href><d:propstat><d:prop>$props</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        const val COLLECTION = "<d:resourcetype><d:collection/></d:resourcetype>"
        val SELF = response("/dav/Mis%20v%c3%addeos/", COLLECTION)
        val INSIDE = response("/dav/Mis%20v%c3%addeos/A%c3%b1o%201%3a2/", COLLECTION) +
            response("/dav/Mis%20v%c3%addeos/a.mkv", "<d:resourcetype/><d:getcontentlength>400000</d:getcontentlength><d:getlastmodified>Wed, 01 Jan 2020 00:00:00 GMT</d:getlastmodified>") +
            response("https://127.0.0.1/dav/Mis%20v%c3%addeos/100%25.mp3", "<d:resourcetype/><oc:getcontentlength>7</oc:getcontentlength><d:getlastmodified>yesterday</d:getlastmodified>") +
            response("/dav/Mis%20v%c3%addeos/bad%zz.mkv", "<d:resourcetype/>")
    }
}
