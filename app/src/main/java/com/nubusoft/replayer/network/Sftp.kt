// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import com.nubusoft.replayer.BuildConfig
import net.schmizz.concurrent.Promise
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.common.SSHException
import net.schmizz.sshj.common.SecurityUtils
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.Request
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.Response.StatusCode
import net.schmizz.sshj.sftp.SFTPEngine
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import org.bouncycastle.jcajce.provider.asymmetric.edec.KeyAgreementSpi
import org.bouncycastle.jcajce.provider.asymmetric.edec.KeyFactorySpi
import org.bouncycastle.jcajce.provider.asymmetric.edec.KeyPairGeneratorSpi
import org.bouncycastle.jcajce.provider.asymmetric.edec.SignatureSpi
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Provider
import java.security.PublicKey
import java.security.Security
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import kotlin.concurrent.thread

/** SFTP version 3 over SSH 2, by sshj, with a password, which is only sent once the host key is the one the user accepted (F132). */
internal fun openSftp(server: NetworkServer, wait: FirstAnswer = FirstAnswer()): ServerFiles = Sftp(server).apply {
    try { connect(wait) } catch (e: IOException) { close(); throw e }
}

private class Sftp(private val server: NetworkServer) : ServerFiles {
    private val trust = ServerTrust(server.trusted)
    private val received = AtomicLong()
    override val heard get() = received.get()
    @Volatile private var heardAt = System.nanoTime()
    private val socket = object : Socket() {
        private val counted by lazy { Heard(super.getInputStream(), received) { heardAt = System.nanoTime() } }
        override fun getInputStream(): InputStream = counted
    }
    private val ssh = SSHClient(config())
    private lateinit var engine: SFTPEngine

    /** One connection carries it all, and [SftpRead] already asks for many pieces at a time. */
    override val parallel get() = false

    fun connect(wait: FirstAnswer) {
        // sshj limits each step, some of them not at all: this ends whichever is under way.
        var limit = TIMER.schedule(::close, wait.toConnect(), TimeUnit.MILLISECONDS)
        try {
            safely(trust) {
                socket.connect(InetSocketAddress(server.host, server.realPort), CONNECT_TIMEOUT_MS.toInt())
                socket.tcpNoDelay = true
                ssh.socketFactory = Connected(socket)
                ssh.addHostKeyVerifier(object : HostKeyVerifier {
                    override fun verify(hostname: String?, port: Int, key: PublicKey) = trust.accepts("SSH ${KeyType.fromKey(key)}", ServerTrust.fingerprint(Buffer.PlainBuffer().putPublicKey(key).compactData))
                    override fun findExistingAlgorithms(hostname: String?, port: Int) = emptyList<String>()
                })
                // Not the host's name: sshj puts it in the names of its threads and in its errors.
                ssh.connect("server", server.realPort)
                signIn()
                limit.cancel(false)
                limit = TIMER.schedule(::close, wait.left(), TimeUnit.MILLISECONDS)
                engine = SFTPEngine(ssh).init()
                val start = answer(ask(PacketType.STAT) { putString(path(emptyList())) }, FIRST_TIMEOUT_MS)
                if (start.ensurePacketTypeIs(PacketType.ATTRS).readFileAttributes().type != FileMode.Type.DIRECTORY) throw NetworkFailure(FailureReason.PATH)
            }
        } finally {
            limit.cancel(false)
        }
    }

    private fun signIn() {
        try {
            ssh.authPassword(server.user, server.password)
        } catch (e: IOException) {
            // Methods are only known once the server has refused one: it may hang up right after.
            val refused = ssh.userAuth.allowedMethods.isNotEmpty()
            throw NetworkFailure(if (!refused && sshReason(e) == FailureReason.UNREACHABLE) FailureReason.UNREACHABLE else FailureReason.SIGNIN)
        }
    }

