// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.net.USER_AGENT
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Collections

/**
 * The video HTTP connection both engines read through (ExoPlayer directly, mpv via [MpvStream]). Plain http is allowed
 * here only: some hosts serve video without TLS (net/Http.kt refuses it everywhere else).
 */
@UnstableApi
fun videoHttpFactory(): DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
    .setUserAgent(USER_AGENT)
    .setAllowCrossProtocolRedirects(true)
    .setConnectTimeoutMs(VIDEO_CONNECT_MS).setReadTimeoutMs(VIDEO_READ_MS)

internal const val VIDEO_CONNECT_MS = 15_000
internal const val VIDEO_READ_MS = 30_000

/** What a server answers when a link has stopped working (standard B610). */
private val DEAD_LINK = setOf(401, 403, 404, 410, 429, 500, 502, 503)

/** Whether playing stopped because of its link, on ExoPlayer (standard B610). */
@UnstableApi
internal fun PlaybackException.isDeadLink() = (cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode in DEAD_LINK ||
    errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT

/** The same of a read that no player made. */
@UnstableApi
internal fun Throwable.isDeadLink() = generateSequence(this) { it.cause }.any {
    (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode in DEAD_LINK ||
        it is HttpDataSource.HttpDataSourceException && it.reason in setOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
}

/**
 * Whether the server has nothing where the file's own index says there is more: what was read of it before was of another file, whose
 * kept parts [KeptDataSource] has thrown away. Opened again, it starts clean.
 */
@UnstableApi
internal fun PlaybackException.isOtherFile() = (cause as? IOException)?.let(DataSourceException::isCausedByPositionOutOfRange) == true

/** Whether [link] opens, by asking for its first byte: only a file that is sent counts, by its status (standard B809). Blocking, for 5 s at most without an answer. */
@UnstableApi
internal fun linkOpens(link: ResolvedLink): Boolean {
    val source = videoHttp(connectMs = 5_000, readMs = 5_000)(link.addon).createDataSource()
    return try {
        source.open(DataSpec.Builder().setUri(link.url).setLength(1).build())
        val status = if (source is AddonDataSource) source.status else (source as HttpDataSource).responseCode
        status == 200 || status == 206
    } catch (_: IOException) {
        false
    } finally {
        runCatching { source.close() }
    }
}

/**
 * Reads one HTTP file over several connections. Debrid servers cap each connection below a 4K remux's bitrate
 * (measured on a TV box: 50–100 Mbps per connection for an ~87 Mbps file), which left 0–2 s of buffer.
 *
 * Every open starts as one plain connection, so starting and seeking are exactly as fast as a single stream. Once a
 * read has gone on for [RAMP_DELAY_MS] (a container probing the file closes long before; and by then playback has
 * started, so the extra connections don't take bandwidth from it: at 1 s they added 2–3 s to the start), [connections] threads start
 * fetching consecutive [chunkBytes] Range requests from [RAMP_LEAD_BYTES] ahead, kept in RAM up to [windowChunks] ahead
 * of the reader; the single stream is read up to that point and then closed. A server that doesn't take ranges, or a
 * file of unknown length, stays on the single stream. A chunk that fails is retried; its last error is what [read]
 * throws, unchanged, so the player's expired-link recovery still recognises it.
 */
@UnstableApi
class ParallelHttpDataSource(
    private val upstream: DataSource.Factory,
    private val connections: Int = 4,
    private val chunkBytes: Int = ReadAhead.of().chunkBytes,
    private val windowChunks: Int = 12,
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource() = ParallelHttpDataSource(upstream)
    }

    private var spec: DataSpec? = null
    private var single: DataSource? = null
    private var readPos = 0L
    private var end = -1L
    private var rangesOk = false
    private var openedAt = 0L
    /** Where the single stream hands over to the chunks; -1 until the ramp, [Long.MAX_VALUE] when it never will. */
    private var switchAt = -1L

    private val lock = Object()
    private var chunkCount = 0
    private val chunks = HashMap<Int, ByteArray>()
    private var readChunk = 0
    private var readOffset = 0
    private var nextFetch = 0
    private var failure: IOException? = null
    private var closed = false
    /** As in [KeptDataSource]. */
    private var started = false
    /** Bumped by each open: a worker left over from before a seek never touches the new window. */
    private var generation = 0
    private val workers = mutableListOf<Thread>()
    private val inFlight = Collections.synchronizedSet(mutableSetOf<DataSource>())

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        synchronized(lock) {
            generation++; closed = false; failure = null; chunks.clear(); readChunk = 0; readOffset = 0; nextFetch = 0; chunkCount = 0
        }
        spec = dataSpec
        val s = upstream.createDataSource()
        val length = s.open(dataSpec)
        single = s
        readPos = dataSpec.position
        end = if (length != C.LENGTH_UNSET.toLong()) dataSpec.position + length else -1
        rangesOk = end > 0 && (header(s, "Content-Range") != null || header(s, "Accept-Ranges").equals("bytes", ignoreCase = true))
        openedAt = System.nanoTime()
        switchAt = -1
        transferStarted(dataSpec)
        started = true
        return length
    }

    private fun header(s: DataSource, name: String): String? =
        s.responseHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        single?.let { s ->
            if (switchAt < 0 && (System.nanoTime() - openedAt) / 1_000_000 >= RAMP_DELAY_MS) ramp()
            val max = if (switchAt < 0 || switchAt == Long.MAX_VALUE) length else minOf(length.toLong(), switchAt - readPos).toInt()
            if (max > 0) {
                val n = s.read(buffer, offset, max)
                if (n > 0) { readPos += n; bytesTransferred(n) }
                return n
            }
            runCatching { s.close() }
            single = null
        }
        val n = synchronized(lock) {
            if (readChunk >= chunkCount) return C.RESULT_END_OF_INPUT
            while (chunks[readChunk] == null && failure == null && !closed) {
                try { lock.wait() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
            }
            failure?.let { throw it }
            if (closed) throw IOException("Closed")
            val data = chunks.getValue(readChunk)
            val n = minOf(length, data.size - readOffset)
            System.arraycopy(data, readOffset, buffer, offset, n)
            readOffset += n
            if (readOffset == data.size) {
                chunks.remove(readChunk); readChunk++; readOffset = 0
                lock.notifyAll()
            }
            n
        }
        readPos += n
        bytesTransferred(n)
        return n
    }

    /** Starts the parallel connections, or settles on the single stream when they can't help. */
    private fun ramp() {
        val from = readPos + RAMP_LEAD_BYTES
        val base = spec
        if (!rangesOk || from >= end || base == null) { switchAt = Long.MAX_VALUE; return }
        switchAt = from
        val gen: Int
        synchronized(lock) {
            chunkCount = ((end - from + chunkBytes - 1) / chunkBytes).toInt()
            gen = generation
        }
        val to = end
        Log.i("replayer.http", "streaming: $connections more connections from +${RAMP_LEAD_BYTES shr 20} MB")
        repeat(connections) { i ->
            workers += Thread({ work(gen, base, from, to) }, "replayer-http-$i").apply { isDaemon = true; start() }
        }
    }

    private fun stale(gen: Int) = closed || gen != generation

    private fun work(gen: Int, base: DataSpec, from: Long, to: Long) {
        // close() interrupts a worker waiting for room: that is its cue to stop, not an error.
        try {
            while (true) fetch(gen, base, from, to, claim(gen) ?: return)
        } catch (_: InterruptedException) {
        }
    }

    /** The next chunk to fetch, once it is inside the window; null when there is none left or the window is gone. */
    private fun claim(gen: Int): Int? = synchronized(lock) {
        while (!stale(gen) && nextFetch < chunkCount && nextFetch >= readChunk + windowChunks) lock.wait()
        if (stale(gen) || nextFetch >= chunkCount) null else nextFetch++
    }

    private fun fetch(gen: Int, base: DataSpec, from: Long, to: Long, index: Int) {
        val pos = from + index.toLong() * chunkBytes
        val len = minOf(chunkBytes.toLong(), to - pos).toInt()
        var attempt = 0
        while (true) {
            val s = upstream.createDataSource()
            inFlight += s
            try {
                s.open(base.buildUpon().setPosition(pos).setLength(len.toLong()).build())
                val data = ByteArray(len)
                var got = 0
                while (got < len) {
                    val n = s.read(data, got, len - got)
                    if (n == C.RESULT_END_OF_INPUT) throw IOException("Server ended chunk $index at $got of $len bytes")
                    got += n
                }
                synchronized(lock) { if (!stale(gen)) { chunks[index] = data; lock.notifyAll() } }
                return
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Throwable) {
                // Also non-IO failures: close() or a seek can pull a source out from under a read, there may be no memory
                // left for the chunk, and a worker thread must never take the process down with it.
                if (synchronized(lock) { stale(gen) }) return
                if (++attempt > RETRIES) {
                    synchronized(lock) { if (!stale(gen) && failure == null) failure = e as? IOException ?: IOException(e); lock.notifyAll() }
                    return
                }
            } finally {
                runCatching { s.close() }
                inFlight -= s
            }
        }
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
        synchronized(lock) { closed = true; chunks.clear(); lock.notifyAll() }
        // Closing a connection unblocks a worker stuck reading it.
        inFlight.toList().forEach { runCatching { it.close() } }
        workers.forEach { it.interrupt() }
        workers.clear()
        single?.let { runCatching { it.close() } }
        single = null
        spec = null
        if (started) { started = false; transferEnded() }
    }

    private companion object {
        const val RETRIES = 2
        const val RAMP_DELAY_MS = 5000L
        /** How far ahead of the reader the chunks start: the single stream covers it while they come in. */
        const val RAMP_LEAD_BYTES = 16L shl 20
    }
}
