// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import okio.AsyncTimeout
import org.apache.commons.net.MalformedServerReplyException
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.parser.CompositeFileEntryParser
import org.apache.commons.net.ftp.parser.NTFTPEntryParser
import org.apache.commons.net.ftp.parser.UnixFTPEntryParser
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import javax.net.ssl.SSLException

/** FTP (RFC 959, 2428 and 3659), with nothing protected. */
internal fun openFtp(server: NetworkServer, wait: FirstAnswer = FirstAnswer()): ServerFiles = FtpFiles(server) { PlainFtp(FtpSockets(server.realPort)) }.apply { connect(wait) }

/** What [FtpFiles] needs beside the library's public calls, which FTP and FTPS each have in a class of their own. */
internal interface FtpLink {
    val client: FTPClient
    val sockets: FtpSockets

    /** Once signed in, before any data connection. */
    fun protect() {}

    /** Asks for a data connection for [command]; null if the server says no, which its last reply explains. */
    fun data(command: String, argument: String?): FtpData?

    /** What to say instead of the connection's own failure. */
    fun refusal(connecting: Boolean): IOException? = null
}

/** [raw] is what [socket] goes over. */
internal class FtpData(private val raw: Socket, private val socket: Socket = raw) {
    val input: InputStream = socket.getInputStream()

    fun patience(ms: Long) { socket.soTimeout = ms.toInt() }

    /** The raw one first: TLS would wait to say goodbye. */
    fun close() {
        runCatching { raw.close() }
        runCatching { socket.close() }
    }
}

/**
 * Makes the connections of one sign-in, so that [close] can end them all from another thread. Data connections give the server's
 * own [port] as theirs: it is by host and port that a TLS session is found to go on with it.
 */
internal class FtpSockets(private val port: Int) : SocketFactory() {
    private val open = ArrayList<Socket>()
    private var closed = false

    /** The first is for the commands: what the server answers to each is short, and the library keeps it whole. */
    private var first = true

    private inner class Commands : Socket() {
        override fun getPort() = this@FtpSockets.port
        private val answers by lazy { Capped(super.getInputStream(), Long.MAX_VALUE, MAX_REPLY_BYTES) }
        override fun getInputStream(): InputStream = answers
        override fun getOutputStream(): OutputStream = object : FilterOutputStream(super.getOutputStream()) {
            override fun write(b: ByteArray, off: Int, len: Int) { answers.again(); out.write(b, off, len) }
        }
    }

    override fun createSocket(): Socket = (if (first) Commands() else object : Socket() { override fun getPort() = this@FtpSockets.port }).also {
        first = false
        synchronized(open) {
            if (closed) throw IOException()
            open.removeAll(Socket::isClosed)
            open += it
        }
    }

    private companion object { const val MAX_REPLY_BYTES = 256L shl 10 }

    fun close() = synchronized(open) { closed = true; open.forEach { runCatching { it.close() } } }

    // The library connects what it gets from the one above.
    override fun createSocket(host: String?, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int) = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress?, port: Int, localHost: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
}

private class PlainFtp(override val sockets: FtpSockets) : FTPClient(), FtpLink {
    override val client get() = this
    override fun data(command: String, argument: String?) = _openDataConnection_(command, argument)?.let { FtpData(it) }
}

/**
 * A sign-in only does one thing at a time, so each file being read has its own, and it is kept for the next: a seek then costs a
 * data connection and no sign-in. Names go to and from the library as ISO 8859-1, which keeps every byte as it is (F135).
 */
internal class FtpFiles(private val server: NetworkServer, private val link: () -> FtpLink) : ServerFiles {
    private val sessions = HashSet<Session>()
    private val idle = ArrayDeque<Session>()
    private var closed = false

    /** Each stretch would need one more sign-in, which many servers count and limit. */
    override val parallel get() = false

    /** A sign-in from before is asked whether it is there before anything else ([take]), so from then on it isn't a dead one. */
    private val received = AtomicLong()
    override val heard get() = received.get()

    fun connect(wait: FirstAnswer) = give(signIn(wait))

