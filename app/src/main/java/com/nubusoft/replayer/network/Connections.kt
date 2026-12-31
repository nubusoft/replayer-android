// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import com.nubusoft.replayer.net.checkInterrupted
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference

/**
 * One connection for each server, shared by whoever asks, closed [idleMs] after its last use and when the app goes to the back
 * (F136). A server changed in Settings is another one here. Blocking.
 *
 * A connection from before may have died meanwhile. What is asked on it and brings nothing in [quietMs], or fails by then, is asked once
 * more on a new one; on a new one nothing is asked twice. The first part of a listing is waited for [FIRST_TIMEOUT_MS] in all, with whatever
 * it takes ([FirstAnswer]), after the [CONNECT_TIMEOUT_MS] at the most of a connection that didn't exist.
 */
class Connections(
    private val idleMs: Long = 60_000,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val quietMs: Long = QUIET_MS,
    private val open: (NetworkServer, FirstAnswer) -> ServerFiles = { server, wait -> server.protocol.open(server, wait) },
) {
    private class Held(val server: NetworkServer) {
        /** Null until it is open. Under the lock of this, so that a server is only connected to once at a time. */
        @Volatile var files: ServerFiles? = null
        var users = 0
        var uses = 0
    }

    private val held = HashMap<NetworkServer, Held>()
    /** Those that a [Leaving] has for itself. */
    private val alone = HashSet<Held>()

    /** A listing that can be left while it is under way. */
    private inner class Leaving {
        private var on: Held? = null
        private var left = false
        val wait = FirstAnswer()
        private var heard: Long? = null
        /** How much of [wait] had gone by. */
        private var heardAt = 0L

        /** False: it has been left. */
        @Synchronized fun takes(h: Held?): Boolean { on = h; heard = null; return !left }

        /** Its connection goes with it, which nobody else has. It may be opening, which is waited for. */
        fun leave() { val h = synchronized(this) { left = true; on }; if (h != null) drop(h) }

        /** Whether the server has taken the connection and has said nothing for [quietMs]. */
        fun silent(): Boolean {
            val h = synchronized(this) { on } ?: return false
            val waited = wait.waited ?: return false
            // Not under its lock, which is another's while it opens.
            val said = h.files?.heard
            synchronized(this) {
                if (heard != null && heard != said) heardAt = waited
                heard = said
                return waited - heardAt >= quietMs
            }
        }
    }

    /**
     * As [list], for a folder on screen: cancelled, it ends at once and its connection is closed (F136). So it has one for itself while it
     * lasts: the one there is, if nobody is on it. [onWaking]: whether the server seems to be waking up, looked at all along.
     */
    suspend fun listOnScreen(server: NetworkServer, folder: List<FileName>, onWaking: (Boolean) -> Unit): List<ServerEntry> = coroutineScope {
        val leaving = Leaving()
        val watch = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                while (true) onWaking(withContext(Dispatchers.IO) { delay(LOOK_MS); leaving.silent() })
            } finally {
                // Closing may wait. Once the listing is over there is nothing to leave.
                WATCH.launch { leaving.leave() }
            }
        }
        try { runInterruptible(Dispatchers.IO) { use(server, { files, wait -> files.list(folder, MAX_ENTRIES + 1, wait) }, leaving = leaving).first } } finally { watch.cancel() }
    }

    /** [folder]'s entries, [most] of them: one more than are shown, if there are that many. */
    fun list(server: NetworkServer, folder: List<FileName>, most: Int = MAX_ENTRIES + 1): List<ServerEntry> =
        use(server, { files, wait -> files.list(folder, most, wait) }).first

    /** The connection stays open while the stretch does. */
    fun read(server: NetworkServer, file: List<FileName>, position: Long, length: Long?): ServerRead {
        val (read, done) = use(server, { files, _ -> ahead(files, file, position, length) }, keep = true)
        return object : ServerRead by read {
            private var closed = false
            override fun close() {
                read.close()
                synchronized(this) { if (closed) return; closed = true }
                done()
            }
        }
    }

    private fun ahead(files: ServerFiles, file: List<FileName>, position: Long, length: Long?): ServerRead {
        if (!files.parallel) return files.read(file, position, length)
        val first = files.read(file, position, minOf(length ?: Long.MAX_VALUE, AheadRead.PIECE.toLong()))
        if (files.parallel) return AheadRead(files, file, first, position, length)
        // It has just turned out that it gives files whole.
        first.close()
        return files.read(file, position, length)
    }

    /** The app went to the back, or a server was removed or changed. */
    fun closeAll() {
        val all = synchronized(held) { (held.values + alone).also { held.clear(); alone.clear() } }
        all.forEach(::close)
    }

    private fun <T> use(server: NetworkServer, ask: (ServerFiles, FirstAnswer) -> T, keep: Boolean = false, leaving: Leaving? = null): Pair<T, () -> Unit> {
        var again = true
        val wait = leaving?.wait ?: FirstAnswer()
        while (true) {
            val h = synchronized(held) {
                if (leaving == null) held.getOrPut(server) { Held(server) }
                else (held[server]?.takeIf { it.users == 0 }?.also { held.remove(server) } ?: Held(server)).also(alone::add)
            }.also { synchronized(held) { it.users++; it.uses++ } }
            var kept = false
            var cut = false
            var old: Old? = null
            try {
                if (leaving?.takes(h) == false) throw InterruptedException("left")
                val files = synchronized(h) {
                    if (again && h.files != null) old = Old(h, h.files!!)
                    if (h.files != null) wait.begins()
                    h.files ?: open(server, wait).also { h.files = it }
                }
                if (leaving?.takes(h) == false) throw InterruptedException("left")
                val answer = ask(files, wait)
                if (old?.ended() == false) {
                    (answer as? Closeable)?.close()
                    throw NetworkFailure(FailureReason.UNREACHABLE)
                }
                kept = keep
                return answer to { release(h) }
            } catch (e: NetworkFailure) {
                val died = old?.diedEarly() == true
                if (e.reason != FailureReason.UNREACHABLE && e.reason != FailureReason.OTHER) throw e
                drop(h)
                if (!died) throw e
                again = false
                checkInterrupted()
            } catch (e: InterruptedException) {
                cut = true
                throw e
            } finally {
                old?.ended()
                if (leaving != null) giveBack(h, leaving, cut)
                if (!kept) release(h)
            }
        }
    }

    /** Something asked on a connection from before, which is closed if nothing comes in [quietMs]. */
    private inner class Old(h: Held, files: ServerFiles) {
        private val began = System.nanoTime()
        private val heard = files.heard
        /** Null while it is under way; then whether it had to be ended. */
        private val quiet = AtomicReference<Boolean?>()
        private val watch = WATCH.launch {
            delay(quietMs)
            if (files.heard == heard && quiet.compareAndSet(null, true)) drop(h)
        }

        /** False if it was ended from here. */
        fun ended(): Boolean {
            watch.cancel()
            return quiet.compareAndSet(null, false) || quiet.get() == false
        }

        fun diedEarly() = !ended() || (System.nanoTime() - began) / 1_000_000 < quietMs
    }

    /** The connection of a listing that is over is anybody's again, unless there is another by now. */
    private fun giveBack(h: Held, leaving: Leaving, cut: Boolean) {
        val good = leaving.takes(null) && !cut
        val spare = synchronized(held) { !(alone.remove(h) && good && h.files != null && held.putIfAbsent(h.server, h) == null) }
        if (spare) close(h)
    }

    private fun release(h: Held) {
        val uses = synchronized(held) { h.users--; h.uses }
        scope.launch {
            delay(idleMs)
            val idle = synchronized(held) { (h.users == 0 && h.uses == uses && held[h.server] === h).also { if (it) held.remove(h.server) } }
            if (idle) close(h)
        }
    }

    private fun drop(h: Held) {
        synchronized(held) { if (held[h.server] === h) held.remove(h.server); alone.remove(h) }
        close(h)
    }

    private fun close(h: Held) { synchronized(h) { h.files.also { h.files = null } }?.let { runCatching { it.close() } } }

    companion object {
        val shared = Connections()
        private const val LOOK_MS = 250L
        /** Not the scope of the ones above: what waits here is a thread, whatever the clock. */
        private val WATCH = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