    override fun list(folder: List<FileName>, most: Int, wait: FirstAnswer): List<ServerEntry> = safely(trust) {
        var from = System.nanoTime()
        var limit = wait.left()
        var first = true
        var some = false
        /** However slowly it comes. */
        fun wait(asked: Promise<Response, SFTPException>): Response {
            while (true) {
                val left = limit - (System.nanoTime() - if (some) maxOf(from, heardAt) else from) / 1_000_000
                if (left <= 0) throw TimeoutException()
                asked.tryRetrieve(left, TimeUnit.MILLISECONDS)?.let { return it }
            }
        }
        val handle = handle(wait(ask(PacketType.OPENDIR) { putString(path(folder)) }))
        try {
            sftpEntries(most, { some = true }) {
                wait(ask(PacketType.READDIR) { putString(handle) }).also { if (first) { first = false; limit = LIST_TIMEOUT_MS; from = System.nanoTime() } }
            }
        } finally {
            letGo(handle)
        }
    }

    override fun read(file: List<FileName>, position: Long, length: Long?): ServerRead = safely(trust) {
        val handle = handle(answer(ask(PacketType.OPEN) { putString(path(file)).putUInt32(READ_ONLY).putFileAttributes(FileAttributes.EMPTY) }, READ_TIMEOUT_MS))
        try {
            val about = answer(ask(PacketType.FSTAT) { putString(handle) }, READ_TIMEOUT_MS).ensurePacketTypeIs(PacketType.ATTRS).readFileAttributes()
            if (about.type == FileMode.Type.DIRECTORY) throw NetworkFailure(FailureReason.PATH)
            val size = about.sizeOrNull ?: throw NetworkFailure(FailureReason.OTHER)
            val left = maxOf(size - position, 0)
            SftpRead(size, position, position + minOf(length ?: left, left), { from, n ->
                ask(PacketType.READ) { putString(handle).putUInt64(from).putUInt32(n.toLong()) }
            }) { letGo(handle) }
        } catch (e: IOException) {
            letGo(handle)
            throw e
        }
    }

    /** The socket alone, without SSH's goodbye: that would be a write, which can wait for the server. */
    override fun close() { runCatching { socket.close() } }

    /** A path typed with a `/` first is the server's; any other is below the user's own folder, where SFTP starts (F130). */
    private fun path(below: List<FileName>): ByteArray {
        val parts = server.folders.map(::FileName) + below
        val start = if (server.path.startsWith('/')) "" else "."
        if (parts.isEmpty()) return start.ifEmpty { "/" }.toByteArray()
        return parts.fold(start.toByteArray()) { path, part -> path + '/'.code.toByte() + part.bytes() }
    }

    private fun ask(type: PacketType, about: Request.() -> Unit): Promise<Response, SFTPException> = engine.request(engine.newRequest(type).apply(about))
    private fun answer(asked: Promise<Response, SFTPException>, timeoutMs: Long): Response = asked.retrieve(timeoutMs, TimeUnit.MILLISECONDS)
    private fun handle(response: Response): ByteArray = response.ensurePacketTypeIs(PacketType.HANDLE).readBytes()

    /** Nobody waits for it, nor for the write: a seek closes a stretch, from any thread. */
    private fun letGo(handle: ByteArray) {
        thread(isDaemon = true, name = "replayer-sftp-close") { runCatching { ask(PacketType.CLOSE) { putString(handle) } } }
    }

    private companion object {
        const val READ_ONLY = 1L

        val TIMER = Executors.newSingleThreadScheduledExecutor { Thread(it, "replayer-sftp-timer").apply { isDaemon = true } }

        /**
         * sshj's defaults of today (no SHA-1, no CBC), without: ChaCha20, which only Bouncy Castle would have and is slower than Android's
         * AES; host certificates, as what is trusted is a key, and theirs change with each renewal; and ML-KEM, which would come from
         * Android's or from Bouncy Castle, or half from each, by the version of Android.
         */
        fun config(): DefaultConfig {
            Curve25519.install()
            return DefaultConfig().apply {
                version = "replayer_${BuildConfig.VERSION_NAME}"
                keyExchangeFactories = keyExchangeFactories.filterNot { "mlkem" in it.name }
                cipherFactories = cipherFactories.filterNot { "chacha" in it.name }
                keyAlgorithms = keyAlgorithms.filterNot { "-cert-" in it.name }
            }
        }
    }
}

private val FileAttributes.sizeOrNull get() = size.takeIf { has(FileAttributes.Flag.SIZE) && it >= 0 }

