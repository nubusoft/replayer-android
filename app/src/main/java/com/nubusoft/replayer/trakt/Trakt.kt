// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import androidx.compose.runtime.mutableStateOf
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.isShared
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

/** What Settings and the phone page show. */
sealed interface TraktState {
    data class Unlinked(val problem: TraktProblem? = null) : TraktState
    /** Asking Trakt for a code. */
    data object Starting : TraktState
    /** Waiting for the user to type [code] at [url]. */
    data class Code(val code: String, val url: String) : TraktState
    /** Approved: what to do with this device's history? */
    data object Choose : TraktState
    /** [first]: the first sync has not finished. [synced]: when the last whole one ended, if any has. */
    data class Linked(val first: Boolean, val busy: Boolean, val problem: TraktProblem?, val synced: Instant?) : TraktState
}

/**
 * The one switch: linked to Trakt or not. Unlinked, no request is ever made. Runs everything off the main thread and
 * one sync at a time; [retryLater] asks for another try once there is a network (WorkManager in the app).
 */
class Trakt(
    private val api: TraktApi,
    private val sync: TraktSync,
    private val queue: TraktQueue,
    private val scope: CoroutineScope,
    private val retryLater: (delaySec: Long) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    /** Compose state. */
    val state = mutableStateOf(settled(null))
    private val running = Mutex()
    private val waiting = AtomicBoolean()
    @Volatile private var linking: Job? = null
    @Volatile private var lastRead: Long? = null

    /** How long the next try has to wait. */
    val waitSec: Long get() = sync.waitSec

    val linked: Boolean get() = state.value is TraktState.Linked

    init {
        api.auth.onLost = { log("unlinked: Trakt ended it"); sync.stop(); state.value = TraktState.Unlinked(TraktProblem.LOST) }
    }

    private fun settled(problem: TraktProblem?, busy: Boolean = false): TraktState = when {
        !api.auth.linked -> TraktState.Unlinked(problem)
        queue.setup == TraktSetup.CHOOSE -> TraktState.Choose
        else -> TraktState.Linked(queue.setup != TraktSetup.DONE, busy, problem, queue.syncedAt)
    }

    /** The app came to the front. At most every few minutes: it happens on every return to it. */
    fun opened() {
        val now = monotonicMs()
        // After a failure, coming back is a new try (standard F188).
        if (!linked || sync.problem != TraktProblem.NETWORK && lastRead?.let { now - it < READ_GAP_MS } == true) return
        lastRead = now
        sync.opened()
        scope.launch { run(read = true) }
    }

    /** Something to send. Calls made before the run starts share it. */
    fun send() {
        if (linked && waiting.compareAndSet(false, true)) scope.launch { run(read = false) }
    }

    fun syncNow() {
        if (!linked) return
        lastRead = monotonicMs()
        sync.byHand()
        state.value = settled(sync.problem, busy = true)
        scope.launch { run(read = true) }
    }

    /** False when something is left for a later try. */
    suspend fun run(read: Boolean): Boolean = running.withLock {
        waiting.set(false)
        if (!linked) return true
        state.value = settled(sync.problem, busy = read)
        val done = withContext(io) { runInterruptible { sync.run(read) } }
        // Unlinked meanwhile: that already set the state.
        if (linked) state.value = settled(sync.problem)
        if (!done && linked) retryLater(waitSec.coerceAtLeast(1))
        done
    }

    /** After a catalog update: titles Trakt has that the catalog lacked may be there now. */
    suspend fun catalogChanged() { if (linked) running.withLock { withContext(io) { sync.catalogChanged() } } }

    /** A playback to report, or null when not linked or Trakt is not to hear of it (standard B998). Of an episode goes no more than what it is. */
    fun playback(key: String, card: TitleCard): TraktPlayback? = when {
        !linked || !isShared(key) -> null
        card.type == MediaType.MOVIE -> TraktPlayback(sync, key, card.title, card.year)
        else -> TraktPlayback(sync, key, null, null)
    }

    /** What the phone page asks for (standard F190). One that no longer fits changes nothing. */
    fun act(action: String) {
        when (action) {
            "link" -> link()
            "cancel" -> cancelLink()
            "merge" -> choose(TraktSetup.MERGE)
            "discard" -> choose(TraktSetup.DISCARD)
            "unlink" -> unlink()
            "sync" -> if ((state.value as? TraktState.Linked)?.busy == false) syncNow()
            else -> throw IllegalArgumentException("no such action")
        }
    }

    /** How the phone page sees it (standard F190). */
    fun toJson(): JSONObject = JSONObject().apply {
        val (name, problem) = when (val s = state.value) {
            is TraktState.Unlinked -> "unlinked" to s.problem
            TraktState.Starting -> "starting" to null
            is TraktState.Code -> { put("code", s.code).put("url", s.url); "code" to null }
            TraktState.Choose -> "choose" to null
            is TraktState.Linked -> { put("first", s.first).put("busy", s.busy).put("synced", s.synced?.toString()); "linked" to s.problem }
        }
        put("state", name).put("problem", problem?.id)
    }

    // --- Linking

    @Synchronized
    fun link() {
        if (state.value !is TraktState.Unlinked) return
        state.value = TraktState.Starting
        val job = scope.launch(io, CoroutineStart.LAZY) {
            val me = coroutineContext.job
            val problem = try {
                val code = api.auth.requestCode()
                if (!show(me, TraktState.Code(code.userCode, code.url))) return@launch
                runInterruptible { waitForApproval(me, code) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TraktException) {
                log("link refused: ${e.problem.id} ${e.status} ${e.error ?: "no error name"}")
                e.problem
            } catch (e: Exception) { // the Keystore refused to seal the tokens
                android.util.Log.w("replayer.trakt", "link failed: ${e.javaClass.simpleName}")
                TraktProblem.RESPONSE
            }
            finishLink(me, problem)
        }
        linking = job
        job.start()
    }

    /** False when the user cancelled [attempt] meanwhile (and maybe started another). */
    @Synchronized private fun show(attempt: Job, s: TraktState): Boolean = (linking === attempt).also { if (it) state.value = s }

    @Synchronized private fun finishLink(attempt: Job, problem: TraktProblem?) { if (linking === attempt) { linking = null; state.value = settled(problem) } }

    @Synchronized
    fun cancelLink() {
        linking?.cancel() ?: return
        linking = null
        state.value = TraktState.Unlinked()
    }

    /** Polls as told until the user answers or the code runs out; a dropped connection just waits for the next try. */
    private fun waitForApproval(attempt: Job, code: DeviceCode): TraktProblem? {
        val end = monotonicMs() + code.expiresInSec * 1000L
        var interval = code.intervalSec * 1000L
        while (true) {
            sleep(interval)
            if (monotonicMs() >= end) return TraktProblem.EXPIRED
            val answer = try {
                api.auth.poll(code)
            } catch (e: TraktException) {
                if (e.problem == TraktProblem.NETWORK) continue else throw e
            }
            when (answer) {
                PollResult.Pending -> Unit
                PollResult.SlowDown -> interval += SLOW_DOWN_MS
                PollResult.Denied -> return TraktProblem.DENIED.also { log("link refused: denied") }
                PollResult.Expired -> return TraktProblem.EXPIRED.also { log("link refused: expired") }
                is PollResult.Granted -> return accept(attempt, answer.tokens)
            }
        }
    }

    @Synchronized
    private fun accept(attempt: Job, tokens: TraktTokens): TraktProblem? {
        if (linking !== attempt) { // cancelled while Trakt was answering
            runCatching { api.auth.revoke(tokens.access) }
            return null
        }
        // Clean state first: linked always means "nothing is sent before the user chooses".
        sync.stop()
        api.auth.save(tokens)
        log("linked")
        return null
    }

    /** The user's answer: [TraktSetup.MERGE] or [TraktSetup.DISCARD]. */
    fun choose(how: TraktSetup) {
        require(how == TraktSetup.MERGE || how == TraktSetup.DISCARD)
        if (state.value != TraktState.Choose) return
        queue.choose(how)
        state.value = settled(null)
        syncNow()
    }

    /** Everything stays on the device; Trakt keeps its data and is told to forget the token. */
    fun unlink() {
        if (state.value !is TraktState.Linked && state.value != TraktState.Choose) return
        val token = api.auth.forget()
        state.value = TraktState.Unlinked()
        log("unlinked")
        scope.launch(io) {
            sync.stop()
            try {
                token?.let(api.auth::revoke)
            } catch (e: TraktException) {
                log("not revoked: ${e.status} ${e.error ?: "no error name"}")
                if (state.value == TraktState.Unlinked()) state.value = TraktState.Unlinked(TraktProblem.NOT_REVOKED)
            }
        }
    }

    /** Never a token, a code, a name or a title. */
    private fun log(what: String) { android.util.Log.i("replayer.trakt", what) }

    companion object {
        val ACTIONS = setOf("link", "cancel", "merge", "discard", "unlink", "sync")
        private const val READ_GAP_MS = 5 * 60_000L
        /** RFC 8628's answer to "slow down". */
        private const val SLOW_DOWN_MS = 5_000L
    }
}
