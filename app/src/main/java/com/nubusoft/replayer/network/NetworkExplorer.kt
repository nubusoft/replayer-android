// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import androidx.compose.runtime.mutableStateMapOf
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.net.checkInterrupted
import com.nubusoft.replayer.player.FileFacts
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.player.NETWORK_URL
import java.time.Year
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Explores the folders in the catalog (B915 to B919), one at a time, while the app is in front. [search]: null without a TMDB key.
 *
 * [header]: reads what a file is, for good; null when it can't, and a [NetworkFailure] when it is the server that doesn't answer.
 * [onChanged]: what the catalog shows may be other. Main thread.
 */
class NetworkExplorer(
    private val scope: CoroutineScope, private val prefs: UserPrefs, private val titles: NetworkTitles, private val servers: () -> List<NetworkServer>,
    private val search: () -> TitleSearch?, private val header: suspend (uri: String, link: ResolvedLink) -> FileFacts?, private val onChanged: () -> Unit,
    private val connections: Connections = Connections.shared,
) {
    /** Files seen so far in each folder that is being explored, or waits for its turn. Compose state. */
    val seen = mutableStateMapOf<String, Int>()
    private val jobs = HashMap<String, Job>()
    /** Those of them that the user stopped. */
    private val cancelled = HashSet<Job>()
    private val turn = Mutex()
    /** The app is in front: the catalog's update may run without it, in the background. */
    private var shown = false

    /** Another one when a [result] may be other. Compose state. */
    val revision get() = titles.revision.intValue
    fun result(folder: String) = titles.result(folder)
    /** As [NetworkTitles.leftOut]. */
    fun leftOut(folder: String, after: String = "") = titles.leftOut(folder, after)
    /** As [NetworkTitles.unread]. */
    fun unread(folder: String) = titles.unread(folder)

    fun explore(folder: LibraryFolder) {
        if (jobs[folder.id]?.isActive == true) return
        if (!shown) { scope.launch(Dispatchers.IO) { titles.begin(folder.id) }; return }
        seen[folder.id] = 0
        val before = jobs[folder.id]
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                before?.join()
                withContext(NonCancellable + Dispatchers.IO) { titles.begin(folder.id) }
                turn.withLock { explored(folder) }
            } catch (e: CancellationException) {
                if (cancelled.remove(job)) withContext(NonCancellable + Dispatchers.IO) { titles.done(folder.id) }
                throw e
            } catch (e: Exception) {
                // One without a fingerprint accepted is asked about in the Network tab.
                withContext(NonCancellable + Dispatchers.IO) { titles.failed(folder.id, (e as? NetworkFailure)?.reason ?: FailureReason.OTHER) }
            } finally {
                if (jobs[folder.id] === job) { jobs -= folder.id; seen -= folder.id }
            }
        }
        jobs[folder.id] = job
        job.start()
    }

    /** The user stops it: what the folder had stays, and it doesn't start over by itself (B915). */
    fun cancel(folder: LibraryFolder) {
        val job = jobs[folder.id]?.takeIf { it.isActive } ?: return
        cancelled += job
        seen -= folder.id
        job.cancel()
    }

    private suspend fun explored(folder: LibraryFolder) {
        val server = servers().firstOrNull { it.id == folder.at.server } ?: throw NetworkFailure(FailureReason.PATH)
        val search = search() ?: throw NetworkFailure(FailureReason.OTHER)
        // Everything goes through the database, some files at a time: a folder may hold any number of them.
        val unread = HashMap<String, FailureReason>()
        runInterruptible(Dispatchers.IO) {
            titles.clear(folder.id)
            val series = HashSet<List<String>>()
            var count = 0
            explore(folder.at.path, { connections.list(server, it, ALL) }, { path, why -> unread[NetworkAddress(folder.at.server, path).toString()] = why }) { files ->
                count += files.size
                val now = count
                scope.launch { if (folder.id in seen) seen[folder.id] = now }
                val some = files.filter { f -> mayBeTitle(f.path.map { it.text }) }
                series += seriesFolders(some.map { f -> f.path.map { it.text } })
                if (some.isNotEmpty()) titles.put(folder.id, some.map { LibraryFile(NetworkAddress(folder.at.server, it.path).toString(), it.size, null, null, null, null, it.changed) })
            }
            allOf({ titles.found(folder.id, it) }) { files -> titles.put(folder.id, files.mapNotNull { recognised(folder, it, series, search) }) }
        }
        // Taken out of the catalog meanwhile.
        if (prefs.networkLibrary.none { it.id == folder.id }) return
        val headers = prefs.networkLibrary.any { it.id == folder.id && it.headers }
        runInterruptible(Dispatchers.IO) { titles.save(folder.id, pending = headers, unread) }
        onChanged()
        if (!headers) return
        var corrected = false
        try {
            allOf({ after -> withContext(Dispatchers.IO) { titles.saved(folder.id, after) } }) { files -> for (f in files) {
                if (FileFactsStore.has(f.uri)) continue
                val path = NetworkAddress.parse(f.uri)?.path ?: continue
                // Its folder isn't listed again for each: exploring has just done it.
                runInterruptible(Dispatchers.IO) { FileFactsStore.listed(f.uri, f.size, f.changed, opened = true) }
                val read = header(f.uri, ResolvedLink(NETWORK_URL, path.last().text, server.name, network = NetworkFile(server, path, connections))) ?: continue
                runInterruptible(Dispatchers.IO) { titles.correct(f.uri, read) }
                corrected = true
            } }
        } catch (_: NetworkFailure) {
            // The server has gone: the rest, the next time.
        }
        withContext(Dispatchers.IO) { titles.done(folder.id) }
        if (corrected) onChanged()
    }

    /** Page by page, each by the address of the last file of the one before. */
    private inline fun allOf(page: (after: String) -> List<LibraryFile>, what: (List<LibraryFile>) -> Unit) {
        var files = page("")
        while (files.isNotEmpty()) { what(files); files = page(files.last().uri) }
    }

    /** TMDB is only asked about what is new (F142). Blocking. */
    private fun recognised(folder: LibraryFolder, f: LibraryFile, series: Set<List<String>>, search: TitleSearch): LibraryFile? {
        checkInterrupted()
        val path = NetworkAddress.parse(f.uri)?.path?.map { it.text } ?: return null
        FileFactsStore.listed(f.uri, f.size, f.changed)
        val facts = namedFacts(path.last()).with(FileFactsStore.of(f.uri))
        val name = named(path, Year.now().value, series)
        // One that was a film may not be any more: the first episode came to its folder.
        if (name != null) titles.known(folder.id, f.uri)?.let { return LibraryFile(f.uri, f.size, it.title, it.season, it.episode, facts, f.changed) }
        val title = name?.let { n -> titles.answer(search.keyOf(n)) { search.find(n) } }
        return LibraryFile(f.uri, f.size, title, name?.season?.takeIf { title != null }, name?.episode?.takeIf { title != null }, facts, f.changed)
    }

    /**
     * The file at [uri] was played as a file and is left to be gone on with: TMDB is asked once what it is, for its card alone (B909).
     * Without an answer, the next time it is played.
     */
    fun played(uri: String) {
        scope.launch(Dispatchers.IO) {
            try {
                if (uri !in titles.played()) runInterruptible { look(uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Neither the server nor TMDB is needed for its card.
            }
        }
    }

    private fun look(uri: String) {
        val address = NetworkAddress.parse(uri) ?: return
        val path = address.path.map { it.text }
        if (!mayBeTitle(path)) return
        val search = search() ?: return
        val series = HashSet<List<String>>()
        doubtfulFolder(path)?.let { count ->
            val server = servers().firstOrNull { it.id == address.server } ?: return
            // A folder that can't be read may be the one that says it.
            explore(address.path.take(count), { connections.list(server, it, ALL) }, { _, why -> throw NetworkFailure(why) }) { files ->
                series += seriesFolders(files.map { f -> f.path.map { it.text } }.filter(::mayBeTitle))
            }
        }
        val name = named(path, Year.now().value, series) ?: return
        val title = titles.answer(search.keyOf(name)) { search.find(name) } ?: return
        titles.putPlayed(uri, title, name.season, name.episode)
    }

    private fun NamedFacts.with(read: FileFacts?) = if (read == null) this else copy(quality = read.quality.takeIf { it != Quality.UNKNOWN } ?: quality, hdr = read.hdr != null)

    /** The folder leaves the catalog, with its titles; the resume points stay (B934). */
    fun remove(folder: LibraryFolder) {
        prefs.networkLibrary = prefs.networkLibrary.filter { it.id != folder.id }
        dropped()
    }

    /** Some folder isn't in the catalog any more. */
    fun dropped() {
        val left = prefs.networkLibrary.map { it.id }
        for (id in jobs.keys - left.toSet()) jobs[id]?.cancel()
        val there = servers().map { it.id }
        scope.launch { withContext(Dispatchers.IO) { titles.keepOnly(left); titles.keepPlayed(there) }; onChanged() }
    }

    /** The app went to the back: what was being explored starts over next time (B919). */
    fun stop() {
        shown = false
        jobs.values.toList().forEach { it.cancel() }
    }

    /** The app came to the front. [due]: whether a time was long enough ago for the catalog to be updated; null if Nebula's update says it. */
    fun start(due: ((Long) -> Boolean)?) {
        shown = true
        scope.launch {
            for (f in prefs.networkLibrary) {
                val last = withContext(Dispatchers.IO) { titles.result(f.id) }
                if (last == null || last.pending || f.auto && due?.invoke(last.atMs) == true) explore(f)
            }
        }
    }

    /** The catalog was updated (B918). In the background it is left for when the app opens. */
    fun catalogUpdated() = prefs.networkLibrary.filter { it.auto }.forEach(::explore)

    companion object {
        /** The app's own; none in a test that doesn't put one. */
        var shared: NetworkExplorer? = null
        /** Of one folder: every one. */
        private const val ALL = Int.MAX_VALUE - 1
    }
}
