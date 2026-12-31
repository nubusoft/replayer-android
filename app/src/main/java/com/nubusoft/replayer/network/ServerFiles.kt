// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import okio.AsyncTimeout
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The files of one server, whatever its protocol: a connection already open and signed in ([Protocol.open]). Nothing above this
 * knows a protocol. Every call blocks, may come from several threads at once, and fails with a [NetworkFailure] and nothing else:
 * what a library throws can hold the host, the user or the server's own words. Folders and files are named by their parts below
 * the server's starting folder ([NetworkServer.folders]); none is the starting folder itself.
 */
interface ServerFiles : Closeable {
    /**
     * What [folder] holds, as the server gives it (what is shown is [listing]'s to say), [most] entries at the most, without itself
     * or the one above. It fails when [wait] is over without the first part of the listing, as the disks may be waking up; from
     * then on, when [LIST_TIMEOUT_MS] pass without anything from the server, or without a file or a folder whose name isn't left out
     * ([ServerEntry.real]). Otherwise it takes as long as it takes (F136).
     */
    fun list(folder: List<FileName>, most: Int, wait: FirstAnswer = FirstAnswer()): List<ServerEntry>

    /** Opens [file] to read [length] bytes from [position], or to its end if null. A [position] at the end is no failure: the first read says it. */
    fun read(file: List<FileName>, position: Long, length: Long? = null): ServerRead

    /** Whether a file is read in several pieces at a time, each a [read] of its own (F138): see [AheadRead]. */
    val parallel: Boolean get() = true

    /** Grows with whatever the server sends, so that one that says nothing can be told from one that is slow or has no end: see [Connections]. */
    val heard: Long

    /** From any thread: a call under way ends with a failure. */
    override fun close()
}

/** A stretch of a file being read, by one thread. [close] may come from another while [read] waits, and ends it. */
interface ServerRead : Closeable {
    /** Of the whole file. */
    val size: Long

    /** Up to [length] bytes, as many as there are by now and at least one; -1 at the end. Never waits over [READ_TIMEOUT_MS] for the first. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int

    /** Another stretch of the same file, for another thread, until this one is closed. Null: [ServerFiles.read] is as good. */
    fun more(position: Long, length: Long): ServerRead? = null
}

/** A folder or a file of a listing. Links and anything else that is neither are left out. [size] and [changed], in seconds since 1970: null if the server doesn't say. */
class ServerEntry(val name: FileName, val folder: Boolean, val size: Long?, val changed: Long? = null)

/** A name as the server gave it: bytes that may not be valid text (F135). */
class FileName(private val bytes: ByteArray) {
    constructor(text: String) : this(text.toByteArray())

    /** To show it, and for what only takes text: what can't be read, replaced. */
    val text = String(bytes)
    fun bytes() = bytes.copyOf()
    val size get() = bytes.size

    override fun equals(other: Any?) = other is FileName && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString() = "FileName(redacted)"
}

/** F134: everything that is ever said of a failure. */
enum class FailureReason { UNREACHABLE, SIGNIN, PATH, DENIED, CHANGED, NFS_PORT, PROTOCOL, TOO_LARGE, OTHER }

/** No message and no cause on purpose: neither may hold an address, a name or the server's words. */
class NetworkFailure(val reason: FailureReason) : IOException(reason.name)

/**
 * The server's key or certificate has to be accepted first (B912). [kind]: `SSH` and the key's type, or `TLS`. [fingerprint]: its
 * SHA-256, which goes to [NetworkServer.trusted] as it is.
 */
class UntrustedServer(val kind: String, val fingerprint: String) : IOException("untrusted server") {
    /** The fingerprint as people compare it: an SSH key's as OpenSSH writes it, a certificate's as browsers do. */
    val shown: String get() {
        val bytes = fingerprint.removePrefix("sha256:").chunked(2)
        return if (kind.startsWith("SSH")) "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(ByteArray(bytes.size) { bytes[it].toInt(16).toByte() })
        else bytes.joinToString(":").uppercase(Locale.ROOT)
    }
}

/**
 * How much of a server's answer is read, so that one that never ends doesn't fill the memory (F135): over [left] bytes in all, or
 * over [atOnce] since the last [again] (an entry, a reply), it is a failure.
 */
internal class Capped(input: InputStream, private var left: Long, private val atOnce: Long = left) : FilterInputStream(input) {
    private var some = 0L
    fun again() { some = 0 }

    override fun read(): Int = super.read().also { if (it >= 0) count(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }
    private fun count(n: Int) { left -= n; some += n; if (left < 0) throw NetworkFailure(FailureReason.TOO_LARGE); if (some > atOnce) throw NetworkFailure(FailureReason.OTHER) }
}

/** Adds up in [count] what comes, and says each time that something does. */
internal class Heard(input: InputStream, private val count: AtomicLong, private val onSome: () -> Unit) : FilterInputStream(input) {
    override fun read(): Int = super.read().also { if (it >= 0) { count.incrementAndGet(); onSome() } }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) { count.addAndGet(it.toLong()); onSome() } }
}

/** Of a listing by FTP or SFTP as it comes, with what is left out of it: what is kept is [ListingRoom]'s to count, and is more. */
internal const val MAX_LISTING_BYTES = 64L shl 20

/** What the entries of one folder take while they are read: 64 MB at most (B915), which is some 250 000 of the usual names. [used]: before the first. */
internal class ListingRoom(private var used: Long = 0) {
    /** An entry whose name, or place, has [bytes] in [parts]. */
    fun take(bytes: Int, parts: Int = 1) {
        // Its name is there as bytes and as text, of up to two bytes a character; the rest is the objects around them, on a 64-bit device.
        used += 140 + 20 * parts + 3L * bytes
        if (used > MAX) throw NetworkFailure(FailureReason.TOO_LARGE)
    }

    private companion object { const val MAX = 64L shl 20 }
}

/** F136. */
const val CONNECT_TIMEOUT_MS = 10_000L
/** From when something is asked until its first answer: see [FirstAnswer]. */
const val FIRST_TIMEOUT_MS = 30_000L
const val LIST_TIMEOUT_MS = 15_000L
const val READ_TIMEOUT_MS = 15_000L

/** How long a connection from before may say nothing until it is taken for dead: a server at home sleeps, and drops the ones it had. */
const val QUIET_MS = 5_000L

/**
 * The wait for the first answer to one thing that is asked, [FIRST_TIMEOUT_MS] in all (F136): the server's disks may have been asleep. It
 * [begins] when it is asked, or once connected and signed in if there was no connection; whatever is needed before the answer is in it: the
 * look at the starting folder, and another connection when the one there was turns out to be dead.
 */
class FirstAnswer {
    private var began = 0L
    private var begun = false

    @Synchronized fun begins() { if (!begun) { begun = true; began = System.nanoTime() } }

    /** Milliseconds since it began; null if it hasn't. */
    @get:Synchronized val waited: Long? get() = if (begun) (System.nanoTime() - began) / 1_000_000 else null

    /** What is left of it, which begins now if it hadn't; never 0, which is no limit for some. */
    fun left(): Long { begins(); return (FIRST_TIMEOUT_MS - waited!!).coerceAtLeast(1) }

    /** To connect and sign in: a time of its own, or what is left if it has begun. */
    fun toConnect(): Long = if (waited == null) CONNECT_TIMEOUT_MS else minOf(CONNECT_TIMEOUT_MS, left())
}

/** Another limit from now on, under way as this one is. */
internal fun AsyncTimeout.again(ms: Long) { if (!exit()) { timeout(ms, TimeUnit.MILLISECONDS); enter() } }
