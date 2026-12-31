// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import java.util.concurrent.Executors

/**
 * A stretch of [file] in pieces of [PIECE], asked for before they are read (F138): one at first, as a look at a header or a seek
 * needs, and twice as many with each one read, up to [MOST_AHEAD] at once. [first] is the first piece, already open. Closing it drops
 * what was asked and not read.
 */
internal class AheadRead(
    private val files: ServerFiles,
    private val file: List<FileName>,
    private val first: ServerRead,
    private val position: Long,
    length: Long?,
) : ServerRead {
    /** Under the lock of the whole. */
    private inner class Piece(val from: Long, val bytes: ByteArray, var read: ServerRead?) {
        var filled = 0
        var taken = 0
        var failure: NetworkFailure? = null
    }

    override val size = first.size
    private val end = if (length == null) size else minOf(size, position + length)
    private var next = position
    private var ahead = 1
    private val pieces = ArrayDeque<Piece>()
    private var closed = false
    private val lock = Object()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = synchronized(lock) {
        if (closed) throw NetworkFailure(FailureReason.UNREACHABLE)
        if (length == 0) return 0
        ask()
        val piece = pieces.firstOrNull() ?: return -1
        val until = System.nanoTime() + READ_TIMEOUT_MS * 1_000_000
        while (piece.filled == piece.taken) {
            piece.failure?.let { throw it }
            val left = (until - System.nanoTime()) / 1_000_000
            if (closed || left <= 0) throw NetworkFailure(FailureReason.UNREACHABLE)
            try {
                lock.wait(left)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw NetworkFailure(FailureReason.UNREACHABLE)
            }
        }
        val n = minOf(length, piece.filled - piece.taken)
        piece.bytes.copyInto(buffer, offset, piece.taken, piece.taken + n)
        piece.taken += n
        if (piece.taken == piece.bytes.size) {
            pieces.removeFirst()
            ahead = minOf(ahead * 2, MOST_AHEAD)
            ask()
        }
        n
    }

    private fun ask() {
        while (!closed && pieces.size < ahead && next < end) {
            val piece = Piece(next, ByteArray(minOf(PIECE.toLong(), end - next).toInt()), if (next == position) first else null)
            pieces += piece
            next += piece.bytes.size
            THREADS.execute { fill(piece) }
        }
    }

    private fun fill(piece: Piece) {
        val length = piece.bytes.size
        try {
            val read = piece.read ?: (first.more(piece.from, length.toLong()) ?: files.read(file, piece.from, length.toLong()))
            synchronized(lock) { if (closed) { read.close(); return }; piece.read = read }
            while (piece.filled < length) {
                val n = read.read(piece.bytes, piece.filled, length - piece.filled)
                // An end before the size the server gave is a broken connection too.
                if (n !in 1..length - piece.filled) throw NetworkFailure(FailureReason.UNREACHABLE)
                synchronized(lock) { piece.filled += n; lock.notifyAll() }
            }
            if (read !== first) read.close()
        } catch (e: NetworkFailure) {
            synchronized(lock) { piece.failure = e; lock.notifyAll() }
        }
    }

    override fun close() {
        val open = synchronized(lock) {
            if (closed) return
            closed = true
            lock.notifyAll()
            pieces.mapNotNull { it.read }.filter { it !== first }
        }
        open.forEach { it.close() }
        first.close()
    }

    companion object {
        const val PIECE = 1 shl 20
        const val MOST_AHEAD = 4
        private val THREADS = Executors.newCachedThreadPool { Thread(it, "replayer-network-read").apply { isDaemon = true } }
    }
}
