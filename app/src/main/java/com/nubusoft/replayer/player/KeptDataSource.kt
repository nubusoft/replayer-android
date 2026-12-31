// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.nubusoft.replayer.data.Kept
import com.nubusoft.replayer.data.KeptStore
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.network.NetworkDataSource
import com.nubusoft.replayer.usenet.NzbFile
import com.nubusoft.replayer.usenet.UsenetDataSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

internal const val KEPT_BLOCK = 512 * 1024

/** Of one film: 15 seconds at 70 Mbps, and never more than a quarter of the room that everything shares. */
private const val KEPT_MOST = 128L shl 20

/** A release's name may be another's too: the list of its parts isn't. */
fun keptAs(file: NzbFile): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (s in file.segments) hash.update(s.messageId.toByteArray())
    return "usenet:" + hash.digest().joinToString("") { "%02x".format(it) }
}

/**
 * The parts of a film on disk (docs/preloading.md), for opening it again at once: its header and index, and the seconds after
 * where it was left. Whole blocks of the file, each a file of [KeptStore]'s, so an app killed halfway leaves only whole ones.
 */
class KeptFilm private constructor(private val store: KeptStore, private val key: String, val length: Long, private var blocks: List<Long>) {
    private var last = -1L
    private var bytes = ByteArray(0)

    fun range(block: Long) = block * KEPT_BLOCK until minOf((block + 1) * KEPT_BLOCK, length)

    /** Null when that place isn't here. */
    fun block(n: Long): ByteArray? {
        if (n == last) return bytes
        if (n !in blocks) return null
        val found = store.get(KeptStore.PARTS, name(n))?.takeIf { it.size.toLong() == range(n).run { last - first + 1 } }
        if (found == null) { blocks -= n; return null }
        last = n; bytes = found
        return found
    }

    /** [now]: the blocks read this time, newest last. The earlier ones go as these need their room ([most] in all). */
    fun put(n: Long, data: ByteArray, now: List<Long>, most: Int): Boolean {
        last = n; bytes = data
        if (!store.put(KeptStore.PARTS, name(n), data)) return false
        val all = now + blocks.filter { it !in now }
        all.drop(most).forEach { store.remove(KeptStore.PARTS, name(it)) }
        blocks = all.take(most)
        // Written down each time: the app may be killed at any moment.
        return store.put(KeptStore.PARTS, key, JSONObject().put("length", length).put("blocks", JSONArray(blocks)).toString().toByteArray())
    }

    /** The server has another file now. */
    fun forget() {
        blocks.forEach { store.remove(KeptStore.PARTS, name(it)) }
        store.remove(KeptStore.PARTS, key)
        blocks = emptyList(); last = -1
    }

    /** With the file's length, so a block that outlived its film's list can't pass for another file's. */
    private fun name(n: Long) = "$key\n$length\n$n"

    companion object {
        fun find(store: KeptStore, key: String): KeptFilm? = runCatching {
            val o = JSONObject(store.get(KeptStore.PARTS, key)!!.decodeToString())
            val list = o.getJSONArray("blocks")
            KeptFilm(store, key, o.getLong("length"), (0 until list.length()).map(list::getLong)).takeIf { it.length > 0 }
        }.getOrNull()

        fun new(store: KeptStore, key: String, length: Long) = KeptFilm(store, key, length, emptyList())
    }
}

/** How [link] is read, whoever reads it: what is kept of it from the disk, the rest from Usenet or as [http] says ([videoHttp]). */
@UnstableApi
fun videoSource(link: ResolvedLink, http: (AddonLink?) -> DataSource.Factory, keeping: Keeping? = null): DataSource.Factory {
    val upstream = link.usenet?.let { UsenetDataSource.Factory(it) }
        ?: link.network?.let { NetworkDataSource.Factory(it) }
        ?: link.late?.let { late -> DataSource.Factory { LateDataSource(late, http) } } ?: http(link.addon)
    val key = link.keptAs ?: return upstream
    return DataSource.Factory { KeptDataSource({ Kept.store }, key, upstream, keeping) { link.given?.isFile(it) != false } }
}

/** Reads [late] once it is known, as what goes with it asks. */
@UnstableApi
private class LateDataSource(private val late: Future<ResolvedLink>, private val http: (AddonLink?) -> DataSource.Factory) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var source: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) { listeners += transferListener }

    override fun open(dataSpec: DataSpec): Long {
        val link = await(late)
        val opened = http(link.addon).createDataSource().also { source = it }
        listeners.forEach(opened::addTransferListener)
        return opened.open(dataSpec.withUri(Uri.parse(link.url)))
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = source!!.read(buffer, offset, length)
    override fun getUri(): Uri? = source?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders.orEmpty()
    override fun close() { source?.close(); source = null }
}

