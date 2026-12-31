// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.net

import fi.iki.elonen.NanoHTTPD
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL

/** F6: a key is sent only to the host it was given for, over https. */
class RedirectTest {
    private class Asked(val method: String, val host: String, val path: String, val key: String?, val form: String?)

    private val asked = mutableListOf<Asked>()
    /** "localhost" and "127.0.0.1" reach the same server and are two hosts. */
    private val server = object : NanoHTTPD("127.0.0.1", 0) {
        override fun serve(session: IHTTPSession): Response {
            val body = HashMap<String, String>()
            if (session.method == Method.POST) session.parseBody(body)
            asked += Asked(session.method.name, session.headers.getValue("host").substringBefore(':'), session.uri, session.headers["x-api-key"], session.parms["link"])
            val to = when (session.uri) {
                "/same", "/same307" -> "/end"
                "/other" -> "http://127.0.0.1:$listeningPort/end"
                "/loop" -> "/loop"
                else -> return newFixedLengthResponse("done")
            }
            val status = if (session.uri == "/same307") 307 else 302
            return newFixedLengthResponse(object : Response.IStatus {
                override fun getDescription() = "$status Moved"
                override fun getRequestStatus() = status
            }, MIME_PLAINTEXT, "").apply { addHeader("Location", to) }
        }
    }

    @Before fun start() = server.start()
    @After fun stop() = server.stop()

    private fun ask(path: String, keyed: Boolean, form: Map<String, String>? = null): String {
        val out = ByteArrayOutputStream()
        httpRequest("http://localhost:${server.listeningPort}$path", out, 100, mapOf("X-Api-Key" to "k"), noProxy = true, allowHttp = true, form = form, keyed = keyed)
        return out.toString()
    }

    @Test fun aKeyFollowsARedirectWithinItsHost() {
        assertEquals("done", ask("/same", keyed = true))
        assertEquals(listOf("/same" to "k", "/end" to "k"), asked.map { it.path to it.key })
    }

    @Test fun aKeyNeverReachesAnotherHost() {
        val e = assertThrows(IOException::class.java) { ask("/other", keyed = true) }
        assertEquals(listOf("localhost"), asked.map { it.host })
        assertFalse(e.message!!, "127.0.0.1" in e.message!!)
    }

    @Test fun withoutAKeyAnotherHostIsFollowed() {
        assertEquals("done", ask("/other", keyed = false))
        assertEquals(listOf("localhost", "127.0.0.1"), asked.map { it.host })
    }

    @Test fun aFormIsSentAgainOnlyWhenTheAnswerAsksForIt() {
        ask("/same307", keyed = true, form = mapOf("link" to "a"))
        ask("/same", keyed = true, form = mapOf("link" to "a"))
        assertEquals(listOf("POST" to "a", "POST" to "a", "POST" to "a", "GET" to null), asked.map { it.method to it.form })
    }

    /** F52: read off the socket, since a server may tidy what it hands on. */
    @Test fun aPathIsSentAsWritten() {
        val path = "//a//b%20c/%252e%252e/%c3%B1/api?q=a%2Fb"
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { socket ->
            val line = java.util.concurrent.CompletableFuture.supplyAsync {
                socket.accept().use { c ->
                    val lines = c.getInputStream().bufferedReader()
                    val first = lines.readLine()
                    while (lines.readLine().isNotEmpty()) Unit
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    first
                }
            }
            assertEquals(200, httpRequest("http://127.0.0.1:${socket.localPort}$path", ByteArrayOutputStream(), 100, noProxy = true, allowHttp = true))
            assertEquals("GET $path HTTP/1.1", line.get(5, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test fun aLoopEnds() {
        assertThrows(IOException::class.java) { ask("/loop", keyed = false) }
        assertEquals(6, asked.size)
    }

    @Test fun neverFromHttpsToHttp() {
        val from = URL("https://api.test/a?token=k")
        for (keyed in listOf(true, false)) for (to in listOf("http://api.test/b", "http://other.test/", "ftp://api.test/")) {
            assertThrows("$to $keyed", IOException::class.java) { redirected(from, to, keyed) }
        }
        assertEquals("https://api.test/b", redirected(from, "/b", keyed = true).toString())
        assertEquals("https://API.test/b", redirected(from, "https://API.test/b", keyed = true).toString())
        assertThrows(IOException::class.java) { redirected(from, "https://api.test.evil.test/", keyed = true) }
        assertThrows(IOException::class.java) { redirected(from, "//other.test/b", keyed = true) }
        // F6: another port is another server.
        assertThrows(IOException::class.java) { redirected(from, "https://api.test:8443/b", keyed = true) }
        assertEquals("https://api.test:443/b", redirected(from, "https://api.test:443/b", keyed = true).toString())
    }

    /** F175 */
    @Test fun nothingSaysWhereItFailed() {
        val out = ByteArrayOutputStream()
        val e = assertThrows(TooLargeException::class.java) { httpRequest("http://localhost:${server.listeningPort}/s3cret", out, 1, noProxy = true, allowHttp = true) }
        assertFalse(e.message!!, "localhost" in e.message!! || "s3cret" in e.message!!)
    }

    @Test fun onlyWhereItMayGoIsConnectedTo() {
        val out = ByteArrayOutputStream()
        assertThrows(IOException::class.java) { httpRequest("http://localhost:${server.listeningPort}/other", out, 100, noProxy = true, allowHttp = true, mayReach = { it != "127.0.0.1" }) }
        assertEquals(listOf("localhost"), asked.map { it.host })
    }

    @Test fun theHomeNetworkIsKnownByItsAddresses() {
        for (home in listOf("192.168.1.1", "10.0.0.1", "172.16.0.1", "172.31.255.255", "127.0.0.1", "127.9.9.9", "169.254.169.254", "0.0.0.0", "[::1]", "[::]", "[fe80::1]", "[fd12::1]", "[fc00::1]", "[::ffff:192.168.1.1]", "localhost"))
            assertTrue(home, isAtHome(home))
        for (out in listOf("192.0.2.1", "172.32.0.1", "11.0.0.1", "8.8.8.8", "100.64.0.1", "100.127.255.254", "[2001:db8::1]", "[fe00::1]", "", "nowhere.invalid")) assertFalse(out, isAtHome(out))
    }
}