    override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer): List<ServerEntry> = use(wait) { s ->
        s.within(wait.left()) { limit -> s.list(folder, most, onFirst = { limit.again(LIST_TIMEOUT_MS) }) { limit.exit() } }
    }

    override fun read(file: List<FileName>, position: Long, length: Long?): ServerRead = use(keep = true) { s ->
        s.within(READ_TIMEOUT_MS) { s.read(file, position, length) }
    }

    override fun close() {
        synchronized(this) { closed = true; idle.clear(); sessions.toList().also { sessions.clear() } }.forEach { it.link.sockets.close() }
    }

    private fun <T> use(wait: FirstAnswer = FirstAnswer(), keep: Boolean = false, ask: (Session) -> T): T {
        val session = take(wait)
        received.incrementAndGet()
        val answer = try {
            ask(session)
        } catch (e: NetworkFailure) {
            // Only a plain no leaves the conversation where it was.
            if (e.reason == FailureReason.PATH || e.reason == FailureReason.DENIED) give(session) else drop(session)
            throw e
        }
        if (!keep) give(session)
        return answer
    }

    /** One left from before if it still answers, as the server may have closed it meanwhile. */
    private fun take(wait: FirstAnswer): Session {
        while (true) {
            val left = synchronized(this) { idle.removeLastOrNull() } ?: return signIn(wait)
            try {
                if (left.within(READY_TIMEOUT_MS) { left.ready() }) return left
            } catch (_: NetworkFailure) {}
            drop(left)
        }
    }

    private fun give(session: Session) = synchronized(this) { if (!closed) idle += session }
    private fun drop(session: Session) {
        synchronized(this) { sessions -= session }
        session.link.sockets.close()
    }

    private fun signIn(wait: FirstAnswer): Session {
        val session = Session(link())
        synchronized(this) { if (closed) throw NetworkFailure(FailureReason.UNREACHABLE); sessions += session }
        try {
            session.within(wait.toConnect(), connecting = true) { limit -> session.signIn { limit.again(wait.left()) } }
        } catch (e: IOException) {
            drop(session)
            throw e
        }
        return session
    }

    private inner class Session(val link: FtpLink) {
        private val client = link.client
        /** The starting folder, as the server writes it, without a `/` at its end. */
        private var root = ""
        private var facts = false
        /** The server has yet to say how the last data connection ended. */
        private var ending = false

        /** In [ms] at most unless [call] leaves the limit, and what went wrong without its words: they can hold the address, the user or the path. */
        fun <T> within(ms: Long, connecting: Boolean = false, call: (AsyncTimeout) -> T): T = try {
            val limit = object : AsyncTimeout() { override fun timedOut() = link.sockets.close() }.apply { timeout(ms, TimeUnit.MILLISECONDS) }
            limit.withTimeout { call(limit) }
        } catch (e: NetworkFailure) {
            throw e
        } catch (e: IOException) {
            throw link.refusal(connecting) ?: NetworkFailure(when {
                e is MalformedServerReplyException -> FailureReason.OTHER
                connecting && e is SSLException -> FailureReason.PROTOCOL
                else -> FailureReason.UNREACHABLE
            })
        } catch (_: RuntimeException) {
            // The library, on a reply it can't take apart.
            throw NetworkFailure(FailureReason.OTHER)
        }

        /** [onTaken]: once it took the user. What is left may have to wait for its disks. */
        fun signIn(onTaken: () -> Unit) {
            client.setSocketFactory(link.sockets)
            client.controlEncoding = Charsets.ISO_8859_1.name()
            client.connectTimeout = CONNECT_TIMEOUT_MS.toInt()
            client.defaultTimeout = CONNECT_TIMEOUT_MS.toInt()
            client.setDataTimeout(Duration.ofMillis(READ_TIMEOUT_MS))
            client.isUseEPSVwithIPv4 = true
            client.connect(server.host, server.realPort)
            must(client.replyCode)
            // Not before: connecting sets it back to active.
            client.enterLocalPassiveMode()
            var code = client.user(wire(server.user.ifEmpty { ANONYMOUS }))
            if (FTPReply.isPositiveIntermediate(code)) code = client.pass(wire(if (server.user.isEmpty()) ANONYMOUS else server.password))
            if (!FTPReply.isPositiveCompletion(code)) throw NetworkFailure(FailureReason.SIGNIN)
            onTaken()
            client.soTimeout = FIRST_TIMEOUT_MS.toInt()
            link.protect()
            must(client.type(FTP.BINARY_FILE_TYPE))
            facts = client.hasFeature("MLST")
            // Some only send UTF-8 names once asked. Whatever it answers, names are bytes.
            if (client.hasFeature("UTF8")) client.sendCommand("OPTS", "UTF8 ON")
            val start = server.folders.joinToString("/").let { if (server.path.startsWith('/')) "/$it" else it }
            if (start.isNotEmpty()) must(client.cwd(wire(start)))
            root = (client.printWorkingDirectory() ?: throw NetworkFailure(FailureReason.OTHER)).trimEnd('/')
            client.soTimeout = READ_TIMEOUT_MS.toInt()
        }

        /** Whether it can be asked for something new. */
        fun ready(): Boolean {
            if (ending) { client.getReply(); ending = false }
            return client.noop() == FTPReply.COMMAND_OK
        }

        /** The sockets' own limits, for each read: of the commands, and of the data connections from now on. */
        private fun patience(ms: Long) { client.soTimeout = ms.toInt(); client.setDataTimeout(Duration.ofMillis(ms)) }

        /** [onFirst]: with its first line. [onSome]: once there is a file or a folder ([real]); from then on only the sockets' own limits count. */
        fun list(folder: List<FileName>, most: Int, onFirst: () -> Unit, onSome: () -> Unit): List<ServerEntry> {
            patience(FIRST_TIMEOUT_MS)
            // Gone into first: LIST takes no names with spaces, or that look like an option, on many servers.
            must(client.cwd(path(folder).ifEmpty { "/" }))
            val data = data(if (facts) "MLSD" else "LIST", null, no = FailureReason.DENIED)
            val whole: Boolean
            val found = ArrayList<ServerEntry>()
            try {
                val parse: (String) -> ServerEntry? = if (facts) ::parseFacts else listParser()
                val lines = FtpLines(Capped(data.input, MAX_LISTING_BYTES).buffered())
                val room = ListingRoom()
                var first = true
                var some = false
                while (found.size < most) {
                    val line = lines.next() ?: break
                    received.incrementAndGet()
                    if (first) { first = false; patience(LIST_TIMEOUT_MS); data.patience(LIST_TIMEOUT_MS); onFirst() }
                    val entry = parse(line)
                    // What is left out counts too.
                    room.take(entry?.name?.size ?: line.length)
                    found += entry ?: continue
                    if (!some && entry.real) { some = true; onSome() }
                }
                whole = found.size < most
            } finally {
                data.close()
            }
            // One cut short would look like a folder with less in it.
            if (whole) {
                ending = false
                // The folder opened and won't list (F137), only said late.
                if (client.getReply() == FTPReply.FILE_UNAVAILABLE) throw NetworkFailure(FailureReason.DENIED)
                must(client.replyCode)
            }
            return found
        }

        fun read(file: List<FileName>, position: Long, length: Long?): ServerRead {
            patience(READ_TIMEOUT_MS)
            val path = path(file)
            must(client.sendCommand("SIZE", path))
            val size = client.replyStrings[0].drop(4).trim().toLongOrNull()?.takeIf { it >= 0 } ?: throw NetworkFailure(FailureReason.OTHER)
            val left = minOf(length ?: Long.MAX_VALUE, size - position)
            if (left <= 0) return FtpRead(null, size, 0, received) { give(this) }
            client.restartOffset = position
            return FtpRead(data("RETR", path), size, left, received) { give(this) }
        }

        private fun data(command: String, argument: String?, no: FailureReason? = null): FtpData {
            val data = try { link.data(command, argument) } finally { client.restartOffset = 0 }
            if (data == null) throw NetworkFailure(no.takeIf { client.replyCode == FTPReply.FILE_UNAVAILABLE } ?: reasonOf(client.replyCode, client.replyString))
            ending = true
            return data
        }

        private fun must(code: Int) { if (!FTPReply.isPositiveCompletion(code)) throw NetworkFailure(reasonOf(code, client.replyString)) }

        private fun path(below: List<FileName>): String {
            // A line's end in a name would be another command.
            if (below.any { !it.usable }) throw NetworkFailure(FailureReason.PATH)
            return root + below.joinToString("") { "/" + String(it.bytes(), Charsets.ISO_8859_1) }
        }
    }

    private companion object {
        const val ANONYMOUS = "anonymous"
        /** To answer after it was left alone or a file was left halfway; another sign-in costs less than waiting more. */
        const val READY_TIMEOUT_MS = 2_000L
        fun wire(text: String) = String(text.toByteArray(), Charsets.ISO_8859_1)
    }
}

