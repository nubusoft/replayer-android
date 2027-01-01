// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nubusoft.replayer.addon.Addons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A file that may be played, and from where. [season] and [episode]: which one, of a release with several. */
data class Wanted(val uri: String, val season: Int?, val episode: Int?, val fromMs: Long)

/**
 * Gets ready what will probably be played (docs/preloading.md; B800–B808 of the shared standard): only where the user rests
 * inside a title, one at a time, the newest wins, and nothing while a film plays except the next episode near its end.
 * [ask] gets the link or the NZB; [read], the parts of the file. All of it on the main thread, and no call waits.
 */
class Preparer<T>(
    private val scope: CoroutineScope,
    private val on: () -> Boolean,
    private val ask: suspend (Wanted) -> T,
    private val read: suspend (Wanted, T, onHeader: () -> Unit) -> Unit,
    /** Its header was read before: there is nothing to show meanwhile. */
    private val known: (String) -> Boolean = { false },
    /** Whether this file may be asked for before Play (B811, B812). */
    private val may: (String) -> Boolean = Addons::mayAhead,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Task(val wanted: Wanted, val closed: Boolean) {
        var job: Job? = null
        var asking = false
        var onlyLink = false
    }

    private var task: Task? = null
    private var leaving: Job? = null
    /** From Play until the player closes. */
    @Volatile var playing = false
        private set
    private var next: String? = null
    /** Where the focus is on the page under the player. */
    private var under: Wanted? = null
    private val ready = HashMap<Wanted, Long>()
    /** A file is only asked for once the one before has let go. */
    private val turn = Mutex()

    /** The file whose header is being read now, for the page to show it. */
    var reading by mutableStateOf<String?>(null)
        private set
    /** Why each file that couldn't be read couldn't, until a read of it works or its page is left (B325). Compose state. */
    data class Failure(val cause: Exception, val gettingLink: Boolean)
    private val failures = mutableStateMapOf<String, Failure>()
    fun failure(uri: String): Exception? = failures[uri]?.cause
    fun failedRead(uri: String) = failures[uri]

    /** How a read of [uri] ended, also one that the page asked for itself. Null: it worked. */
    fun note(uri: String, failure: Exception?, gettingLink: Boolean = false) {
        if (failure == null) failures -= uri else failures[uri] = Failure(failure, gettingLink)
    }

    /** The focus arrived at Play or at a file. */
    fun focus(wanted: Wanted) {
        leaving?.cancel()
        if (playing) under = wanted else if (on()) start(wanted, REST_MS)
    }

    /** The focus left [wanted], or the page closed (null). A moment later, as [play] may come right after. */
    fun leave(wanted: Wanted? = null) {
        leaving?.cancel()
        leaving = scope.launch {
            if (wanted == null || under == wanted) under = null
            delay(LEAVE_MS)
            val t = task
            if (!playing && t?.closed == false && (wanted == null || t.wanted == wanted)) stop()
        }
    }

    /** The page of a title closed. */
    fun left() {
        failures.clear()
        leave()
    }

    /** Before opening [uri] to play it. If its link is on its way it is let finish, and the player waits for that one. */
    fun play(uri: String) {
        playing = true
        next = null
        under = null
        val t = task ?: return
        if (t.asking && t.wanted.uri == uri) t.onlyLink = true else stop()
    }

    /** The player closed; [wanted] is where, or null if there is nothing to go back to: then what the focus is on now. */
    fun closed(wanted: Wanted?) {
        playing = false
        stop()
        val now = under.also { under = null }
        if (!on()) return
        if (wanted != null) start(wanted, REST_MS, closed = true) else if (now != null) start(now, REST_MS)
    }

    /** The next episode, when the one playing is about to end. As often as wished. */
    fun next(wanted: Wanted) {
        if (!playing || !on() || next == wanted.uri) return
        next = wanted.uri
        start(wanted, 0)
    }

    /** Leaves what it was doing. */
    fun stop() {
        task?.job?.cancel()
        task = null
        reading = null
    }

    private fun start(wanted: Wanted, restMs: Long, closed: Boolean = false) {
        if (task?.wanted == wanted) return
        stop()
        if (!may(wanted.uri)) return
        val now = clock()
        ready.values.removeAll { now - it >= Playback.LINK_TTL_MS }
        if (wanted in ready) return
        val t = Task(wanted, closed)
        task = t
        t.job = scope.launch {
            try {
                delay(restMs)
                turn.withLock {
                    t.asking = true
                    if (!closed && !known(wanted.uri)) reading = wanted.uri
                    val asked = ask(wanted)
                    t.asking = false
                    if (t.onlyLink) return@withLock
                    read(wanted, asked) { if (task === t) reading = null }
                    ready[wanted] = clock()
                    note(wanted.uri, null)
                }
            } catch (e: TimeoutCancellationException) {
                if (task === t) note(wanted.uri, e, t.asking)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Silent: Play asks again, and says what went wrong. The list of files marks it.
                if (task === t) note(wanted.uri, e, t.asking)
            } finally {
                if (task === t) { task = null; reading = null }
            }
        }
    }

    companion object {
        /** Passing over a list of files asks for none of them. */
        const val REST_MS = 500L
        const val LEAVE_MS = 100L
    }
}
