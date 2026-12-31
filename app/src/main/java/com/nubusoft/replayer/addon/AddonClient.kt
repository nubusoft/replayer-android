// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.data.Refusals
import com.nubusoft.replayer.nebula.ResolveError
import com.nubusoft.replayer.nebula.ResolveException
import com.nubusoft.replayer.net.HttpResult
import com.nubusoft.replayer.net.TooLargeException
import com.nubusoft.replayer.net.httpGet
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/** The most that is taken of an answer, unpacked, and how long all of it may take (F163). */
private const val ANSWER_BYTES = 4L shl 20
private const val ANSWER_MS = 15_000L
private const val AT_ONCE = 4

/**
 * What Replayer asks an addon (standard F162 to F165): its manifest, lists, details and files, and nothing else of what the protocol has.
 * Its address is a secret, so no error carries it. Blocking.
 */
class AddonClient(
    private val userAgent: String,
    private val get: (url: String, headers: Map<String, String>) -> HttpResult = { url, headers -> httpGet(url, ANSWER_BYTES, headers, keyed = true, wholeMs = ANSWER_MS) },
) {
    private val turns = ConcurrentHashMap<String, Semaphore>()

    /** What it is and gives. Throws [AddonRefused]. */
    fun manifest(address: String): Manifest {
        val answer = try {
            asked(address, address + Addon.MANIFEST)
        } catch (_: TooLargeException) {
            throw AddonRefused(Refusal.MANIFEST)
        } catch (_: IOException) {
            throw AddonRefused(Refusal.UNREACHABLE)
        }
        if (answer.status != 200) throw AddonRefused(Refusal.UNREACHABLE)
        return Manifest.read(answer.body)
    }

    /** The page of [list] that begins after [skip] items, or what it finds for [words]. Throws [ResolveException], as the next two. */
    internal fun list(addon: Addon, list: AddonList, skip: Int = 0, words: String? = null): HttpResult {
        val extras = listOfNotNull(words?.let { "search=${part(it)}" }, if (skip > 0) "skip=$skip" else null).joinToString("&")
        return ask(addon, "catalog/${list.type.db}/${part(list.id)}" + if (extras.isEmpty()) "" else "/$extras")
    }

    internal fun meta(addon: Addon, type: MediaType, id: String): HttpResult = ask(addon, "meta/${type.db}/${part(id)}")

    internal fun files(addon: Addon, type: MediaType, id: String): HttpResult = ask(addon, "stream/${type.db}/${part(id)}")

    private fun ask(addon: Addon, path: String): HttpResult {
        val answer = try {
            asked(addon.address, "${addon.address}/$path.json")
        } catch (_: IOException) {
            // Without its cause, whose words can hold the address.
            throw ResolveException(ResolveError.NETWORK)
        }
        when (answer.status) {
            200 -> return answer
            401, 403 -> throw ResolveException(ResolveError.REJECTED)
            429 -> throw ResolveException(ResolveError.RATE_LIMITED)
            else -> throw ResolveException(ResolveError.NETWORK)
        }
    }

    private fun asked(address: String, url: String): HttpResult {
        val turn = turns.getOrPut(address) { Semaphore(AT_ONCE) }
        turn.acquire()
        return try { get(url, mapOf("User-Agent" to userAgent)).also { Refusals.note(address, it.status) } } finally { turn.release() }
    }

    companion object {
        /** Percent-encoded whole: what goes between two slashes. */
        internal fun part(text: String): String = buildString {
            for (b in text.toByteArray()) {
                val c = b.toInt() and 0xFF
                if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in "-._~")) append(c.toChar()) else append("%%%02X".format(c))
            }
        }

        /** How long an answer is good for, by its `Cache-Control` (F171), within [within]; [silent]: when it doesn't say. */
        internal fun lasts(cacheControl: String?, within: LongRange, silent: Long): Long {
            val said = cacheControl.orEmpty().lowercase().split(',').map { it.trim() }
            if ("no-store" in said || "no-cache" in said) return within.first
            val seconds = said.firstNotNullOfOrNull { d -> d.takeIf { it.startsWith("max-age=") }?.substringAfter('=')?.trim('"')?.toLongOrNull() } ?: return silent
            return seconds.coerceIn(0, within.last / 1000).times(1000).coerceIn(within)
        }

        private const val MINUTE = 60_000L
        internal val LISTS = 10 * MINUTE..24 * 60 * MINUTE
        internal const val LISTS_SILENT = 60 * MINUTE
        internal val FILES = MINUTE..10 * MINUTE
        internal const val FILES_SILENT = 5 * MINUTE
        /** A failure. */
        internal const val FAILED = 30_000L
    }
}