/** The link once it comes; its failure is the read's. Blocking, as opening a connection is. */
private fun await(late: Future<ResolvedLink>): ResolvedLink = try {
    late.get()
} catch (_: InterruptedException) {
    throw InterruptedIOException()
} catch (e: ExecutionException) {
    throw IOException(e.cause)
} catch (e: CancellationException) {
    throw IOException(e)
}

/** What one preparation keeps, across the times it opens the file. */
class Keeping(store: KeptStore) {
    val most = (minOf(KEPT_MOST, store.room / 4) / KEPT_BLOCK).toInt()
    val now = LinkedHashSet<Long>()
    var failed = false
    val wantsMore get() = !failed && now.size < most
}

/**
 * Reads what is on disk of a file, and the rest from [upstream], which is only opened once something is missing: a film prepared
 * before starts without waiting for its server. With [keeping], what it reads is kept.
 */
@UnstableApi
class KeptDataSource(
    private val store: () -> KeptStore, private val key: String, private val upstream: DataSource.Factory, private val keeping: Keeping? = null,
    /** Whether something of that length is the film: nothing is kept of what isn't. */
    private val isFilm: (length: Long) -> Boolean = { true },
) : BaseDataSource(/* isNetwork = */ true) {
    private var spec: DataSpec? = null
    private var film: KeptFilm? = null
    private var source: DataSource? = null
    /** Where [source] is. */
    private var at = 0L
    private var position = 0L
    private var end = C.LENGTH_UNSET.toLong()
    /** Media3 fails on the end of a transfer that never started, and that failure would hide why it didn't. */
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        spec = dataSpec
        position = dataSpec.position
        film = KeptFilm.find(store(), key)?.let { if (isFilm(it.length)) it else { it.forget(); null } }
        val asked = dataSpec.length
        // Of unknown length, nothing can be kept.
        val total = film?.length ?: connect(position)?.also { if (keeping != null && isFilm(it)) film = KeptFilm.new(store(), key, it) }
        if (total != null && position > total) {
            film?.forget()
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        end = when {
            asked == C.LENGTH_UNSET.toLong() -> total ?: asked
            total == null -> position + asked
            else -> minOf(position + asked, total)
        }
        transferStarted(dataSpec)
        started = true
        return if (asked != C.LENGTH_UNSET.toLong()) asked else if (total == null) asked else total - position
    }

    /** Opens [upstream] at [from]; the length of the whole file, or null if the server doesn't say. */
    private fun connect(from: Long): Long? {
        source?.let { s -> source = null; runCatching { s.close() } }
        val s = upstream.createDataSource()
        source = s
        at = from
        val left = try {
            s.open(checkNotNull(spec).buildUpon().setPosition(from).setLength(C.LENGTH_UNSET.toLong()).build())
        } catch (e: IOException) {
            // Shorter than the one that was kept: that place isn't in it (HTTP 416), so it never says how long it is.
            if (DataSourceException.isCausedByPositionOutOfRange(e)) film?.forget()
            throw e
        }
        val total = if (left == C.LENGTH_UNSET.toLong()) null else from + left
        val known = film ?: return total
        if (total != null && total != known.length) {
            known.forget()
            // Not as a lost connection, which Media3 would try again with the header and index of the old one ([isOtherFile]).
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        return total
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (end != C.LENGTH_UNSET.toLong() && position >= end) return C.RESULT_END_OF_INPUT
        val max = if (end == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), end - position).toInt()
        val f = film
        // Once reading from the server, it goes on there: each change of source would be another connection.
        if (f != null && (keeping != null || source == null || at != position)) {
            val n = position / KEPT_BLOCK
            val block = f.block(n)?.also { if (keeping?.wantsMore == true) keeping.now += n } ?: if (keeping?.wantsMore == true) fetch(f, n) else null
            if (block != null) {
                val from = (position - n * KEPT_BLOCK).toInt()
                val count = minOf(max, block.size - from)
                block.copyInto(buffer, offset, from, from + count)
                position += count
                bytesTransferred(count)
                return count
            }
        }
        if (source == null || at != position) connect(position)
        val count = checkNotNull(source).read(buffer, offset, max)
        if (count > 0) { position += count; at = position; bytesTransferred(count) }
        return count
    }

    private fun fetch(f: KeptFilm, n: Long): ByteArray {
        val range = f.range(n)
        if (source == null || at != range.first) connect(range.first)
        val s = checkNotNull(source)
        val data = ByteArray((range.last - range.first + 1).toInt())
        var got = 0
        while (got < data.size) {
            val count = s.read(data, got, data.size - got)
            if (count == C.RESULT_END_OF_INPUT) throw DataSourceException(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
            got += count
            at += count
        }
        val k = checkNotNull(keeping)
        k.now += n
        k.failed = !f.put(n, data, k.now.toList(), k.most)
        return data
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
        source?.let { runCatching { it.close() } }
        source = null
        spec = null
        film = null
        if (started) { started = false; transferEnded() }
    }
}
