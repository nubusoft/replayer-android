// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** A file that plays from one of the user's servers, for as long as its player is open. */
class NetworkFile(
    val server: NetworkServer, val path: List<FileName>, private val connections: Connections = Connections.shared,
    /** When it was last changed, in seconds since 1970, if its folder said so. */
    val changed: Long? = null,
) {
    /** What the last read failed with; null once one goes well. */
    @Volatile var failure: IOException? = null
        internal set
    /** For the info panel. */
    val received = AtomicLong()
    @Volatile var size = 0L
        private set

    internal fun open(position: Long, length: Long?) = connections.read(server, path, position, length).also { size = it.size }

    override fun toString() = "NetworkFile(redacted)"
}

/**
 * Reads a [NetworkFile] for both engines and for what looks at its header, one stretch after another; asking ahead (F138) is
 * [Connections]' work. A stretch cut halfway is asked for once more where it was.
 */
@UnstableApi
class NetworkDataSource(private val file: NetworkFile) : BaseDataSource(/* isNetwork = */ true) {
    class Factory(private val file: NetworkFile) : DataSource.Factory {
        override fun createDataSource() = NetworkDataSource(file)
    }

    @Volatile private var opened: DataSpec? = null
    @Volatile private var read: ServerRead? = null
    private var position = 0L
    private var end = 0L
    /** Extractors ask for a few bytes at a time, and some protocols send a message for each. */
    private val buffer = ByteArray(BUFFER)
    private var from = 0
    private var filled = 0
    private var transferring = false

    override fun getUri(): Uri? = opened?.uri

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        opened = dataSpec
        position = dataSpec.position
        from = 0; filled = 0
        val asked = dataSpec.length.takeUnless { it == C.LENGTH_UNSET.toLong() }
        val size = connect(dataSpec, asked).size
        if (position > size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        end = minOf(size, position + (asked ?: size)).coerceAtLeast(position)
        transferring = true
        transferStarted(dataSpec)
        return asked ?: (end - position)
    }

    private fun connect(spec: DataSpec, length: Long?): ServerRead {
        val stretch = noted(spec) { file.open(position, length) }
        read = stretch
        // Closed meanwhile, from another thread.
        if (opened !== spec) { stretch.close(); throw NetworkFailure(FailureReason.UNREACHABLE) }
        return stretch
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= end) return C.RESULT_END_OF_INPUT
        if (from == filled) fill()
        val n = minOf(length.toLong(), (filled - from).toLong(), end - position).toInt()
        this.buffer.copyInto(buffer, offset, from, from + n)
        from += n
        position += n
        bytesTransferred(n)
        return n
    }

    private fun fill() {
        val spec = opened ?: throw NetworkFailure(FailureReason.UNREACHABLE)
        val want = minOf(buffer.size.toLong(), end - position).toInt()
        val n = try {
            once(spec, want)
        } catch (e: NetworkFailure) {
            if (opened !== spec || Thread.currentThread().isInterrupted) throw e
            read?.close()
            connect(spec, end - position)
            once(spec, want)
        }
        from = 0
        filled = n
        file.received.addAndGet(n.toLong())
    }

    /** An end before the size the server gave is a broken connection too. */
    private fun once(spec: DataSpec, want: Int): Int = noted(spec) {
        val n = (read ?: throw NetworkFailure(FailureReason.UNREACHABLE)).read(buffer, 0, want)
        if (n !in 1..want) throw NetworkFailure(FailureReason.UNREACHABLE)
        n
    }

    /** Not the failure of a stretch that is closed, or its thread interrupted, under its read, as every seek does. */
    private fun <T> noted(spec: DataSpec, call: () -> T): T = try {
        call().also { if (opened === spec) file.failure = null }
    } catch (e: IOException) {
        if (opened === spec && !Thread.currentThread().isInterrupted) file.failure = e
        throw e
    }

    override fun close() {
        if (opened == null) return
        opened = null
        read?.close()
        read = null
        if (transferring) { transferring = false; transferEnded() }
    }

    private companion object { const val BUFFER = 512 * 1024 }
}
