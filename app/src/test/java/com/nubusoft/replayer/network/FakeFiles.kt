// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

/** A server in memory: folders by their path below the starting folder, and what each file holds. */
internal class FakeFiles(private val files: Map<String, ByteArray>, override val parallel: Boolean = true, private val changed: Map<String, Long> = emptyMap()) : ServerFiles {
    @Volatile var closed = false
        private set
    /** What the next calls fail with, one each. */
    val failures = ArrayDeque<Exception>()
    /** After this many bytes a stretch breaks, once. */
    var breaksAfter: Int? = null
    var reads = 0
    /** From now on it says nothing: a call waits until it is closed. */
    @Volatile var mute = false
    @Volatile override var heard = 0L
    /** Looked at by a test while another thread asks. */
    val asked: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    /** What was left of the first answer's time as each folder was asked for. */
    val left = ArrayList<Long>()

    /** How long each opening of a stretch takes. */
    var slow = 0L
    var openStretches = 0
    var mostStretches = 0

    @Synchronized private fun call(what: String) {
        asked += what
        failures.removeFirstOrNull()?.let { throw it }
        while (mute && !closed) Thread.sleep(5)
        if (closed) throw NetworkFailure(FailureReason.UNREACHABLE)
        heard++
    }

    override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer): List<ServerEntry> {
        val at = folder.joinToString("") { it.text + "/" }
        left += wait.left()
        call("list $at")
        val inside = files.keys.filter { it.startsWith(at) }.map { it.removePrefix(at) }
        if (inside.isEmpty() && at.isNotEmpty()) throw NetworkFailure(FailureReason.PATH)
        return inside.groupBy { it.substringBefore('/') }.map { (name, all) ->
            val folderHere = all.any { '/' in it }
            ServerEntry(FileName(name), folderHere, if (folderHere) null else files.getValue(at + name).size.toLong(), changed[at + name])
        }.take(most)
    }

    override fun read(file: List<FileName>, position: Long, length: Long?): ServerRead {
        val name = file.joinToString("/") { it.text }
        call("read $name $position ${length ?: "end"}")
        Thread.sleep(slow)
        val data = files[name] ?: throw NetworkFailure(FailureReason.PATH)
        synchronized(this) { mostStretches = maxOf(mostStretches, ++openStretches) }
        return object : ServerRead {
            override val size = data.size.toLong()
            private var at = position.toInt()
            private val end = minOf(data.size.toLong(), position + (length ?: data.size.toLong())).toInt()
            private var open = true
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                synchronized(this@FakeFiles) { reads++ }
                if (!open || closed) throw NetworkFailure(FailureReason.UNREACHABLE)
                breaksAfter?.let { if (at >= it) { breaksAfter = null; throw NetworkFailure(FailureReason.UNREACHABLE) } }
                if (at >= end) return -1
                // As a socket: less than was asked.
                val n = minOf(length, end - at, 1000)
                data.copyInto(buffer, offset, at, at + n)
                at += n
                return n
            }
            override fun close() { synchronized(this@FakeFiles) { if (open) openStretches--; open = false } }
        }
    }

    override fun close() { closed = true }
}
