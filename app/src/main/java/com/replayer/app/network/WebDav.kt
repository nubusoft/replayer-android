// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.network

import android.util.Xml
import com.replayer.app.BuildConfig
import com.replayer.app.net.redirected
import okhttp3.Call
import okhttp3.ConnectionSpec
import okhttp3.Credentials
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import okio.AsyncTimeout
import okio.Timeout
import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

/** WebDAV over https (RFC 4918), Nextcloud's among them: PROPFIND to list, ranges to read. */
internal fun openWebDav(server: NetworkServer, wait: FirstAnswer = FirstAnswer()): ServerFiles = openWebDav(server, null, wait)

/** [authorities]: instead of the device's, for tests. */
internal fun openWebDav(server: NetworkServer, authorities: KeyStore?, wait: FirstAnswer = FirstAnswer()): ServerFiles = WebDav(server, authorities).apply {
    try { connect(wait) } catch (e: IOException) { close(); throw e }
}

private class WebDav(private val server: NetworkServer, authorities: KeyStore?) : ServerFiles {
    private val trust = ServerTrust(server.trusted, authorities)
    private val received = AtomicLong()
    override val heard get() = received.get()
    private val client = OkHttpClient.Builder()
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS)) // https alone, TLS 1.2 or later
        .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust.trustManager), null) }.socketFactory, trust.trustManager)
        .hostnameVerifier(trust.hostnameVerifier)
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS).readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .eventListener(object : EventListener() {
            override fun secureConnectEnd(call: Call, handshake: Handshake?) { received.incrementAndGet(); onConnected() }
            override fun responseHeadersStart(call: Call) { received.incrementAndGet() }
        })
        // Followed here: it would take the password along to any host.
        .followRedirects(false).followSslRedirects(false)
        .build()
    /** For what may have to wait for its disks: [Limit] ends it. */
    private val patient = client.newBuilder().readTimeout(FIRST_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    /** While it connects: the sign-in goes with the first thing asked, so it is the connection that is taken in time. */
    @Volatile private var onConnected: () -> Unit = {}
    private val login = if (server.user.isEmpty()) null else Credentials.basic(server.user, server.password, Charsets.UTF_8)

    /** Until it answers with a whole file: one without ranges has no pieces to give. */
    @Volatile override var parallel = true
        private set

    fun connect(wait: FirstAnswer) {
        val limit = Limit(wait.toConnect())
        onConnected = { limit.again(wait.left()) }
        val answer = safely(connecting = true) { limit.withTimeout { properties(url(emptyList(), folder = true), depth = 0, most = 1, limit, connecting = true) } }
        onConnected = {}
        if (answer.firstOrNull()?.folder == false) throw NetworkFailure(FailureReason.PATH)
    }

    override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer): List<ServerEntry> {
        val url = url(folder, folder = true)
        // Itself comes in the answer too.
        fun entry(p: Property) = if (p.path.size == url.names + 1) ServerEntry(FileName(p.path.last()), p.folder, p.size, p.changed) else null
        val limit = Limit(wait.left())
        var first = true
        return safely {
            limit.withTimeout {
                properties(url, depth = 1, most = most + 1, limit) { p, body ->
                    received.incrementAndGet()
                    val entry = entry(p) ?: return@properties
                    if (first) { first = false; limit.again(LIST_TIMEOUT_MS); body.timeout(LIST_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
                    // Once there is a file or a folder, only that last one counts, for each read.
                    if (entry.real) limit.exit()
                }
            }
        }.mapNotNull(::entry).take(most)
    }

    override fun read(file: List<FileName>, position: Long, length: Long?): ServerRead {
        val last = if (length == null) "" else (position + maxOf(length, 1) - 1).toString()
        val request = Request.Builder().url(url(file, folder = false)).header("Range", "bytes=$position-$last")
        val (response, call) = send(request)
        try {
            // `bytes 0-99/1234`, or `bytes */1234` when there is nothing from there on.
            val range = response.header("Content-Range")
            val size = range?.substringAfterLast('/')?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
            val from = range?.substringAfter(' ')?.substringBefore('-')?.trim()?.toLongOrNull()
            return when {
                response.code == 206 && size != null && from == position -> WebDavRead(call, response, size, length ?: (size - position), received)
                // The whole file: a server without ranges, which can only be read from its start.
                response.code == 200 && position == 0L && (response.body?.contentLength() ?: -1) >= 0 ->
                    WebDavRead(call, response, response.body!!.contentLength(), length ?: Long.MAX_VALUE, received).also { parallel = false }
                response.code == 416 && size != null -> WebDavRead(call, response, size, 0, received)
                // An empty file has no range to give.
                response.code == 416 && position == 0L -> WebDavRead(call, response, 0, 0, received)
                else -> throw NetworkFailure(reasonOf(response.code))
            }
        } catch (e: IOException) {
            response.close()
            throw e
        }
    }

    override fun close() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    private val HttpUrl.names get() = encodedPathSegments.count { it.isNotEmpty() }

    private fun url(below: List<FileName>, folder: Boolean): HttpUrl = HttpUrl.Builder().scheme("https").host(server.host).port(server.realPort).apply {
        for (part in server.folders.map(::FileName) + below) addEncodedPathSegment(escape(part.bytes()))
        // Without it, many servers answer with a redirect to the same place with it.
        if (folder) addPathSegment("")
    }.build()

    private fun properties(url: HttpUrl, depth: Int, most: Int, limit: Limit, connecting: Boolean = false, onEntry: (Property, body: Timeout) -> Unit = { _, _ -> }): List<Property> {
        val request = Request.Builder().url(url).header("Depth", "$depth").method("PROPFIND", ASKED.toRequestBody(XML))
        val (response, _) = send(request, connecting, limit)
        response.use {
            if (it.code != 207) throw NetworkFailure(reasonOf(it.code))
            val waits = it.body!!.source().timeout()
            return safely { Capped(it.body!!.byteStream(), MAX_ANSWER_BYTES, MAX_ENTRY_BYTES).let { answer -> parseProperties(answer, most, answer::again) { p -> onEntry(p, waits) } } }
        }
    }

    /** Sends the user's login to the server alone (F6): a redirect goes on only within the same host. */
    private fun send(request: Request.Builder, connecting: Boolean = false, limit: Limit? = null): Pair<Response, Call> {
        request.header("User-Agent", "replayer-android/${BuildConfig.VERSION_NAME}")
        login?.let { request.header("Authorization", it) }
        repeat(MAX_REDIRECTS + 1) {
            val call = (if (limit == null) client else patient).newCall(request.build())
            limit?.on(call)
            val response = safely(connecting) { call.execute() }
            val location = response.header("Location").takeIf { response.code in REDIRECTS } ?: return response to call
            response.close()
            val to = runCatching { redirected(call.request().url.toUrl(), location, keyed = true) }.getOrNull()?.toString()?.toHttpUrlOrNull()
            request.url(to ?: throw NetworkFailure(FailureReason.OTHER))
        }
        throw NetworkFailure(FailureReason.OTHER)
    }

    private fun <T> safely(connecting: Boolean = false, call: () -> T): T = trust.safely(connecting, call)

    private companion object {
        const val MAX_REDIRECTS = 5
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        /** Of one folder of some 200 000 files: a server could go on for ever (F135). */
        const val MAX_ANSWER_BYTES = 128L shl 20
        /** Of what it says of one file, of which three things are asked. */
        const val MAX_ENTRY_BYTES = 256L shl 10
        val XML = "application/xml; charset=utf-8".toMediaType()
        const val ASKED = """<?xml version="1.0" encoding="utf-8"?><propfind xmlns="DAV:"><prop><resourcetype/><getcontentlength/><getlastmodified/></prop></propfind>"""
    }
}

/** For the whole of what is asked, redirects included. */
private class Limit(ms: Long) : AsyncTimeout() {
    private var call: Call? = null
    private var over = false
    init { timeout(ms, TimeUnit.MILLISECONDS) }

    @Synchronized fun on(call: Call) { this.call = call; if (over) call.cancel() }
    @Synchronized override fun timedOut() { over = true; call?.cancel() }
}

/** What went wrong, without its words: they can hold the address. */
private fun <T> ServerTrust.safely(connecting: Boolean, call: () -> T): T = try {
    call()
} catch (e: NetworkFailure) {
    throw e
} catch (e: IOException) {
    // The first connection is where a server without a protocol of today's shows; later it is the connection that broke.
    throw refusal ?: NetworkFailure(if (connecting && e is SSLException) FailureReason.PROTOCOL else FailureReason.UNREACHABLE)
} catch (_: XmlPullParserException) {
    throw NetworkFailure(FailureReason.OTHER)
}

private fun reasonOf(status: Int) = when (status) {
    401 -> FailureReason.SIGNIN
    403 -> FailureReason.DENIED
    404, 409, 410 -> FailureReason.PATH
    502, 503, 504 -> FailureReason.UNREACHABLE
    else -> FailureReason.OTHER
}

/** [left]: what was asked, whatever length the server gives (F135). */
private class WebDavRead(private val call: Call, private val response: Response, override val size: Long, private var left: Long, private val received: AtomicLong) : ServerRead {
    private val body = response.body?.byteStream()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (left <= 0 || body == null) return -1
        val n = try { body.read(buffer, offset, minOf(length.toLong(), left).toInt()) } catch (_: IOException) { throw NetworkFailure(FailureReason.UNREACHABLE) }
        if (n > 0) { left -= n; received.addAndGet(n.toLong()) }
        return n
    }

    override fun close() {
        // First: closing a body still coming waits for the rest of it.
        if (left > 0) call.cancel()
        runCatching { response.close() }
    }
}

