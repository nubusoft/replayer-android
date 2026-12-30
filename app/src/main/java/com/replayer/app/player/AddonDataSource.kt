// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.replayer.app.nebula.ResolveError
import com.replayer.app.nebula.ResolveException
import com.replayer.app.net.USER_AGENT
import com.replayer.app.net.isAtHome
import com.replayer.app.net.isSameHost
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import kotlin.math.abs

/**
 * What goes with a link that an addon gave: its own [headers], which can hold keys (standard F172), and the [size] it says the file has.
 * [from]: the addon's own host, which says whether the link may lead into the home network (standard F175).
 */
class AddonLink(val headers: Map<String, String> = emptyMap(), val size: Long? = null, val from: String? = null) {
    /** What the link opened isn't the file, going by its length: a service's notice, say (standard F168). */
    @Volatile var isAnother = false
        private set

    /** Whether something [length] long is the file, as far as its addon says. */
    fun isFile(length: Long) = size == null || abs(length - size) <= size / 100

    internal fun opened(length: Long) { isAnother = !isFile(length) }

    /** Told once where it led after its redirects, if what is there is the file (standard F143): an address that opens it for whoever has it. */
    @Volatile var onLed: ((String) -> Unit)? = null

    internal fun led(to: String) { if (!isAnother) onLed?.also { onLed = null }?.invoke(to) }

    /** Why it can't be read, when another link would be no better. */
    @Volatile var failure: ResolveException? = null

    override fun toString() = "AddonLink"
}

/**
 * Reads a link that an addon gave (standard F165, F172): https all the way, 5 redirects at most, and the addon's headers only to the host and
 * port of the link itself. One that leads out of them drops them from there on, also if it comes back. Nowhere in the home network, unless the
 * addon is there too (F175).
 */
@UnstableApi
internal class AddonDataSource(
    private val link: AddonLink, private val userAgent: String, private val connectMs: Int, private val readMs: Int,
    private val isAtHome: (host: String) -> Boolean = ::isAtHome,
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : BaseDataSource(/* isNetwork = */ true) {
    private var spec: DataSpec? = null
    private var connection: HttpURLConnection? = null
    private var input: InputStream? = null
    private var left = C.LENGTH_UNSET.toLong()
    private var started = false
    /** What was answered at the end of the redirects. */
    var status = 0
        private set
    /** Where the redirects ended, if there were any. */
    private var led: String? = null

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        transferInitializing(dataSpec)
        val c = try {
            follow(dataSpec)
        } catch (e: IOException) {
            throw failed(e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        }
        status = c.responseCode
        val from = dataSpec.position
        if (status == 416) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        if (status !in 200..299) throw HttpDataSource.InvalidResponseCodeException(status, null, null, c.headerFields.filterKeys { it != null }, dataSpec, ByteArray(0))
        val stream = try { c.inputStream } catch (e: IOException) { throw failed(e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN) }
        input = stream
        // A server that takes no ranges sends all of it.
        if (status == 200 && from > 0) skip(stream, from, dataSpec)
        val sent = c.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }?.let { if (status == 200) it - from else it }
        (if (status == 200) sent?.plus(from) else c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
            ?: sent?.plus(from)?.takeIf { dataSpec.length == C.LENGTH_UNSET.toLong() })?.let(link::opened)
        led?.let(link::led)
        left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else sent ?: C.LENGTH_UNSET.toLong()
        started = true
        transferStarted(dataSpec)
        return left
    }

    /** The connection that answers for real, past every redirect. */
    private fun follow(spec: DataSpec): HttpURLConnection {
        val first = https(spec.uri.toString(), null)
        var url = first
        var headers = link.headers
        repeat(MAX_REDIRECTS + 1) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val c = connect(url).also { connection = it }
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            // Followed here: the platform would take the headers along to any host.
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", userAgent)
            // A name in another case is the same header, and takes the place of ours.
            headers.forEach(c::setRequestProperty)
            // Unpacked by the platform, what is read would be nowhere in the file.
            c.setRequestProperty("Accept-Encoding", "identity")
            if (spec.position > 0 || spec.length != C.LENGTH_UNSET.toLong())
                c.setRequestProperty("Range", "bytes=${spec.position}-" + if (spec.length != C.LENGTH_UNSET.toLong()) "${spec.position + spec.length - 1}" else "")
            val location = if (c.responseCode in REDIRECTS) c.getHeaderField("Location") else null
            if (location == null) {
                led = url.takeIf { it !== first }?.toString()
                return c
            }
            c.disconnect()
            url = https(location, url)
            if (!isSameHost(url, first)) headers = emptyMap()
        }
        throw IOException("too many redirects")
    }

    /** No message repeats the address: it can be a key. */
    private fun https(address: String, from: URL?): URL {
        val url = try { URL(from, address) } catch (_: MalformedURLException) { throw IOException("invalid address") }
        if (url.protocol != "https" || url.host.isEmpty() || isAtHome(url.host) && link.from?.let(isAtHome) != true) {
            link.failure = ResolveException(ResolveError.INSECURE)
            throw IOException("not a place to go to")
        }
        return url
    }

    private fun skip(stream: InputStream, bytes: Long, spec: DataSpec) {
        val buffer = ByteArray(SKIPPED)
        var toSkip = bytes
        while (toSkip > 0) {
            val n = try { stream.read(buffer, 0, minOf(toSkip, SKIPPED.toLong()).toInt()) } catch (e: IOException) { throw failed(e, spec, HttpDataSource.HttpDataSourceException.TYPE_OPEN) }
            if (n < 0) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            toSkip -= n
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val most = if (left == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), left).toInt()
        val n = try { input!!.read(buffer, offset, most) } catch (e: IOException) { throw failed(e, spec!!, HttpDataSource.HttpDataSourceException.TYPE_READ) }
        if (n < 0) return C.RESULT_END_OF_INPUT
        if (left != C.LENGTH_UNSET.toLong()) left -= n
        bytesTransferred(n)
        return n
    }

    private fun failed(e: IOException, spec: DataSpec, type: Int) = HttpDataSource.HttpDataSourceException(
        IOException(e.javaClass.simpleName), spec,
        when {
            link.failure != null -> PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED
            e is SocketTimeoutException -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            else -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        },
        type,
    )

    override fun getUri(): Uri? = spec?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = connection?.takeIf { input != null }?.headerFields?.filterKeys { it != null }.orEmpty()

    override fun close() {
        // Not closed but dropped: closing reads what is left of a film.
        connection?.disconnect()
        connection = null
        input = null
        spec = null
        if (started) { started = false; transferEnded() }
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        const val SKIPPED = 64 * 1024
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}

/**
 * How a link is read over HTTP, by what goes with it if an addon gave it: as [videoHttpFactory] says, or an addon's by [AddonDataSource].
 * [parallel]: over several connections once it plays.
 */
@UnstableApi
fun videoHttp(
    parallel: Boolean = false, traffic: TransferListener? = null, connectMs: Int = VIDEO_CONNECT_MS, readMs: Int = VIDEO_READ_MS,
): (AddonLink?) -> DataSource.Factory = { addon ->
    val one = if (addon == null) videoHttpFactory().setConnectTimeoutMs(connectMs).setReadTimeoutMs(readMs).setTransferListener(traffic)
        else DataSource.Factory { AddonDataSource(addon, USER_AGENT, connectMs, readMs).apply { traffic?.let(::addTransferListener) } }
    if (parallel) ParallelHttpDataSource.Factory(one) else one
}
