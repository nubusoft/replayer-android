// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.net

import com.nubusoft.replayer.BuildConfig
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The app's only HTTP code path. Blocking: call off the main thread; cancel by interrupting the thread. */

class HttpResult(val status: Int, val body: ByteArray, val cacheControl: String? = null)

/** A response was bigger than its cap. */
class TooLargeException : IOException("response too large")

private const val MAX_REDIRECTS = 5

/**
 * Where a redirect from [from] to [location] leads. One of a [keyed] request goes to the same host and port or nowhere: none of the
 * services answers without its key. None ever goes from https to http. Messages never repeat the address: it can carry a key.
 */
internal fun redirected(from: URL, location: String, keyed: Boolean): URL {
    val to = try { URL(from, location) } catch (_: MalformedURLException) { throw IOException("redirected to an invalid address") }
    if (to.protocol != "https" && to.protocol != from.protocol) throw IOException("redirected to ${to.protocol}")
    if (keyed && !isSameHost(from, to)) throw IOException("redirected to another host")
    return to
}

/** The same host and port, the usual one said or not (standard F6). */
internal fun isSameHost(a: URL, b: URL) = a.host.equals(b.host, ignoreCase = true) && portOf(a) == portOf(b)
private fun portOf(url: URL) = if (url.port < 0) url.defaultPort else url.port

/** Who the app says it is, to every server (standard F173): a development build, the `.dev` application, so that it can be told apart. */
internal fun userAgentOf(applicationId: String, version: String) = "replayer-android${if (applicationId.endsWith(".dev")) "-dev" else ""}/$version"
internal val USER_AGENT = userAgentOf(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME)

/**
 * Says [USER_AGENT] unless [headers] have another. Plain HTTP is refused unless [allowHttp].
 * Header values with CR or LF are refused (header injection).
 */
fun httpRequest(
    url: String,
    out: OutputStream,
    maxBytes: Long,
    headers: Map<String, String> = emptyMap(),
    noProxy: Boolean = false,
    allowHttp: Boolean = false,
    /** URL-encoded form body: sends a POST instead of a GET. */
    form: Map<String, String>? = null,
    /** It carries a key, token or password, in a header, the address or the form: see [redirected]. */
    keyed: Boolean = false,
    /** How long all of it may take, redirects included; 0: as long as something keeps coming. */
    wholeMs: Long = 0,
    /** Whether a host may be connected to, asked before each connection. */
    mayReach: (host: String) -> Boolean = { true },
    /** The connection that answers in the end, before its body is read. */
    onAnswer: (HttpURLConnection) -> Unit = {},
): Int {
    if (wholeMs <= 0) return follow(url, out, maxBytes, headers, noProxy, allowHttp, form, keyed, mayReach, {}, onAnswer)
    val now = AtomicReference<HttpURLConnection?>()
    val late = AtomicBoolean()
    // Nothing else ends a read that gets a byte now and then.
    val end = timers.schedule({ late.set(true); now.get()?.disconnect() }, wholeMs, TimeUnit.MILLISECONDS)
    try {
        val status = follow(url, out, maxBytes, headers, noProxy, allowHttp, form, keyed, mayReach, { now.set(it); if (late.get()) throw SocketTimeoutException("too slow") }, onAnswer)
        // A body cut there can look like one that ended.
        if (late.get()) throw SocketTimeoutException("too slow")
        return status
    } catch (e: IOException) {
        throw if (late.get()) SocketTimeoutException("too slow") else e
    } finally {
        end.cancel(false)
    }
}

private val timers = ScheduledThreadPoolExecutor(1) { Thread(it, "http-timer").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }

private fun follow(
    url: String, out: OutputStream, maxBytes: Long, headers: Map<String, String>, noProxy: Boolean, allowHttp: Boolean, form: Map<String, String>?, keyed: Boolean,
    mayReach: (String) -> Boolean, onConnection: (HttpURLConnection) -> Unit, onAnswer: (HttpURLConnection) -> Unit,
): Int {
    for ((k, v) in headers) require('\r' !in k + v && '\n' !in k + v) { "invalid header $k" }
    var u = URL(url)
    var body = form?.entries?.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }?.toByteArray()
    repeat(MAX_REDIRECTS + 1) {
        val okScheme = u.protocol == "https" || (allowHttp && u.protocol == "http")
        require(okScheme) { "scheme not allowed: ${u.protocol}" }
        if (!mayReach(u.host)) throw IOException("not a place to go to")
        val c = (if (noProxy) u.openConnection(Proxy.NO_PROXY) else u.openConnection()) as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 60_000
        // Followed here: the platform would take the headers along to any host.
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", USER_AGENT)
        headers.forEach(c::setRequestProperty)
        try {
            onConnection(c)
            body?.let { b ->
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.setFixedLengthStreamingMode(b.size)
                c.outputStream.use { it.write(b) }
            }
            val status = c.responseCode
            val location = if (status in REDIRECTS) c.getHeaderField("Location") else null
            if (location == null) {
                onAnswer(c)
                val stream = (if (status >= 400) c.errorStream else c.inputStream) ?: return status
                stream.use { copyCapped(it, out, maxBytes) }
                return status
            }
            u = redirected(u, location, keyed)
            // Only these two repeat a POST; after the others it is a GET.
            if (status != 307 && status != 308) body = null
        } finally {
            c.disconnect()
        }
        checkInterrupted()
    }
    throw IOException("too many redirects")
}

private val REDIRECTS = setOf(301, 302, 303, 307, 308)

/** [httpRequest] into memory. */
fun httpGet(url: String, maxBytes: Long, headers: Map<String, String> = emptyMap(), noProxy: Boolean = false, keyed: Boolean = false, wholeMs: Long = 0): HttpResult {
    val out = java.io.ByteArrayOutputStream()
    var cacheControl: String? = null
    val status = httpRequest(url, out, maxBytes, headers, noProxy, keyed = keyed, wholeMs = wholeMs) { cacheControl = it.getHeaderField("Cache-Control") }
    return HttpResult(status, out.toByteArray(), cacheControl)
}

/** [httpRequest] with a form body (POST) into memory. */
fun httpPost(url: String, form: Map<String, String>, maxBytes: Long, headers: Map<String, String> = emptyMap(), keyed: Boolean = false): HttpResult {
    val out = java.io.ByteArrayOutputStream()
    val status = httpRequest(url, out, maxBytes, headers, form = form, keyed = keyed)
    return HttpResult(status, out.toByteArray())
}

/** An answer to [httpApi]: any status, and those of its headers that were asked for. */
class HttpReply(val status: Int, val body: ByteArray, private val headers: Map<String, String> = emptyMap()) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/**
 * A JSON service that answers with statuses and headers that matter, keeping the headers named in [keep]. Https only, and a redirect
 * is an answer like any other: it is not followed.
 */
fun httpApi(method: String, url: String, json: String?, maxBytes: Long, headers: Map<String, String>, keep: List<String>): HttpReply {
    for ((k, v) in headers) require('\r' !in k + v && '\n' !in k + v) { "invalid header $k" }
    val u = URL(url)
    require(u.protocol == "https") { "scheme not allowed: ${u.protocol}" }
    val c = u.openConnection() as HttpURLConnection
    try {
        c.requestMethod = method
        // As standard B694 has them.
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", USER_AGENT)
        headers.forEach(c::setRequestProperty)
        json?.toByteArray()?.let { b ->
            c.doOutput = true
            c.setFixedLengthStreamingMode(b.size)
            c.outputStream.use { it.write(b) }
        }
        val status = c.responseCode
        val out = java.io.ByteArrayOutputStream()
        (if (status >= 400) c.errorStream else c.inputStream)?.use { copyCapped(it, out, maxBytes) }
        return HttpReply(status, out.toByteArray(), keep.mapNotNull { k -> c.getHeaderField(k)?.let { k to it } }.toMap())
    } finally {
        c.disconnect()
    }
}

private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

/** Copies at most [maxBytes], checking for cancellation between chunks. */
fun copyCapped(input: InputStream, out: OutputStream, maxBytes: Long) {
    val chunk = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        checkInterrupted()
        val n = input.read(chunk)
        if (n < 0) return
        total += n
        if (total > maxBytes) throw TooLargeException()
        out.write(chunk, 0, n)
    }
}

fun checkInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedException("cancelled")
}
