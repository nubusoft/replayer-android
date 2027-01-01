// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.runtime.mutableIntStateOf
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.nebula.ResolveError
import com.nubusoft.replayer.nebula.ResolveException
import com.nubusoft.replayer.net.httpRequest
import com.nubusoft.replayer.net.isAtHome
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** A film, or one episode of a series, that addons are asked about: by TMDB's id. */
data class FilesOf(val type: MediaType, val tmdb: Long, val season: Int? = null, val episode: Int? = null)

/** How it goes with the files of something ([Addons.state]). */
enum class Asked { NOT, WAITING, FAILED, DONE }

/**
 * The addons of Stremio's kind in use: adding them, keeping them up to date, and their files (standard B942 to B961). What they list is
 * [titles]'. The files are kept in memory, and what was answered about them in [lists] for a day, as their links can be keys (F171).
 */
class Addons(
    private val secrets: () -> Secrets, private val client: AddonClient, titles: (on: () -> List<Addon>) -> AddonTitles,
    private val logo: (address: String, atHome: Boolean) -> String? = ::fetchLogo, private val clock: () -> Long = System::currentTimeMillis,
    private val lists: KeptLists? = null,
) {
    val titles = titles { with(Part.TITLES) }
    /** Goes up as answers about files come. Compose state. */
    val revision = mutableIntStateOf(0)

    val all: List<Addon> get() = secrets().addons
    private fun with(part: Part) = all.filter { it.on(part) }
    val givesFiles get() = with(Part.FILES).isNotEmpty()
    val givesTitles get() = with(Part.TITLES).isNotEmpty()

    /** Asks in the background what the addons say of a title, for a page that is already up. */
    fun look(type: MediaType, tmdb: Long) {
        Thread {
            val before = titles.said(type, tmdb, ask = false)
            if (titles.said(type, tmdb, ask = true) != before) revision.intValue++
        }.apply { isDaemon = true }.start()
    }

    // The list

    /** Reads what is at [typed] and adds it, the last. Blocking. Throws [AddonRefused]. */
    fun add(typed: String): Addon {
        val new = read(typed)
        synchronized(this) {
            if (all.any { it.address == new.address }) throw AddonRefused(Refusal.ALREADY)
            save(all + new)
        }
        return new
    }

    /** The addon at [typed], which can't be one of those [beside], without adding it. Blocking. Throws [AddonRefused]. */
    fun read(typed: String, beside: List<Addon> = all): Addon {
        val address = Addon.addressOf(typed) ?: throw AddonRefused(Refusal.ADDRESS)
        if (beside.any { it.address == address }) throw AddonRefused(Refusal.ALREADY)
        val manifest = client.manifest(address)
        val atHome = isAtHome(URI(address).host)
        return Addon(UUID.randomUUID().toString(), address, true, emptySet(), manifest, clock(), manifest.logo?.let { logo(it, atHome) }, atHome)
    }

    /** The whole list, in its new order. What is left of one that goes, or whose address changes, goes too. */
    @Synchronized fun save(addons: List<Addon>) {
        val before = all
        secrets().setAddons(addons)
        fun lists(of: List<Addon>) = of.filter { it.on(Part.TITLES) }.map { Triple(it.id, it.address, it.manifest.lists) }
        if ((lists(addons) - lists(before).toSet()).isNotEmpty()) titles.forget()
        val gone = before.filter { b -> addons.none { it.id == b.id && it.address == b.address } }.map { it.id }.toSet()
        answers.keys.removeAll { it.first in gone }
        lists?.let { kept -> before.filter { b -> b.id in gone || b.on(Part.FILES) && addons.none { it.id == b.id && it.on(Part.FILES) } }.forEach { kept.forgetFrom(it.id) } }
        // Not in the way of whoever saves, who may be the main thread.
        if (gone.isNotEmpty()) Thread { titles.keepOnly(addons.map { it.id } - gone) }.start()
        revision.intValue++
    }

    /** [change] of the addon that has this [id], if it is still there. */
    @Synchronized fun change(id: String, change: (Addon) -> Addon) {
        if (all.any { it.id == id }) save(all.map { if (it.id == id) change(it) else it })
    }

    /** Reads the manifest of [addon] again (B941). A failure keeps the one there is, and is thrown as [AddonRefused]. Blocking. */
    fun check(addon: Addon) {
        val manifest = client.manifest(addon.address)
        val picture = if (manifest.logo == addon.manifest.logo && addon.logo != null) addon.logo else manifest.logo?.let { logo(it, addon.atHome) }
        change(addon.id) { if (it.address == addon.address) it.copy(manifest = manifest, readAt = clock(), logo = picture) else it }
    }

    /** Those whose manifest was read more than a day ago (F164), or before its lists' names were kept. Whether any changed what it gives. Blocking. */
    fun refresh(): Boolean {
        lists?.prune()
        val before = all.map { it.manifest }
        AddonTitles.allOf(all.filter { it.enabled && (clock() - it.readAt !in 0 until DAY_MS || it.manifest.lists.any { l -> l.name == null }) }.map { a -> { try { check(a) } catch (_: AddonRefused) { } } })
        return before != all.map { it.manifest }
    }

    // Files

    private class Answer(val files: List<AddonFile>, val until: Long, val failure: ResolveError?)

    private val answers = ConcurrentHashMap<Pair<String, FilesOf>, Answer>()
    private val waiting = ConcurrentHashMap.newKeySet<FilesOf>()
    /** One question at a time to each addon about each thing: the second to ask finds the answer. */
    private val locks = ConcurrentHashMap<Pair<String, FilesOf>, ReentrantLock>()
    /** What each file that was seen, or that is kept as left, is of: to ask again for its link (F169). */
    private val about = ConcurrentHashMap<String, FilesOf>()

    /** The addons that can be asked for files of [of]'s type, in the person's order. */
    private fun asked(of: FilesOf) = with(Part.FILES).filter { of.type in it.manifest.stream!!.types }

    /** Whether some addon gives files of [type]. */
    fun givesFiles(type: MediaType) = with(Part.FILES).any { type in it.manifest.stream!!.types }

    /** Every file of [of] that is known of now, asking nobody. */
    fun files(of: FilesOf): List<Source> = with(Part.FILES).flatMapIndexed { i, a -> answers[a.id to of]?.files.orEmpty().map { it.source.copy(order = i + 1) } }

    /** Every file known of the title of [of], of any of its episodes. */
    fun filesOfAny(type: MediaType, tmdb: Long): List<Source> =
        answers.keys.map { it.second }.filter { it.type == type && it.tmdb == tmdb }.distinct().flatMap(::files)

    fun state(of: FilesOf): Asked {
        val addons = asked(of)
        val told = addons.map { answers[it.id to of] }
        return when {
            of in waiting -> Asked.WAITING
            told.any { it == null } -> Asked.NOT
            told.any { it!!.failure != null } && told.all { it!!.files.isEmpty() } -> Asked.FAILED
            else -> Asked.DONE
        }
    }

    /** Asks for the files of [of] those whose answer isn't good any longer, together (B957). [retry]: also those that just failed. */
    suspend fun ask(of: FilesOf, retry: Boolean = false) {
        val addons = asked(of).filter { a -> answers[a.id to of]?.let { it.until <= clock() || retry && it.failure != null } != false }
        if (addons.isEmpty()) return
        waiting += of
        revision.intValue++
        try {
            if (lists != null && withContext(Dispatchers.IO) { addons.map { recall(it, of) }.any { it } }) revision.intValue++
            coroutineScope {
                val turns = Semaphore(AT_ONCE)
                for (a in addons) launch {
                    turns.withPermit { runInterruptible(Dispatchers.IO) { ask(a, of, retry) } }
                    revision.intValue++
                }
            }
        } finally {
            waiting -= of
            revision.intValue++
        }
    }

    /** Shows what [addon] said of [of] another day until it is asked, which anything that opens one of these files waits for too. Whether there is any. Blocking. */
    private fun recall(addon: Addon, of: FilesOf): Boolean {
        val key = addon.id to of
        if (answers.containsKey(key)) return false
        val files = lists?.get(addon.id, of)?.let { filesOf(it, addon.id, of.season, of.episode) }?.ifEmpty { null } ?: return false
        if (!isThere(addon)) return false
        for (f in files) about[f.source.uri] = of
        return answers.putIfAbsent(key, Answer(files, 0, null)) == null
    }

    private fun isThere(addon: Addon) = all.any { it.id == addon.id && it.address == addon.address && it.on(Part.FILES) }

    /** The empty storage (B807) has none of what was kept. Blocking. */
    fun emptyLists() { lists?.empty() }

    /** The answer of [addon] about [of], asked for unless there is one that is still good. Blocking. */
    private fun ask(addon: Addon, of: FilesOf, again: Boolean): Answer {
        val lock = locks.getOrPut(addon.id to of) { ReentrantLock() }
        lock.lockInterruptibly()
        return try { askNow(addon, of, again) } finally { lock.unlock() }
    }

    private fun askNow(addon: Addon, of: FilesOf, again: Boolean): Answer {
        val key = addon.id to of
        var body: ByteArray? = null
        answers[key]?.takeIf { it.until > clock() && !(again && it.failure != null) }?.let { return it }
        val answer = try {
            val id = idOf(addon, of)
            // Of one that it can't be asked about by any id, it has none.
            if (id == null) Answer(emptyList(), clock() + AddonClient.FILES_SILENT, null) else {
                val told = client.files(addon, of.type, id)
                val files = filesOf(told.body, addon.id, of.season, of.episode)
                if (!files.isNullOrEmpty()) body = told.body
                if (files == null) failure(ResolveError.BAD_RESPONSE)
                else Answer(files, clock() + AddonClient.lasts(told.cacheControl, AddonClient.FILES, AddonClient.FILES_SILENT), null)
            }
        } catch (e: ResolveException) {
            failure(e.error)
        } catch (_: IOException) {
            failure(ResolveError.NETWORK)
        }
        if (!isThere(addon)) return answer
        // As long as nothing better came: a failure doesn't take away what is on screen.
        val kept = answers[key]
        val shown = if (answer.failure != null && kept?.files?.isNotEmpty() == true) Answer(kept.files, answer.until, answer.failure) else answer
        if (answers.size >= MOST) answers.entries.sortedBy { it.value.until }.take(MOST / 4).forEach { answers.remove(it.key) }
        answers[key] = shown
        for (f in answer.files) about[f.source.uri] = of
        // Shown before it is kept, which takes a moment.
        revision.intValue++
        if (body != null) lists?.put(addon.id, of, body) { isThere(addon) } else if (answer.failure == null) lists?.forget(addon.id, of)
        answer.files.filter { it.source.playable }.let { all -> all.filterNot { it.source.threeD }.ifEmpty { all } }.ifEmpty { null }?.let { playable ->
            titles.noteBest(addon, of.type, of.tmdb, playable.maxOf { it.source.quality }, playable.any { it.source.hdr })
        }
        return shown
    }

    private fun failure(why: ResolveError) = Answer(emptyList(), clock() + AddonClient.FAILED, why)

    /** What [addon] is asked by for the files of [of] (F166); null if nothing tells it. */
    private fun idOf(addon: Addon, of: FilesOf): String? {
        val stream = addon.manifest.stream ?: return null
        // An id of its own is what its own files go by, whatever it says of others.
        if (of.season != null && of.episode != null) {
            titles.videos(addon, of.tmdb).firstOrNull { it.season == of.season && it.episode == of.episode }?.let { return it.id }
        }
        val own = titles.ownId(addon, of.type, of.tmdb)
        val id = (if (own != null) own.takeIf { stream.takes(of.type, it) }
            else stream.idFor(of.type, of.tmdb) { titles.imdbOf(addon, of.type, of.tmdb) } ?: titles.listedId(addon, of.type, of.tmdb)?.takeIf { stream.takes(of.type, it) }) ?: return null
        return if (of.season != null && of.episode != null) "$id:${of.season}:${of.episode}" else id
    }

    /** The best of its files, once they were asked for, whoever the title came from (B953). */
    fun best(type: MediaType, tmdb: Long) = with(Part.FILES).ifEmpty { null }?.let { titles.best(type, tmdb, it) }

    /** The file at [uri] is one of [of]: said by whoever kept it. */
    fun note(uri: String, of: FilesOf) { if (isOne(uri)) about[uri] = of }

    fun of(uri: String): Addon? = of(uri, all)

    /** The file at [uri], from its addon's list, asked for again if it isn't at hand (B960). Blocking. Throws [ResolveException]. */
    fun file(uri: String): AddonFile {
        val addon = of(uri)?.takeIf { it.on(Part.FILES) } ?: throw ResolveException(ResolveError.NOT_AVAILABLE)
        val of = about[uri] ?: throw ResolveException(ResolveError.NOT_AVAILABLE)
        val answer = ask(addon, of, again = true)
        if (answer.failure != null) throw ResolveException(if (answer.failure == ResolveError.BAD_RESPONSE) ResolveError.NETWORK else answer.failure)
        val file = answer.files.firstOrNull { it.source.uri == uri } ?: throw ResolveException(ResolveError.NOT_AVAILABLE)
        if (!file.source.secure) throw ResolveException(ResolveError.INSECURE)
        return file
    }

    /** Whether the file at [uri] may be opened before Play (B812), by what its addon last said: never one that isn't ready, which would set a download going. */
    private fun mayAhead(uri: String): Boolean {
        val answer = about[uri]?.let { of -> of(uri)?.let { answers[it.id to of] } } ?: return false
        return ahead() && answer.files.any { it.source.uri == uri && it.source.ready }
    }

    /** Whether the file at [uri], of [of], is in its addon's list no longer, or the addon isn't there: another is played in its place (F169). Blocking. */
    fun isGone(uri: String, of: FilesOf): Boolean {
        val answer = ask(of(uri) ?: return true, of, again = false)
        return answer.failure == null && answer.files.none { it.source.uri == uri }
    }

    /** The link of the file at [uri] turned out dead: its addon is asked again before another is given. */
    fun forget(uri: String) {
        val addon = of(uri) ?: return
        about[uri]?.let { of -> answers.computeIfPresent(addon.id to of) { _, a -> Answer(a.files, 0, a.failure) } }
    }

    companion object {
        const val SCHEME = "addon:"
        /** Whether [uri] is of an addon's file (F169). */
        fun isOne(uri: String) = uri.startsWith(SCHEME)

        /** The one of [addons] that has the file at [uri]. */
        fun of(uri: String, addons: List<Addon>) = addons.firstOrNull { uri.startsWith("$SCHEME${it.id}/") }

        /** In the place of a file of an episode that nobody was asked about yet: which one plays is known once they are. */
        const val UNASKED = SCHEME

        /** The app's own; none in a test that doesn't put one. */
        var shared: Addons? = null

        /** The setting that lets files of addons be opened before Play (B812). Set by [com.nubusoft.replayer.ReplayerApp] at start; off without it. */
        var ahead: () -> Boolean = { false }

        /** Whether the file at [uri] may be opened before Play: any but an addon's, and of those as [ahead] and the addon say. Asks nobody. */
        fun mayAhead(uri: String) = !isOne(uri) || shared?.mayAhead(uri) == true

        /** The same once its addon was asked again, if it was due. Blocking. */
        fun mayAheadNow(uri: String) = !isOne(uri) || ahead() && shared?.file(uri)?.source?.ready == true

        private const val AT_ONCE = 6
        private const val MOST = 300
        private const val DAY_MS = 24 * 60 * 60_000L
    }
}

