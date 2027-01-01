// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import androidx.compose.runtime.mutableStateOf
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.nebula.Boot
import com.nubusoft.replayer.nebula.CatalogCounts
import com.nubusoft.replayer.nebula.HttpsTransport
import com.nubusoft.replayer.nebula.NebulaError
import com.nubusoft.replayer.nebula.NebulaException
import com.nubusoft.replayer.nebula.NebulaSync
import com.nubusoft.replayer.nebula.SyncProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** What the UI shows about the catalog. */
sealed interface CatalogState {
    data object Empty : CatalogState
    data class Syncing(val progress: SyncProgress?) : CatalogState
    data class Ready(val repo: CatalogRepository) : CatalogState
    data class Failed(val error: NebulaException, val repo: CatalogRepository?) : CatalogState
}

/** Why the last update of [boot]'s catalog failed. [online]: whether there was a network then; [byHand]: somebody asked for it. */
class SyncFailure(val boot: Boot, val error: NebulaException, val online: Boolean, val byHand: Boolean) {
    /** The error by its kind, never its words: they may hold an address. */
    fun toJson(): JSONObject = JSONObject().put("error", error.error.name).put("noSpace", error.noSpace).put("online", online).put("byHand", byHand)

    companion object {
        fun parse(boot: Boot, o: JSONObject) = SyncFailure(
            boot, NebulaException(NebulaError.valueOf(o.getString("error")), if (o.getBoolean("noSpace")) "ENOSPC" else ""), o.getBoolean("online"), o.getBoolean("byHand"),
        )
    }
}

/**
 * The local catalog and its sync. One per process. [state] is Compose state. After a sync that changed the file,
 * the old read connection is closed and a new one opened on the swapped-in catalog.
 */
private const val TAG = "replayer.sync"