/** 550 is both "it isn't there" and "you may not": only the words tell, when they do. */
internal fun reasonOf(code: Int, reply: String): FailureReason = when (code) {
    430, 530, 532 -> FailureReason.SIGNIN
    421, 425, 426 -> FailureReason.UNREACHABLE
    550 -> if (NO_PERMISSION.containsMatchIn(reply)) FailureReason.DENIED else FailureReason.PATH
    553 -> FailureReason.PATH
    else -> FailureReason.OTHER
}

private val NO_PERMISSION = Regex("permission denied|access (?:is )?denied|not permitted", RegexOption.IGNORE_CASE)

/** [left]: what was asked, whatever the server sends (F135). [done] once, when it closes. */
private class FtpRead(private val data: FtpData?, override val size: Long, private var left: Long, private val received: AtomicLong, private val done: () -> Unit) : ServerRead {
    private var closed = false

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (left <= 0 || data == null) return -1
        val n = try { data.input.read(buffer, offset, minOf(length.toLong(), left).toInt()) } catch (_: IOException) { throw NetworkFailure(FailureReason.UNREACHABLE) }
        if (n > 0) { left -= n; received.addAndGet(n.toLong()) }
        return n
    }

    override fun close() {
        synchronized(this) { if (closed) return; closed = true }
        data?.close()
        done()
    }
}