/** So many parts of a listing in a row may say nothing before the server is taken to have no end. */
private const val MAX_EMPTY = 100

/** A folder's entries, asked for with [next] a part at a time until the server says there are no more (F135). [onSome]: for each file or folder ([real]). */
internal fun sftpEntries(most: Int, onSome: () -> Unit = {}, next: () -> Response): List<ServerEntry> {
    val found = ArrayList<ServerEntry>()
    val room = ListingRoom()
    var bytes = 0L
    var empty = 0
    while (found.size < most) {
        val some = next()
        if (some.type == PacketType.STATUS) { some.ensureStatusIs(StatusCode.EOF); break }
        bytes += some.available()
        val count = some.ensurePacketTypeIs(PacketType.NAME).readUInt32AsInt()
        empty = if (count == 0) empty + 1 else 0
        if (bytes > MAX_LISTING_BYTES) throw NetworkFailure(FailureReason.TOO_LARGE)
        if (empty > MAX_EMPTY) throw NetworkFailure(FailureReason.OTHER)
        repeat(count) {
            val name = FileName(some.readBytes())
            some.readBytes() // The same as a line of `ls`, for people.
            val about = some.readFileAttributes()
            val folder = about.type == FileMode.Type.DIRECTORY
            // What is left out counts too.
            room.take(name.size)
            if (found.size < most && (folder || about.type == FileMode.Type.REGULAR) && name.text != "." && name.text != "..") {
                found += ServerEntry(name, folder, about.sizeOrNull.takeUnless { folder }, about.mtime.takeIf { about.has(FileAttributes.Flag.ACMODTIME) })
                if (found.last().real) onSome()
            }
        }
    }
    return found
}

/** What went wrong, without its words: they can hold the server's. */
private fun <T> safely(trust: ServerTrust?, call: () -> T): T = try {
    call()
} catch (e: NetworkFailure) {
    throw e
} catch (e: Exception) {
    throw trust?.refusal ?: NetworkFailure(sshReason(e))
}

/**
 * Asks for pieces before they are read, few at first, as a look at a header or a seek needs, and twice as many with each one read up
 * to [MOST_AHEAD]: 2 MB, all that fits in sshj's SSH window, or 40 MB/s from a server 50 ms away. [ask]: from where and how much.
 */
