// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.net

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.Proxy
import java.net.URL

/** The app's only HTTP code path. Blocking: call off the main thread; cancel by interrupting the thread. */

class HttpResult(val status: Int, val body: ByteArray)

/** A response was bigger than its cap. */
class TooLargeException(what: String) : IOException("response too large: $what")

private const val MAX_REDIRECTS = 5

/**
 * Where a redirect from [from] to [location] leads. One of a [keyed] request goes to the same host or nowhere: none of the
 * services answers without its key. None ever goes from https to http. Messages never repeat the address: it can carry a key.
 */
internal fun redirected(from: URL, location: String, keyed: Boolean): URL {
    val to = try { URL(from, location) } catch (_: MalformedURLException) { throw IOException("redirected to an invalid address") }
    if (to.protocol != "https" && to.protocol != from.protocol) throw IOException("redirected to ${to.protocol}")
    if (keyed && !to.host.equals(from.host, ignoreCase = true)) throw IOException("redirected to another host")
    return to
}

/**
 * Plain HTTP is refused unless [allowHttp].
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
): Int {
    for ((k, v) in headers) require('\r' !in k + v && '\n' !in k + v) { "invalid header $k" }
    var u = URL(url)
    var body = form?.entries?.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }?.toByteArray()
    repeat(MAX_REDIRECTS + 1) {
        val okScheme = u.protocol == "https" || (allowHttp && u.protocol == "http")
        require(okScheme) { "scheme not allowed: ${u.protocol}" }
        val c = (if (noProxy) u.openConnection(Proxy.NO_PROXY) else u.openConnection()) as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 60_000
        // Followed here: the platform would take the headers along to any host.
        c.instanceFollowRedirects = false
        headers.forEach(c::setRequestProperty)
        try {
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
                val stream = (if (status >= 400) c.errorStream else c.inputStream) ?: return status
                stream.use { copyCapped(it, out, maxBytes, "${u.host}${u.path}") }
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
fun httpGet(url: String, maxBytes: Long, headers: Map<String, String> = emptyMap(), noProxy: Boolean = false, keyed: Boolean = false): HttpResult {
    val out = java.io.ByteArrayOutputStream()
    val status = httpRequest(url, out, maxBytes, headers, noProxy, keyed = keyed)
    return HttpResult(status, out.toByteArray())
}

/** [httpRequest] with a form body (POST) into memory. */
fun httpPost(url: String, form: Map<String, String>, maxBytes: Long, headers: Map<String, String> = emptyMap(), keyed: Boolean = false): HttpResult {
    val out = java.io.ByteArrayOutputStream()
    val status = httpRequest(url, out, maxBytes, headers, form = form, keyed = keyed)
    return HttpResult(status, out.toByteArray())
}

private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

/** Copies at most [maxBytes], checking for cancellation between chunks. */
fun copyCapped(input: InputStream, out: OutputStream, maxBytes: Long, what: String) {
    val chunk = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        checkInterrupted()
        val n = input.read(chunk)
        if (n < 0) return
        total += n
        if (total > maxBytes) throw TooLargeException(what)
        out.write(chunk, 0, n)
    }
}

fun checkInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedException("cancelled")
}