/** The lines of a listing, their bytes as ISO 8859-1; null at its end. One too long to be an entry is left out. */
private class FtpLines(private val input: InputStream) {
    fun next(): String? {
        while (true) {
            val line = ByteArrayOutputStream()
            var length = 0
            while (true) {
                val b = input.read()
                if (b < 0 && length == 0) return null
                if (b < 0 || b == '\n'.code) break
                if (++length <= MAX_LINE) line.write(b)
            }
            if (length <= MAX_LINE) return String(line.toByteArray(), Charsets.ISO_8859_1).removeSuffix("\r")
        }
    }

    /** Names are of 255 characters at most almost anywhere. */
    private companion object { const val MAX_LINE = 1_500 }
}

private fun entry(name: String, folder: Boolean, size: Long?, changed: Long?): ServerEntry? =
    if (name.isEmpty() || name == "." || name == "..") null else ServerEntry(FileName(name.toByteArray(Charsets.ISO_8859_1)), folder, size?.takeIf { it >= 0 }, changed)

/** A line of MLSD (RFC 3659): `type=file;size=12;modify=20260102030405; name`. Null for the folder itself, the one above, links and the rest. */
internal fun parseFacts(line: String): ServerEntry? {
    val facts = line.substringBefore(' ').split(';').associate { it.substringBefore('=').lowercase() to it.substringAfter('=', "") }
    val folder = when (facts["type"]?.lowercase()) { "dir" -> true; "file" -> false; else -> return null }
    return entry(line.substringAfter(' ', ""), folder, if (folder) null else facts["size"]?.toLongOrNull(), facts["modify"]?.let(::timeOf))
}

/** `YYYYMMDDHHMMSS`, in UTC, with or without a fraction. */
private fun timeOf(text: String): Long? = runCatching { LocalDateTime.parse(text.substringBefore('.'), FTP_TIME).toEpochSecond(ZoneOffset.UTC) }.getOrNull()
private val FTP_TIME = DateTimeFormatter.ofPattern("uuuuMMddHHmmss")

/** Its day alone: a line only has the time while it is recent, and the same file must not look like another one months later. */
private fun dayOf(at: Calendar) = LocalDate.of(at[Calendar.YEAR], at[Calendar.MONTH] + 1, at[Calendar.DAY_OF_MONTH]).atStartOfDay().toEpochSecond(ZoneOffset.UTC)

/** Of LIST's lines, which no standard describes: as Unix's `ls -l` or as Windows, whichever the first one read is. */
internal fun listParser(): (String) -> ServerEntry? {
    val parser = CompositeFileEntryParser(arrayOf(UnixFTPEntryParser(), NTFTPEntryParser()))
    return { line ->
        val file: FTPFile? = parser.parseFTPEntry(line)
        if (file == null || !file.isDirectory && !file.isFile) null else entry(file.name.orEmpty(), file.isDirectory, if (file.isDirectory) null else file.size, file.timestamp?.let(::dayOf))
    }
}