internal class SftpRead(
    override val size: Long,
    private var next: Long,
    private val end: Long,
    private val ask: (Long, Int) -> Promise<Response, SFTPException>,
    private val done: () -> Unit,
) : ServerRead {
    private class Piece(val from: Long, val length: Int, val reply: Promise<Response, SFTPException>)

    private val asked = ArrayDeque<Piece>()
    private var ahead = FIRST_AHEAD
    private var piece = PIECE
    private var data: Response? = null
    private var left = 0
    @Volatile private var waiting: Promise<Response, SFTPException>? = null
    @Volatile private var closed = false

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = safely(null) {
        if (closed) throw NetworkFailure(FailureReason.UNREACHABLE)
        if (left == 0 && !fill()) return@safely -1
        val n = minOf(length, left)
        data!!.readRawBytes(buffer, offset, n)
        left -= n
        n
    }

    private fun fill(): Boolean {
        while (asked.size < ahead && next < end) {
            val length = minOf(piece.toLong(), end - next).toInt()
            asked += Piece(next, length, ask(next, length))
            next += length
        }
        val first = asked.removeFirstOrNull() ?: return false
        waiting = first.reply
        if (closed) throw NetworkFailure(FailureReason.UNREACHABLE)
        val reply = first.reply.retrieve(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        waiting = null
        if (reply.type == PacketType.STATUS) {
            reply.ensureStatusIs(StatusCode.EOF)
            return false
        }
        val got = reply.ensurePacketTypeIs(PacketType.DATA).readUInt32AsInt()
        // F135: never more than was asked, whatever it says.
        if (got !in 1..first.length || got > reply.available()) throw NetworkFailure(FailureReason.OTHER)
        if (got < first.length) {
            // A server that gives less at a time: what was asked after it leaves a gap.
            asked.clear()
            next = first.from + got
            piece = maxOf(got, LEAST_PIECE)
        }
        ahead = minOf(ahead * 2, MOST_AHEAD)
        data = reply
        left = got
        return true
    }

    override fun close() {
        if (closed) return
        closed = true
        waiting?.deliverError(TimeoutException())
        done()
    }

    private companion object {
        /** What every server has to be able to give at once. */
        const val PIECE = 32 * 1024
        const val LEAST_PIECE = 4 * 1024
        const val FIRST_AHEAD = 4
        const val MOST_AHEAD = 64
    }
}

/** What [e] or any of its causes says, as F134 has it: sshj wraps the ones that say something in others that don't. */
internal fun sshReason(e: Throwable): FailureReason {
    val causes = generateSequence(e) { it.cause }.take(20).toList()
    causes.filterIsInstance<SFTPException>().map { it.statusCode }.firstOrNull { it != StatusCode.UNKNOWN }?.let {
        return when (it) {
            StatusCode.NO_SUCH_FILE, StatusCode.NO_SUCH_PATH, StatusCode.NOT_A_DIRECTORY, StatusCode.INVALID_FILENAME -> FailureReason.PATH
            StatusCode.PERMISSION_DENIED -> FailureReason.DENIED
            StatusCode.NO_CONNECTION, StatusCode.CONNECITON_LOST -> FailureReason.UNREACHABLE
            else -> FailureReason.OTHER
        }
    }
    // Only SSH 1, or only algorithms that are no longer safe; for these sshj gives no other sign than its words.
    if (causes.any { it is TransportException && (it.disconnectReason in OUTDATED || it.message?.startsWith("Unable to reach a settlement") == true) }) return FailureReason.PROTOCOL
    val cut = causes.any { it is TransportException || it is TimeoutException || it is InterruptedException || it is IOException && it !is SSHException }
    return if (cut) FailureReason.UNREACHABLE else FailureReason.OTHER
}

private val OUTDATED = setOf(DisconnectReason.PROTOCOL_VERSION_NOT_SUPPORTED, DisconnectReason.KEY_EXCHANGE_FAILED)

/**
 * X25519 and Ed25519 for sshj, which asks Java for them: Android has them only from its latest versions, and its own "BC" is a cut-down
 * Bouncy Castle that keeps the app's from being added under that name. These two alone come first; the rest stays Android's, whose AES is native.
 */
@Suppress("DEPRECATION") // The constructor that takes the version as text is Android 9's.
private object Curve25519 : Provider("replayer-curve25519", 1.0, "X25519 and Ed25519 by Bouncy Castle") {
    private fun readResolve(): Any = Curve25519

    init {
        add("KeyPairGenerator", "X25519", KeyPairGeneratorSpi.X25519::class.java) { KeyPairGeneratorSpi.X25519() }
        add("KeyAgreement", "X25519", KeyAgreementSpi.X25519::class.java) { KeyAgreementSpi.X25519() }
        add("KeyFactory", "X25519", KeyFactorySpi.X25519::class.java) { KeyFactorySpi.X25519() }
        add("KeyFactory", "Ed25519", KeyFactorySpi.Ed25519::class.java) { KeyFactorySpi.Ed25519() }
        add("Signature", "Ed25519", SignatureSpi.Ed25519::class.java) { SignatureSpi.Ed25519() }
    }

    /** Made here and not by its name, which R8 wouldn't see. */
    private fun add(type: String, algorithm: String, made: Class<*>, make: () -> Any) =
        putService(object : Service(this, type, algorithm, made.name, null, null) { override fun newInstance(parameter: Any?) = make() })

    @Synchronized fun install() {
        SecurityUtils.setRegisterBouncyCastle(false)
        // First: a key that Android's makes is one sshj can't write.
        if (Security.getProviders().first() === this) return
        Security.removeProvider(name)
        Security.insertProviderAt(this, 1)
    }
}

/** Gives sshj the socket that is already connected. */
private class Connected(private val socket: Socket) : SocketFactory() {
    override fun createSocket() = socket
    override fun createSocket(host: String?, port: Int) = socket
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = socket
    override fun createSocket(host: InetAddress?, port: Int) = socket
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int) = socket
}