class CatalogStore(
    dataDir: File, userAgent: String, private val scope: CoroutineScope,
    private val online: () -> Boolean = { true },
    /** What is kept of [failure] when the app closes. */
    private val keep: (SyncFailure?) -> Unit = {},
    /** After each sync that worked, also when there was nothing new. */
    private val onUpdated: (CatalogCounts) -> Unit = {},
) {
    /** Each time that what can be read is another. */
    var onOpened: () -> Unit = {}
    private val sync = NebulaSync(HttpsTransport(userAgent), dataDir)
    val state = mutableStateOf<CatalogState>(CatalogState.Empty)

    /** Open while there is no catalog to show and an addon gives files. Compose state. */
    private val beside = mutableStateOf<CatalogRepository?>(null)

    /** Where a title is searched for on TMDB and opened: [current], or without one what addons can be asked about (standard B358). */
    val titles: CatalogRepository? get() = current ?: beside.value

    /** Non-null while any sync runs (first or background): the progress for the top-left indicator. */
    val syncing = mutableStateOf<SyncProgress?>(null)

    /** Until an update works (standard B157). */
    val failure = mutableStateOf<SyncFailure?>(null)
    private var job: Deferred<Boolean>? = null
    /** Whether the running one was asked for by hand, from its start or since. */
    @Volatile private var byHand = false
    /** Origin being asked for the first time, with nothing else to show. */
    private var asking: Job? = null
    /** Changes one at a time: else a slow answer about an earlier one would replace what a later one shows. */
    private val reloading = Mutex()

    /** After a provider changed: shows what is on disk of those switched on, then syncs [update], for a Nebula switched on again. */
    fun reload(byHand: Boolean = false, update: () -> Boot? = { null }) {
        scope.async {
            if (!Playback.secrets.nebulaEnabled) job?.cancel()
            reloading.withLock {
                job?.join()
                val old = current
                open()
                old?.close()
                update()?.let { refresh(it, byHand) }
            }
        }
    }

    /** In the background, while [repo] is open: the genres and sagas of titles whose provider doesn't say them. */
    private fun learn(repo: CatalogRepository) {
        scope.launch(Dispatchers.IO) { for (new in repo.news) runInterruptible { runCatching { repo.learn() }.onFailure { if (it is InterruptedException) throw it } } }
    }

    /** Opens what's on disk (no network). */
    suspend fun open() {
        asking?.cancel()
        val (repo, shows, files) = withContext(Dispatchers.IO) {
            val repo = runCatching { CatalogRepository.combined(sync.dbFile) }.getOrNull()
            Triple(repo, repo != null && (repo.hasNebula || repo.hasNetwork || runCatching { repo.hasKept() }.getOrDefault(false)),
                if (repo == null) runCatching { CatalogRepository.ofFiles(sync.dbFile) }.getOrNull() else null)
        }
        state.value = when {
            repo != null -> if (shows) CatalogState.Ready(repo) else CatalogState.Syncing(null)
            // What is kept of it can't be read.
            Playback.secrets.originEnabled -> CatalogState.Failed(NebulaException(NebulaError.STORAGE, "Origin can't be read"), null)
            else -> CatalogState.Empty
        }
        val before = beside.value
        // One that waits for its provider's answer can already say what TMDB has.
        beside.value = files ?: repo?.takeIf { !shows && MediaType.entries.any(it::canAsk) }
        if (before !== current) before?.close()
        repo?.let(::learn)
        onOpened()
        if (repo != null && !shows) asking = scope.launch(start = CoroutineStart.UNDISPATCHED) { ask(repo) }
    }

    /** Shows Origin's catalog once it answers. If it doesn't, that is an error (standard B154), unless Nebula's is on its way. */
    internal suspend fun ask(repo: CatalogRepository) {
        try {
            val answers = runInterruptible(Dispatchers.IO) { repo.answers() }
            synchronized(state) {
                if (current != null) return
                if (answers) state.value = CatalogState.Ready(repo)
                else if (state.value is CatalogState.Syncing && job?.isActive != true) state.value = CatalogState.Failed(NebulaException(NebulaError.NETWORK, "Origin doesn't answer"), null)
            }
        } finally {
            if (current !== repo && beside.value !== repo) repo.close()
        }
    }

    /** The catalog that can be read now, also while a sync runs or after one failed. */
    val current: CatalogRepository?
        get() = when (val s = state.value) {
            is CatalogState.Ready -> s.repo
            is CatalogState.Failed -> s.repo
            else -> null
        }

    /**
     * Brings the catalog up to date in the background. While a sync is running it starts nothing and returns that
     * one, so the app opening and the background worker never run two at once. The result is false if it failed.
     * With Nebula switched off it asks nothing.
     */
    fun refresh(boot: Boot, byHand: Boolean = false): Deferred<Boolean> {
        if (!Playback.secrets.nebulaEnabled) return CompletableDeferred(true)
        job?.takeIf { it.isActive }?.let {
            if (byHand) this.byHand = true
            return it
        }
        this.byHand = byHand
        fun failed(e: NebulaException) {
            failure.value = SyncFailure(boot, e, online(), this.byHand).also(keep)
            state.value = CatalogState.Failed(e, current)
        }
        // Keep showing the catalog we have while syncing; only an empty app shows the progress screen.
        if (current == null) state.value = CatalogState.Syncing(null)
        syncing.value = SyncProgress.Checking
        val started = scope.async {
            try {
                val summary = withContext(Dispatchers.IO) {
                    // Time per phase in the log, to see where a slow sync spends it (no URLs or keys logged).
                    val start = System.nanoTime()
                    var phase: String? = null
                    var phaseStart = start
                    fun ms(from: Long) = (System.nanoTime() - from) / 1_000_000
                    runInterruptible {
                        sync.refresh(boot) { p ->
                            val name = p::class.simpleName
                            if (name != phase) {
                                phase?.let { android.util.Log.i(TAG, "sync phase $it: ${ms(phaseStart)} ms") }
                                phase = name
                                phaseStart = System.nanoTime()
                            }
                            syncing.value = p
                            synchronized(state) { if (current == null) state.value = CatalogState.Syncing(p) }
                        }
                    }.also {
                        phase?.let { android.util.Log.i(TAG, "sync phase $it: ${ms(phaseStart)} ms") }
                        android.util.Log.i(TAG, "sync total: ${ms(start)} ms, updated=${it.updated}")
                    }
                }
                // Origin's may have come meanwhile.
                val before = current
                // Also when Nebula was just added again and its catalog on disk was already the newest.
                if (summary.updated || before == null || Playback.secrets.nebulaEnabled && !before.hasNebula) {
                    val repo = withContext(Dispatchers.IO) { CatalogRepository.combined(sync.dbFile) }
                    before?.close()
                    repo?.let(::learn)
                    state.value = repo?.let { CatalogState.Ready(it) } ?: CatalogState.Empty
                }
                failure.value = null
                keep(null)
                onUpdated(summary.counts)
                true
            } catch (e: NebulaException) {
                android.util.Log.w(TAG, "sync failed: ${e.error} < ${e.cause?.javaClass?.simpleName}")
                failed(e)
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Anything else (no space, no memory): said, instead of showing progress for ever.
                android.util.Log.w(TAG, "sync failed: ${e.javaClass.simpleName}")
                failed(NebulaException(NebulaError.STORAGE, "sync failed: ${e.javaClass.simpleName}", e))
                false
            } finally {
                syncing.value = null
            }
        }
        job = started
        return started
    }
}