/** One `response` of a PROPFIND: where it is, by the parts of its address, and what it is. */
internal class Property(val path: List<ByteArray>, val folder: Boolean, val size: Long?, val changed: Long?)

/** The first [most] of an answer. One whose address can't be read is left out. [onEach]: as each one begins; [onEntry]: once it is read. */
internal fun parseProperties(input: InputStream, most: Int, onEach: () -> Unit = {}, onEntry: (Property) -> Unit = {}): List<Property> {
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setInput(input, null)
    val found = ArrayList<Property>()
    val room = ListingRoom()
    var path: List<ByteArray>? = null
    var folder = false
    var size: Long? = null
    var changed: Long? = null
    while (found.size < most) {
        val event = parser.next()
        if (event == XmlPullParser.END_DOCUMENT) break
        if (event != XmlPullParser.START_TAG && event != XmlPullParser.END_TAG || parser.namespace != "DAV:") continue
        when {
            event == XmlPullParser.END_TAG -> if (parser.name == "response") {
                // What is left out counts too.
                room.take(path?.sumOf(ByteArray::size) ?: 0, path?.size ?: 1)
                path?.let { found += Property(it, folder, size, changed); onEntry(found.last()) }
            }
            parser.name == "response" -> { onEach(); path = null; folder = false; size = null; changed = null }
            parser.name == "href" -> if (path == null) path = parts(parser.nextText())
            parser.name == "collection" -> folder = true
            parser.name == "getcontentlength" -> size = parser.nextText().trim().toLongOrNull()?.takeIf { it >= 0 }
            parser.name == "getlastmodified" -> changed = runCatching { ZonedDateTime.parse(parser.nextText().trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }.getOrNull()
        }
    }
    return found
}

/** The names in `/a/b%20c/` or in `https://host/a/b%20c/`. */
private fun parts(href: String): List<ByteArray>? {
    val text = href.trim()
    val path = if ("://" in text.substringBefore('?')) text.substringAfter("://").substringAfter('/', "") else text
    return path.split('/').filter { it.isNotEmpty() }.map { unescape(it) ?: return null }
}

/** As a part of an address: everything but the few characters that are always themselves (RFC 3986). */
private fun escape(name: ByteArray) = name.joinToString("") { b ->
    val c = b.toInt().toChar()
    if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") c.toString() else "%%%02X".format(b)
}