private const val LOGO_BYTES = 1L shl 20
private const val LOGO_MS = 10_000L
private const val LOGO_SIDE = 96
private const val LOGO_KEPT = 64 * 1024

/** The picture at [address] as it is kept (F170): a small PNG in Base64. Null if it can't be had, or is in the home network and its addon wasn't [atHome] (F175). Blocking. */
private fun fetchLogo(address: String, atHome: Boolean): String? = try {
    val out = ByteArrayOutputStream()
    if (httpRequest(address, out, LOGO_BYTES, wholeMs = LOGO_MS, mayReach = { atHome || !isAtHome(it) }) == 200) smallLogo(out.toByteArray()) else null
} catch (e: InterruptedException) {
    throw e
} catch (_: Exception) {
    null
}

internal fun smallLogo(bytes: ByteArray): String? {
    fun at(i: Int, text: String) = bytes.size >= i + text.length && text.indices.all { bytes[i + it] == text[it].code.toByte() }
    val known = at(1, "PNG\r\n") || bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() || at(0, "RIFF") && at(8, "WEBP")
    if (!known) return null
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
    val longest = maxOf(size.outWidth, size.outHeight)
    if (minOf(size.outWidth, size.outHeight) <= 0 || longest > 8192) return null
    val read = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(maxOf(1, longest / LOGO_SIDE)) }) ?: return null
    val scale = minOf(1f, LOGO_SIDE.toFloat() / maxOf(read.width, read.height))
    val small = if (scale == 1f) read else Bitmap.createScaledBitmap(read, maxOf(1, (read.width * scale).toInt()), maxOf(1, (read.height * scale).toInt()), true)
    val out = ByteArrayOutputStream()
    small.compress(Bitmap.CompressFormat.PNG, 100, out)
    return if (out.size() <= LOGO_KEPT) Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP) else null
}
