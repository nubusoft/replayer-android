// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import com.nubusoft.replayer.addon.Addons
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Files kept on disk so as not to ask for them again: artwork, NZBs and parts of films (docs/preloading.md). All share one [limit], told what would be free without them,
 * and what was used longest ago goes first. Losing any of it only means asking again, so nobody handles its failures.
 */
class KeptStore(private val root: File, private val limit: (Long) -> Long, private val free: () -> Long = { root.usableSpace }) {
    private class Entry(val size: Long, var used: Long)

    private val files = HashMap<String, Entry>()
    private var total = 0L
    private var writes = 0L

    init {
        root.mkdirs()
        for (kind in root.listFiles { f -> f.isDirectory }.orEmpty()) for (f in kind.listFiles().orEmpty()) {
            // Left by a write that didn't finish, or that a power cut caught.
            if ('.' in f.name || f.length() == 0L) { f.delete(); continue }
            files["${kind.name}/${f.name}"] = Entry(f.length(), f.lastModified())
            total += f.length()
        }
        trim(0)
    }

    /** Bytes in use. */
    val used: Long @Synchronized get() = total

    /** Bytes in use by one of [KINDS]. */
    @Synchronized fun used(kind: String): Long = files.entries.sumOf { (id, file) -> if (isOf(id, kind)) file.size else 0 }

    /** The most it may take now: never above [SHARE_PERCENT] of what would be free without it. */
    val room: Long @Synchronized get() = (free() + total).let { minOf(limit(it), it / 100 * SHARE_PERCENT) }

    @Synchronized fun has(kind: String, key: String) = id(kind, key) in files

    fun get(kind: String, key: String): ByteArray? = get(kind, key) { it.readBytes() }

    /** For what is too big to have in memory. [read] holds everyone else up: opening it is enough. */
    @Synchronized fun <T : Any> get(kind: String, key: String, read: (File) -> T): T? {
        val id = id(kind, key)
        val entry = files[id] ?: return null
        val file = File(root, id)
        val bytes = try { read(file) } catch (_: IOException) { null }
        // Android empties an app's cache by itself when the device is short of space.
        if (bytes == null) { forget(id); return null }
        val now = System.currentTimeMillis()
        // Written down once a day: more often would only wear the device's storage.
        if (now - entry.used > DAY_MS) file.setLastModified(now)
        entry.used = now
        return bytes
    }

    /** False when it isn't kept: it doesn't fit, or the disk failed. */
    fun put(kind: String, key: String, bytes: ByteArray) = put(kind, key, bytes.size.toLong()) { it.write(bytes) }

    /** [write] gives exactly [size] bytes. */
    @Synchronized fun put(kind: String, key: String, size: Long, write: (OutputStream) -> Unit): Boolean {
        val id = id(kind, key)
        if (size <= 0 || size > room) return false
        trim(size)
        val part = File(root, "$id.${writes++}")
        try {
            part.parentFile?.mkdirs()
            part.outputStream().use(write)
            if (part.length() != size || !part.renameTo(File(root, id))) throw IOException()
        } catch (_: IOException) {
            part.delete()
            return false
        }
        total += size - (files.put(id, Entry(size, System.currentTimeMillis()))?.size ?: 0)
        return true
    }

    @Synchronized fun remove(kind: String, key: String) = forget(id(kind, key))

    /** One of [KINDS]. A file being read stays whole for whoever has it open. */
    @Synchronized fun empty(kind: String) { files.keys.filter { isOf(it, kind) }.forEach(::forget) }

    /** After the limit changed, or others filled the disk. */
    @Synchronized fun check() = trim(0)

    private fun forget(id: String) {
        total -= files.remove(id)?.size ?: return
        File(root, id).delete()
    }

    private fun trim(coming: Long) {
        val budget = (room - coming).coerceAtLeast(0)
        if (total <= budget) return
        // A bit below, so as not to do this again at the next write.
        for ((id, _) in files.entries.sortedBy { it.value.used }.map { it.key to it.value }) {
            if (total <= budget / 10 * 9) return
            forget(id)
        }
    }

    private fun isOf(id: String, kind: String) = id.startsWith("$kind/")

    /** [key] may be an address, so it is never written as it is. */
    private fun id(kind: String, key: String) = "$kind/" + hashOf(key)

    companion object {
        const val ARTWORK = "artwork"
        const val NZBS = "nzb"
        const val PARTS = "parts"
        /** In the order Settings shows them. */
        val KINDS = listOf(ARTWORK, NZBS, PARTS)
        const val DEFAULT_LIMIT = 1L shl 30
        /** The limits to choose from, in bytes. */
        /** The least that is honoured of a limit written by hand (standard F42); [LIMITS] are only the ones offered. */
        const val LEAST_LIMIT = 64L shl 20
        val LIMITS = listOf(512L shl 20, DEFAULT_LIMIT, 2L shl 30, 4L shl 30)
        const val SHARE_PERCENT = 80
        private const val DAY_MS = 24 * 60 * 60_000L
    }
}

/** What a file is kept by (standard F120), half of its SHA-256: its address can be a private link with a key in it. */
internal fun hashOf(address: String) = MessageDigest.getInstance("SHA-256").digest(address.toByteArray()).take(16).joinToString("") { "%02x".format(it) }

/** The app's [KeptStore], in the cache folder: the system may empty it when the device runs out of space. */
object Kept {
    private lateinit var opening: Lazy<KeptStore>

    /** Reads the folder the first time it is used: never from the main thread. */
    val store: KeptStore get() = opening.value

    /** One of [KeptStore.KINDS]. The links go with the parts of films, and so do the addons' lists of them (standard F143, F171). */
    fun empty(kind: String) {
        store.empty(kind)
        if (kind == KeptStore.PARTS) {
            Playback.links?.empty()
            Addons.shared?.emptyLists()
        }
    }

    fun init(cacheDir: File, limit: (Long) -> Long) {
        opening = lazy {
            File(cacheDir, "nzb").deleteRecursively() // Where versions up to 0.7.2 had the NZBs.
            File(cacheDir, "coil3_disk_cache").deleteRecursively() // And the artwork, apart from the limit.
            KeptStore(File(cacheDir, "kept"), limit)
        }
    }
}

/** One at a time for each key; interrupting the thread stops the wait. A few locks shared by all keys. */
class KeyLocks {
    private val locks = Array(16) { java.util.concurrent.locks.ReentrantLock() }

    fun <T> withKey(key: String, block: () -> T): T {
        val lock = locks[(key.hashCode() and Int.MAX_VALUE) % locks.size]
        lock.lockInterruptibly()
        try { return block() } finally { lock.unlock() }
    }
}
