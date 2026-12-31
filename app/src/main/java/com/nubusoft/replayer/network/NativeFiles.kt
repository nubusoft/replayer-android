// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** What the two protocols of a C library (native/nfs, native/smb) share on this side. */

/** Here and not in the library, which would wait for the resolver as long as it takes. */
internal fun addressesOf(host: String, timeoutMs: Int): List<String> {
    val names = FutureTask { InetAddress.getAllByName(host).mapNotNull { it.hostAddress } }
    Thread(names, "replayer-network-host").apply { isDaemon = true }.start()
    return try {
        names.get(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
    } catch (_: Exception) { // no such name, or no answer in time
        throw NetworkFailure(FailureReason.UNREACHABLE)
    }
}

/** Entries as client_list writes them. The names are checked there already. */
internal fun nativeEntries(bytes: ByteArray): List<ServerEntry> {
    val from = ByteBuffer.wrap(bytes)
    val entries = ArrayList<ServerEntry>()
    val room = ListingRoom(used = bytes.size.toLong())
    while (from.hasRemaining()) {
        val folder = from.get() == 1.toByte()
        val size = from.getLong()
        val changed = from.getLong()
        val name = ByteArray(from.getShort().toInt() and 0xffff).also { from.get(it) }
        room.take(name.size)
        entries += ServerEntry(FileName(name), folder, size.takeIf { it >= 0 && !folder }, changed.takeIf { it > 0 })
    }
    return entries
}

/** Something of the library: [stop] ends the calls under way, and it is freed when the last of them is out. */
internal class Held(private val stop: () -> Unit, private val free: () -> Unit) {
    private var users = 1
    private var closed = false

    fun enter() = synchronized(this) {
        if (closed) throw NetworkFailure(FailureReason.UNREACHABLE)
        users++
    }

    fun leave() { if (synchronized(this) { --users == 0 }) free() }

    inline fun <T> use(call: () -> T): T { enter(); try { return call() } finally { leave() } }

    fun close() {
        synchronized(this) { if (closed) return; closed = true }
        stop()
        leave()
    }
}

/** A stretch of an open [file]. [readAt]: from where in it, to where, and how much at the most; 0 is the end. */
internal class OpenFileRead(
    private val file: Held,
    override val size: Long,
    private var position: Long,
    length: Long?,
    private val owner: Boolean = true,
    private val readAt: (Long, ByteArray, Int, Int) -> Int,
) : ServerRead {
    private var left = length ?: Long.MAX_VALUE

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = file.use {
        val want = minOf(length.toLong(), left, size - position).toInt()
        if (want <= 0) return@use if (length == 0) 0 else -1
        val n = readAt(position, buffer, offset, want)
        position += n
        left -= n
        if (n == 0) -1 else n
    }

    /** Of the same open file: closing it only leaves it, and the file ends its reads. */
    override fun more(position: Long, length: Long): ServerRead = OpenFileRead(file, size, position, length, owner = false, readAt)

    override fun close() { if (owner) file.close() }
}
