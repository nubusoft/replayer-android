// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.remote

import com.nubusoft.replayer.data.APP_LANGUAGES
import com.nubusoft.replayer.data.Kept
import com.nubusoft.replayer.data.KeptStore
import com.nubusoft.replayer.data.LogoKind
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Releases
import com.nubusoft.replayer.data.ServiceCheck
import com.nubusoft.replayer.data.ServiceChecks
import com.nubusoft.replayer.data.mustBeAsked
import com.nubusoft.replayer.player.Ahead
import com.nubusoft.replayer.player.AudioDecoding
import com.nubusoft.replayer.player.EngineKind
import com.nubusoft.replayer.player.Opening
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import com.nubusoft.replayer.R
import com.nubusoft.replayer.addon.Addon
import com.nubusoft.replayer.addon.AddonRefused
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.Part
import com.nubusoft.replayer.addon.Refusal
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.SourceInfo
import com.nubusoft.replayer.catalog.TrackCombo
import com.nubusoft.replayer.data.SubtitleStyle
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.data.appLanguage
import com.nubusoft.replayer.data.cleanText
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.network.ExploreResult
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.FailureReason
import com.nubusoft.replayer.network.LibraryFolder
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.UntrustedServer
import com.nubusoft.replayer.network.check
import com.nubusoft.replayer.network.folderOf
import com.nubusoft.replayer.network.parseServers
import com.nubusoft.replayer.network.toJson
import com.nubusoft.replayer.origin.Origin
import com.nubusoft.replayer.usenet.UsenetAccount
import com.nubusoft.replayer.usenet.parseAccounts
import com.nubusoft.replayer.usenet.toJson
import com.nubusoft.replayer.nebula.ConfigImporter
import com.nubusoft.replayer.nebula.ImportRefused
import com.nubusoft.replayer.nebula.importFailed
import com.nubusoft.replayer.nebula.NebulaException
import com.nubusoft.replayer.net.TooLargeException
import com.nubusoft.replayer.player.BOOST_LEVELS
import com.nubusoft.replayer.ui.failureText
import com.nubusoft.replayer.ui.isTv
import com.nubusoft.replayer.ui.InterfaceMode
import com.nubusoft.replayer.ui.TEXT_SIZES
import com.nubusoft.replayer.ui.Themes
import com.nubusoft.replayer.ui.importedThemes
import com.nubusoft.replayer.themes.ThemeRefused
import com.nubusoft.replayer.ui.interfaceMode
import com.nubusoft.replayer.ui.text
import com.nubusoft.replayer.ui.textSize
import com.nubusoft.replayer.ui.themeOf
import com.nubusoft.replayer.ui.languageName
import com.nubusoft.replayer.work.CatalogWork
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipException
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/** Why a request was refused, told to the page in the app's language (standard F15): [text], and the field it is [about]. Never what was sent. */
internal class SettingsRejected(@StringRes val text: Int, val about: String = "") : Exception()

/** The catalog couldn't be imported: nothing is saved. */
private class ImportFailed(override val cause: Exception) : Exception()

private fun invalid(field: String) = SettingsRejected(R.string.remote_error_field, field)

/** What a service said about a key ([ServiceChecks]), for the page to put into words. */
internal class Checked(val service: String, val result: ServiceCheck) {
    fun toJson(): JSONObject = JSONObject().put("service", service).put("result", result.name)
}

/** The service refused a new key: nothing is saved. */
internal class KeyRefused(val checked: Checked) : Exception()

/** The whole form is a few KB; a theme file (ThemeFile.MAX_CHARS) can nearly double as a JSON string. */
internal const val MAX_BODY_BYTES = 128 * 1024

/** The page of one phone takes a few connections: more than this is someone keeping the television busy. */
internal const val MAX_CONNECTIONS = 12
internal const val MAX_CONNECTIONS_EACH = 6
/** For a whole request to come in, from TLS's first byte on. */
private const val REQUEST_MS = 10_000L

/** What Android enables by itself goes down to TLS 1.0, and to SSL 3 on Android 7. 1.3 comes with Android 10. */
internal fun safeProtocols(supported: Array<String>): Array<String> = supported.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()

/** A request must say its size, and it must fit. */
internal fun bodySizeOk(contentLength: String?): Boolean = contentLength?.trim()?.toLongOrNull()?.let { it in 0..MAX_BODY_BYTES } == true

private val SECTIONS = setOf("catalog", "origin", "debrid", "tmdb", "trakt", "playback", "subtitles", "language", "interface", "app", "theme", "check")

/**
 * Whether [peer] is in the home: a private address, or one next to any of the device's [own] (some homes use public
 * ones inside). IPv4 only, as the QR code's address.
 */
internal fun isNear(peer: InetAddress, own: List<InetAddress>): Boolean =
    peer is Inet4Address && (peer.isSiteLocalAddress || peer.isLinkLocalAddress || peer.isLoopbackAddress ||
        own.any { it is Inet4Address && !it.isLoopbackAddress && it.address.take(3) == peer.address.take(3) })

private fun isNear(peer: InetAddress?): Boolean {
    return peer != null && isNear(peer, ownAddresses())
}

private fun ownAddresses(): List<InetAddress> =
    runCatching { NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.toList() }.getOrDefault(emptyList())

/**
 * The address for the QR code (standard F11): the IPv4 the device reaches the internet with ([routed]), which is the right one when it
 * has several networks; without one, the first of its [own] that isn't loopback.
 */
internal fun pageAddress(routed: InetAddress?, own: List<InetAddress>): InetAddress? =
    (listOfNotNull(routed) + own).firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isAnyLocalAddress }

/**
 * The address the default route leaves by, or null without one. Connecting a UDP socket sends nothing: the system only picks the route, here
 * to an address reserved for documentation (RFC 5737). On a thread of its own, as Android may refuse sockets on the main one.
 */
private fun routedAddress(): InetAddress? {
    var address: InetAddress? = null
    thread { address = runCatching { DatagramSocket().use { it.connect(InetSocketAddress("192.0.2.1", 9)); it.localAddress } }.getOrNull() }.join()
    return address
}

/** The request as JSON, its sections objects. */
internal fun parseSettings(body: String?): JSONObject {
    // Not the parser's own message: it quotes the text, which may be a key.
    val doc = try { JSONObject(body ?: "") } catch (_: JSONException) { throw SettingsRejected(R.string.remote_error_json) }
    for (name in SECTIONS) if (doc.has(name) && doc.opt(name) !is JSONObject) throw SettingsRejected(R.string.remote_error_object, name)
    // A theme is a file, not something typed.
    for (name in doc.keys().asSequence().toList()) if (name != "theme") doc.put(name, cleaned(doc.get(name)))
    return doc
}

/** Why an import failed, for the log, in fixed words: the network's own messages name the address typed, or one inside the package. */
internal fun importFailure(e: Exception): String = when (e) {
    is ImportRefused -> e.message.orEmpty()
    // Of [com.nubusoft.replayer.nebula.Boot.parse], the only one here: it names the field of sync.json.
    is NebulaException -> "sync configuration: ${e.message}"
    is TooLargeException -> "the package is too big"
    is ZipException -> "the package is not a valid ZIP"
    is IOException -> "the address could not be reached"
    else -> "the package could not be read"
}

/** [value] with its texts as a field on the device would have taken them; numbers must already come as such. */
private fun cleaned(value: Any): Any = when (value) {
    is String -> cleanText(value)
    is JSONObject -> value.apply { for (name in keys().asSequence().toList()) put(name, cleaned(get(name))) }
    is JSONArray -> value.apply { for (i in 0 until length()) put(i, cleaned(get(i))) }
    else -> value
}

/** A text sent as anything else is refused, not converted (standard F25). */
private fun JSONObject.text(name: String, section: String): String =
    opt(name) as? String ?: throw invalid("$section.$name")

/** `true` empties all that is kept; the name of a kind, that one. */
internal fun kindsToEmpty(value: Any?): List<String> = when (value) {
    true -> KeptStore.KINDS
    false -> emptyList()
    in KeptStore.KINDS -> listOf(value as String)
    else -> throw invalid("app.emptyStorage")
}

/**
 * The phone-config server (docs/remote-config.md): open only while Settings shows its QR code, on a random
 * port of the one address the QR code gives, answering only requests that carry [key] (fresh each start) as a Bearer token. Same model as Replayer for LG:
 * self-signed HTTPS, the key lives in the URL fragment (never sent to the server), the page reads/writes the
 * same fields as every Settings section (catalog providers, debrid, TMDB, language, playback, subtitles, updates) through a
 * small JSON API, so a TV never needs the remote's keyboard.
 */
class RemoteConfigServer private constructor(
    private val app: com.nubusoft.replayer.ReplayerApp,
    private val key: String,
    /** The only one it listens on (standard F12b); null without a network: nothing is served. */
    private val address: InetAddress?,
    private val secure: Boolean,
) : NanoHTTPD(address?.hostAddress, 0) {

    /** The page's own, as a browser names it in `Origin`. */
    private val pageOrigin by lazy { "${if (secure) "https" else "http"}://$host" }
    private val host by lazy { "${address?.hostAddress}:$listeningPort" }

    /**
     * What the QR code encodes, key included; null without a network.
     * Built lazily, not at construction: [listeningPort] is only assigned once [start] has bound
     * the socket, which [Companion.start] does after creating this instance.
     */
    val url: String? by lazy { address?.let { "$pageOrigin/#$key" } }

    companion object {
        /** An hour is far more than it takes, and it is the certificate's life too. */
        const val LIFE_MS = 60 * 60 * 1000L

        /** Names left out that the page is given of each folder (standard F28). */

        /** 128 random bits, hex-encoded. */
        private fun randomKey(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun start(app: com.nubusoft.replayer.ReplayerApp, secure: Boolean, address: InetAddress? = pageAddress(routedAddress(), ownAddresses())): RemoteConfigServer {
            val server = RemoteConfigServer(app, randomKey(), address, secure)
            if (address == null) return server
            if (secure) server.makeSecure(sslServerSocketFactory(), safeProtocols(SSLContext.getDefault().supportedSSLParameters.protocols))
            server.start(SOCKET_READ_TIMEOUT, false)
            return server
        }

        /** A fresh self-signed certificate and its key, ECDSA on P-256 (standard F10): one per server start, never persisted. */
        internal fun certificate(): Pair<PrivateKey, X509Certificate> {
            val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val now = Date()
            val notAfter = Date(now.time + LIFE_MS)
            val name = X500Name("CN=Replayer")
            val builder: X509v3CertificateBuilder = JcaX509v3CertificateBuilder(
                name, BigInteger.valueOf(SecureRandom().nextLong()), now, notAfter, name, keyPair.public,
            )
            val signer = JcaContentSignerBuilder("SHA256withECDSA").build(keyPair.private)
            return keyPair.private to JcaX509CertificateConverter().getCertificate(builder.build(signer))
        }

        internal fun sslServerSocketFactory(certificate: Pair<PrivateKey, X509Certificate> = certificate()): javax.net.ssl.SSLServerSocketFactory {
            val (key, cert) = certificate
            val keyStore = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("replayer", key, CharArray(0), arrayOf(cert))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, CharArray(0)) }
            val context = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
            return context.serverSocketFactory
        }
    }

    /** The page speaks the app's language, whatever the phone's. */
    private val language get() = appLanguage(app)

    private val opened = SystemClock.elapsedRealtime()
    val expired get() = SystemClock.elapsedRealtime() - opened >= LIFE_MS

    private fun authorized(session: IHTTPSession): Boolean {
        val header = session.headers["authorization"] ?: return false
        if (!header.startsWith("Bearer ")) return false
        return constantTimeEquals(header.removePrefix("Bearer "), key)
    }

    /** The time taken doesn't reveal how much of a guess matched. */
    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    /** The connections open now, and whose each is. */
    private val connected = ConcurrentHashMap<ClientHandler, InetAddress>()
    private val clock = Timer("remote-config", true)
    internal var requestMs = REQUEST_MS
    internal var askOrigin: (Origin) -> ServiceCheck = ServiceChecks::origin
    internal var askUsenet: (UsenetAccount) -> ServiceCheck = ServiceChecks::usenet

    init {
        setAsyncRunner(object : DefaultAsyncRunner() {
            override fun closed(clientHandler: ClientHandler) { super.closed(clientHandler); connected -= clientHandler }
        })
    }

    override fun stop() {
        super.stop()
        clock.cancel()
    }

    /**
     * Someone from outside the home gets no answer at all (standard F10), not even TLS's: nothing is read or written. Nor does whoever has
     * too many connections open.
     */
    public override fun createClientHandler(finalAccept: Socket, inputStream: InputStream): ClientHandler {
        val from = finalAccept.inetAddress
        if (isNear(from) && connected.size < MAX_CONNECTIONS && connected.values.count { it == from } < MAX_CONNECTIONS_EACH)
            return super.createClientHandler(finalAccept, Incoming(finalAccept, inputStream)).also { connected[it] = from }
        return object : ClientHandler(inputStream, finalAccept) {
            override fun run() { close(); asyncRunner.closed(this) }
        }
    }

    /** What a connection sends. A request that hasn't come in whole by [requestMs] closes it, however slowly it goes on arriving. */
    private inner class Incoming(private val socket: Socket, from: InputStream) : FilterInputStream(from) {
        private var limit: TimerTask? = null

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (limit == null) {
                incoming.set(this)
                limit = object : TimerTask() { override fun run() { runCatching { socket.close() } } }.also { runCatching { clock.schedule(it, requestMs) } }
            }
            return super.read(b, off, len)
        }

        fun arrived() { limit?.cancel(); limit = null }

        override fun close() { arrived(); super.close() }
    }

    /** That of the request being answered: each connection has its own thread. */
    private val incoming = ThreadLocal<Incoming>()

    /** In memory only: NanoHTTPD's own parseBody writes what passes 1 KB to a file, with its passwords. Its size is known to fit. */
    private fun body(session: IHTTPSession): String {
        val bytes = ByteArray(session.headers.getValue("content-length").trim().toInt())
        var at = 0
        while (at < bytes.size) at += session.inputStream.read(bytes, at, bytes.size - at).also { if (it < 0) throw EOFException() }
        return String(bytes, Charsets.UTF_8)
    }

    override fun serve(session: IHTTPSession): Response {
        return answer(session).apply {
            addHeader("Cache-Control", "no-store")
            addHeader("X-Content-Type-Options", "nosniff")
            addHeader("Referrer-Policy", "no-referrer")
            addHeader("Cross-Origin-Resource-Policy", "same-origin")
            // The page brings its own.
            if (getHeader("Content-Security-Policy") == null) addHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
        }
    }

    /** Another site open in the phone's browser can reach this address too, or give its own name for it: neither gets anything (standard F12b). */
    private fun meant(session: IHTTPSession): Boolean =
        session.headers["host"] == host && session.headers["origin"].let { it == null || it == pageOrigin }

    private fun answer(session: IHTTPSession): Response {
        if (session.method != Method.POST) incoming.get()?.arrived()
        if (session.headers["host"] == null) return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "").apply { closeConnection(true) }
        if (!meant(session)) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "").apply { closeConnection(true) }
        if (expired) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "").apply { closeConnection(true) }
        val path = session.uri
        if (session.method == Method.GET && path == "/") {
            val page = RemotePage.html(app.themes.words(language), language)
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page).apply { addHeader("Content-Security-Policy", RemotePage.policy(page)) }
        }
        if (path != "/api/settings") return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "")
        if (!authorized(session)) return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "")
        return try {
            when (session.method) {
                Method.GET -> newFixedLengthResponse(Response.Status.OK, "application/json", settingsDocument().toString())
                Method.POST -> {
                    if (!bodySizeOk(session.headers["content-length"])) return rejected(say(R.string.remote_error_size)).apply { closeConnection(true) }
                    val doc = parseSettings(body(session))
                    incoming.get()?.arrived()
                    val network = doc.optJSONObject("check")?.takeIf { it.has("network") }?.let(::checkNetwork)
                    val checked = if (network != null) emptyList() else if (doc.has("check")) listOf(checkService(doc.getJSONObject("check"))) else applySettings(doc)
                    val answer = settingsDocument().put("checked", JSONArray(checked.map { it.toJson() })).putOpt("networkCheck", network)
                    newFixedLengthResponse(Response.Status.OK, "application/json", answer.toString())
                }
                else -> newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "")
            }
        } catch (e: SettingsRejected) {
            rejected(say(e.text, e.about))
        } catch (e: ImportFailed) {
            rejected(importFailed(e.cause, ::say))
        } catch (e: AddonRefused) {
            rejected(say(R.string.provider_add_failed, say(e.why.text)))
        } catch (e: ThemeRefused) {
            rejected(app.themes.explain(e, language))
        } catch (e: KeyRefused) {
            val answer = JSONObject().put("error", say(R.string.remote_error_refused, e.checked.service)).put("checked", JSONArray(listOf(e.checked.toJson())))
            newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", answer.toString())
        } catch (e: Exception) {
            // Left to NanoHTTPD it would be logged with its message, which can hold what was sent (a key).
            Log.w("replayer.remote", "settings request failed: ${e.javaClass.simpleName}")
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "application/json", JSONObject().put("error", say(R.string.remote_error_internal)).toString())
        }
    }

    private fun say(@StringRes text: Int, about: String = ""): String = app.themes.words(language).getString(text, about)

    private fun rejected(message: String): Response =
        newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", JSONObject().put("error", message).toString())

    /** Asks one service about what is saved, or about a Usenet server as typed in the page. Saves nothing. */
    private fun checkService(c: JSONObject): Checked {
        val secrets = Playback.secrets
        val service = c.optString("service")
        if (c.has("addon")) {
            val addon = secrets.addons.firstOrNull { it.id == c.opt("addon") } ?: throw invalid("check.addon")
            if (!addon.enabled) throw invalid("check.addon.enabled")
            val answer = ServiceChecks.addon(addon)
            // What it gives may be other now.
            if (secrets.addons.any { it.id == addon.id && it.manifest != addon.manifest }) app.catalog.reload()
            return Checked(addon.manifest.name, answer)
        }
        Debrid.entries.firstOrNull { it.name == service }?.let { d ->
            return Checked(d.label, secrets.key(d)?.let { ServiceChecks.debrid(d, it) } ?: throw SettingsRejected(R.string.remote_error_no_key))
        }
        return when (service) {
            "TMDB" -> Checked("TMDB", secrets.tmdbKey()?.let(ServiceChecks::tmdb) ?: throw SettingsRejected(R.string.remote_error_no_key))
            "ORIGIN" -> Checked("Origin", secrets.origin()?.let(ServiceChecks::origin) ?: throw SettingsRejected(R.string.remote_error_no_provider))
            "USENET" -> {
                val account = runCatching { parseAccounts(JSONArray().put(c.getJSONObject("server")), secrets.usenetAccounts).single() }
                    .getOrElse { throw SettingsRejected(R.string.remote_error_usenet) }
                if (!account.enabled) throw invalid("check.server.enabled")
                Checked(account.name, ServiceChecks.usenet(account))
            }
            else -> throw invalid("check.service")
        }
    }

    /** What was last shown of each server that asked to be trusted, by [place]: nothing else can be accepted from the page (standard F25). */
    private val shown = ConcurrentHashMap<String, UntrustedServer>()
    private fun place(s: NetworkServer) = "${s.protocol.id}|${s.host}|${s.realPort}"

    /**
     * Connects to a server of the Network tab as typed (standard F28). Saves nothing. One that has to be trusted answers with its
     * kind and fingerprint, as B912 shows them; asked again with that fingerprint as `accept`, it goes on if it is still the same one.
     */
    private fun checkNetwork(c: JSONObject): JSONObject {
        val accept = if (c.has("accept")) c.opt("accept") as? String ?: throw invalid("check.accept") else null
        val typed = runCatching { parseServers(JSONArray().put(c.getJSONObject("network")), Playback.secrets.networkServers).single() }
            .getOrElse { throw invalid("check.network") }
        val failure = try {
            try {
                typed.check()
            } catch (e: UntrustedServer) {
                shown[place(typed)] = e
                when (accept) {
                    null -> return JSONObject().put("kind", e.kind).put("fingerprint", e.shown)
                    e.shown -> typed.copy(trusted = e.fingerprint).check()
                    else -> throw NetworkFailure(FailureReason.CHANGED)
                }
            }
            null
        } catch (e: IOException) {
            failureText(e)
        }
        return JSONObject().put("reason", failure?.let(app.resources::getResourceEntryName) ?: JSONObject.NULL).put("message", failure?.let { say(it) } ?: JSONObject.NULL)
    }

    /** Settings as the phone page sees them: secrets never leave the TV, only whether they're set. */
    private fun settingsDocument(): JSONObject {
        val secrets = Playback.secrets
        val prefs = app.userPrefs
        val sub = prefs.subtitleStyle
        return JSONObject()
            .put("origin", JSONObject().put("url", secrets.originUrl).put("enabled", secrets.originEnabled)
                .put("hasKey", secrets.hasOriginKey()).put("nebula", secrets.nebulaEnabled).put("refused", secrets.origin()?.refused == true))
            .put("addons", JSONArray(secrets.addons.map(::addonDocument)))
            .put("usenetLimit", secrets.usenetLimit)
            .put("usenet", JSONArray(secrets.usenetAccounts.map { it.toJson() }))
            .put("network", JSONArray(secrets.networkServers.map { it.toJson() }))
            .put("networkFavourites", JSONArray(prefs.networkFavourites.filter { f -> secrets.networkServers.any { it.id == f.server } }.map { it.toJson() }))
            .put("networkLibrary", JSONArray(prefs.networkLibrary.filter { f -> secrets.networkServers.any { it.id == f.at.server } }.map(::libraryDocument)))
            .put("usenetDefaultConnections", com.nubusoft.replayer.usenet.UsenetAccount.DEFAULT_CONNECTIONS)
            .put(
                "catalog",
                JSONObject().put("backgroundSync", prefs.backgroundSync).put("syncing", app.catalog.syncing.value != null)
                    .put("nebula", prefs.catalogBoot != null)
                    .put("noticeAccepted", prefs.catalogNotice)
                    .putOpt("failure", app.catalog.failure.value?.takeIf { it.boot == prefs.catalogBoot }?.let {
                        JSONObject().put("message", say(com.nubusoft.replayer.ui.syncErrorText(it.error, it.online))).put("byHand", it.byHand)
                    })
                    .putOpt("updated", prefs.catalogUpdated.takeIf { it > 0 }?.let { JSONObject().put("day", isoDay(it)).putOpt("titles", prefs.catalogTitles) }),
            )
            .put(
                "debrid",
                JSONArray(Debrid.entries.map { d ->
                    JSONObject().put("id", d.name).put("label", d.label).put("keyPage", d.keyPage).put("hasKey", secrets.has(d))
                }),
            )
            .put("languageChoices", JSONArray(SourceInfo.CHOICES.map { JSONArray(listOf(it, languageName(app, it) ?: it)) }))
            .put("tmdb", JSONObject().put("hasKey", secrets.hasTmdbKey()).put("logos", JSONArray(prefs.logoOrder.map { it.name })))
            .apply { app.trakt?.let { put("trakt", it.toJson()) } }
            .put(
                "playback",
                JSONObject().put("combos", JSONArray(prefs.trackCombos.map { it.toJson() })).put("forcedSubtitles", prefs.forcedSubtitles).put("maxQuality", prefs.maxQuality?.name ?: "")
                    .put("preferAtmos", prefs.preferAtmos).put("preferRemux", prefs.preferRemux)
                    .put("engine", prefs.playerEngine.name.takeIf { com.nubusoft.replayer.player.mpvAvailable })
                    .put("audioDecoding", prefs.audioDecoding.name).put("prepare", prefs.prepare).put("addonAhead", prefs.addonAhead)
                    .put("volumeBoost", prefs.volumeBoost).put("volumeBoostOptions", JSONArray(BOOST_LEVELS))
                    .put("dolbyVisionConvert", prefs.dolbyVisionConvert).put("stereo2d", prefs.stereo2d)
                    // TVs only: absent elsewhere, so the page doesn't show it.
                    .apply { if (isTv(app)) put("matchFrameRate", prefs.matchFrameRate).put("matchResolution", prefs.matchResolution).put("preview", prefs.preview) },
            )
            .put(
                "subtitles",
                JSONObject().put("size", sub.size).put("text", sub.text).put("textOpacity", sub.textOpacity)
                    .put("background", sub.background).put("backgroundOpacity", sub.backgroundOpacity).put("font", sub.font)
                    .put("assFileStyle", prefs.assFileStyle)
                    .put(
                        "options",
                        JSONObject().put("size", JSONArray(SubtitleStyle.SIZES)).put("colour", JSONArray(SubtitleStyle.COLOURS.keys))
                            .put("textOpacity", JSONArray(SubtitleStyle.TEXT_OPACITIES))
                            .put("backgroundOpacity", JSONArray(SubtitleStyle.BACKGROUND_OPACITIES))
                            .put("font", JSONArray(SubtitleStyle.FONTS.keys)),
                    ),
            )
            .put(
                "app", JSONObject().put("diskLimit", prefs.diskLimit ?: JSONObject.NULL).put("diskLimits", JSONArray(KeptStore.LIMITS)).put("diskUsed", Kept.store.used)
                    .put("diskUsedBy", JSONObject(KeptStore.KINDS.associateWith(Kept.store::used)))
                    .put("textSize", prefs.textSize).put("textSizes", JSONArray(TEXT_SIZES))
                    .apply { if (com.nubusoft.replayer.data.AppUpdates.enabled) put("updateCheck", prefs.updateCheck).put("updateSource", prefs.updateSource.orEmpty()) }
                    .apply { if (isTv(app)) put("opening", prefs.opening.id).put("openings", JSONArray(Opening.entries.map { it.id })) },
            )
            .put("interface", JSONObject().put("mode", prefs.interfaceMode.name))
            .put("theme", themeDocument())
            .apply { languageTag()?.let { put("language", JSONObject().put("tag", it)) } }
    }

    /** Of its address only the host (standard F17). */
    private fun addonDocument(a: Addon): JSONObject = JSONObject().put("id", a.id).put("kind", Addon.STREMIO).put("name", a.manifest.name).put("description", a.manifest.description)
        .put("host", a.host).putOpt("logo", a.logo?.let { "data:image/png;base64,$it" })
        .put("gives", JSONArray(Part.entries.filter(a::gives).map { it.id })).put("off", JSONArray(a.off.map { it.id })).put("enabled", a.enabled)
        .put("needsTmdb", a.on(Part.TITLES) && Addons.shared?.titles?.needsKey(a) == true)
        .put("refused", a.enabled && com.nubusoft.replayer.data.Refusals.has(a.address))

    /** One of the list that the page sends: an addon that is there ([old]) or a new one, with the address typed for it if there is one. */
    private class SentAddon(val old: Addon?, val address: String?, val enabled: Boolean, val off: Set<Part>)

    /** The whole list, in its order (standard F30). Nothing is asked of anybody yet. */
    private fun sentAddons(list: Any?, saved: List<Addon>): List<SentAddon> {
        val a = list as? JSONArray ?: throw invalid("addons")
        val sent = List(a.length()) { i ->
            val o = a.opt(i) as? JSONObject ?: throw invalid("addons")
            val old = if (o.has("id")) saved.firstOrNull { it.id == o.opt("id") } ?: throw invalid("addons.id") else null
            val address = if (o.has("address")) Addon.addressOf(o.text("address", "addons")) ?: throw AddonRefused(Refusal.ADDRESS) else null
            if (old == null && address == null) throw invalid("addons.address")
            val off = if (!o.has("off")) old?.off.orEmpty() else (o.opt("off") as? JSONArray ?: throw invalid("addons.off"))
                .let { off -> List(off.length()) { j -> Part.entries.firstOrNull { it.id == off.opt(j) } ?: throw invalid("addons.off") }.toSet() }
            // The same address again changes nothing.
            SentAddon(old, address.takeIf { it != old?.address }, if (o.has("enabled")) bool(o, "enabled", "addons") else old?.enabled ?: true, off)
        }
        if (sent.mapNotNull { it.old?.id }.let { it.size != it.toSet().size }) throw invalid("addons.id")
        if (sent.map { it.address ?: it.old!!.address }.let { it.size != it.toSet().size }) throw AddonRefused(Refusal.ALREADY)
        return sent
    }

    /** A folder in the catalog, with how it is going (standard F28). */
    private fun libraryDocument(f: LibraryFolder): JSONObject {
        val explorer = NetworkExplorer.shared
        return f.toJson().putOpt("result", explorer?.result(f.id)?.let(::resultDocument)).putOpt("exploring", explorer?.seen?.get(f.id))
            .put("unmatched", JSONArray((explorer?.unread(f.id).orEmpty().mapNotNull { f.inside(it)?.plus("/") } + explorer?.leftOut(f.id).orEmpty().mapNotNull(f::inside)).take(NetworkTitles.PAGE)))
    }

    private fun isoDay(atMs: Long) = Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()).toLocalDate().toString()

    /** Null: it hasn't been explored yet. */
    private fun resultDocument(r: ExploreResult): JSONObject? {
        r.failure?.let { val text = failureText(NetworkFailure(it)); return JSONObject().put("reason", app.resources.getResourceEntryName(text)).put("message", say(text)) }
        if (r.atMs == 0L) return null
        return JSONObject().put("titles", r.titles).put("leftOut", r.left).putOpt("unread", r.unread.takeIf { it > 0 }).put("day", isoDay(r.atMs))
    }

    /** The one in use comes whole, as the file the page saves. */
    private fun themeDocument(): JSONObject {
        val theme = themeOf(app.userPrefs.theme)
        return JSONObject().put("id", theme.id).put("imported", theme.name != null)
            .put("choices", JSONArray((Themes + importedThemes.value).map { JSONArray(listOf(it.id, app.themes.nameOf(it, language))) }))
            .put("css", JSONObject(pageTheme(theme))).put("fileName", app.themes.fileName(theme.id)).put("file", app.themes.export(theme.id))
    }

    /** The per-app language ("" = automatic), or null where Android has none (before 13). */
    private fun languageTag(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags().substringBefore('-')
        } else null

    /**
     * Validates the whole document first, collecting what to save; nothing is saved if any part is invalid.
     * New keys are then shown to their service, which can refuse them, and the addon import downloads (it can fail on
     * the network); only then is everything saved. Returns what the services said.
     */
    private fun applySettings(doc: JSONObject): List<Checked> {
        val asks = mutableListOf<() -> Checked>()
        val secrets = Playback.secrets
        val prefs = app.userPrefs
        val saves = mutableListOf<() -> Unit>()
        val accepts = doc.optJSONObject("catalog")?.let { it.has("acceptNotice") && bool(it, "acceptNotice", "catalog") } == true
        if (accepts) saves += { prefs.catalogNotice = true }
        fun requireNotice() {
            if (!accepts && !prefs.catalogNotice) throw SettingsRejected(R.string.remote_error_notice)
        }
        if (doc.has("origin")) {
            val r = doc.optJSONObject("origin") ?: throw SettingsRejected(R.string.remote_error_object, "origin")
            val url = (r.opt("url") as? String)?.trim()?.trimEnd('/') ?: throw invalid("origin.url")
            val key = if (r.has("key")) r.opt("key") as? String ?: throw invalid("origin.key") else ""
            val enabled = bool(r, "enabled", "origin")
            val nebula = bool(r, "nebula", "origin")
            if (!secrets.validCatalogs(url, key, enabled)) throw invalid("origin.url / origin.key")
            if (url.isNotEmpty() && url != secrets.originUrl) requireNotice()
            // Switched off it is asked nothing (standard F7), so a saved key is asked when it is switched on (B408).
            if (enabled && (key.isNotEmpty() || !secrets.originEnabled)) asks += {
                val new = if (key.isNotEmpty()) Origin(url, key) else secrets.savedOrigin()
                Checked("Origin", new?.let(askOrigin) ?: ServiceCheck.REFUSED)
            }
            saves += {
                val on = nebula && !secrets.nebulaEnabled
                secrets.setCatalogs(url, key, enabled, nebula)
                app.catalog.reload { prefs.catalogBoot.takeIf { on } }
            }
        }
        val addons = if (doc.has("addons")) sentAddons(doc.opt("addons"), secrets.addons) else null
        if (addons?.any { it.address != null } == true) requireNotice()
        if (doc.has("usenetLimit")) {
            val limit = doc.opt("usenetLimit")
            if (limit !is Int || limit !in 1..UsenetAccount.MAX_CONNECTIONS)
                throw invalid("usenetLimit")
            saves += { secrets.setUsenetLimit(limit) }
        }
        if (doc.has("usenet")) {
            val accounts = runCatching { parseAccounts(doc.getJSONArray("usenet"), secrets.usenetAccounts) }
                .getOrElse { throw SettingsRejected(R.string.remote_error_usenet) }
            for (new in accounts) if (new.mustBeAsked(secrets.usenetAccounts)) asks += { Checked(new.name, askUsenet(new)) }
            saves += { secrets.setUsenetAccounts(accounts) }
        }
        var servers = secrets.networkServers
        if (doc.has("network")) {
            val typed = runCatching { parseServers(doc.getJSONArray("network"), servers) { server, accept -> shown[place(server)]?.takeIf { it.shown == accept }?.fingerprint } }
                .getOrElse { throw invalid("network") }
            servers = typed
            saves += { secrets.setNetworkServers(typed) }
        }
        fun folders(name: String, saved: List<NetworkAddress>): List<Pair<JSONObject, NetworkAddress>> {
            val list = doc.opt(name) as? JSONArray ?: throw invalid(name)
            return List(list.length()) { i ->
                val o = (list.opt(i) as? JSONObject)?.takeIf { it.opt("server") is String && it.opt("path") is String } ?: throw invalid(name)
                // The limit of a typed path (standard F130), not of one that was found by going there.
                val at = folderOf(o)?.takeIf { at -> servers.any { it.id == at.server } && (at in saved || at.parts.toByteArray().size <= 1024) } ?: throw invalid(name)
                o to at
            }.distinctBy { it.second }
        }
        if (doc.has("networkFavourites")) {
            val favourites = folders("networkFavourites", prefs.networkFavourites).map { it.second }
            saves += { prefs.networkFavourites = favourites }
        }
        var library = prefs.networkLibrary
        if (doc.has("networkLibrary")) {
            val saved = library
            library = folders("networkLibrary", saved.map { it.at }).map { (o, at) ->
                val old = saved.firstOrNull { it.at == at }
                if (o.has("id") && o.opt("id") != old?.id) throw invalid("networkLibrary.id")
                val auto = if (!o.has("mode")) old?.auto == true else when (o.opt("mode")) { "catalog" -> true; "manual" -> false; else -> throw invalid("networkLibrary.mode") }
                val headers = if (o.has("headers")) bool(o, "headers", "networkLibrary") else old?.headers == true
                (old ?: LibraryFolder(at)).copy(auto = auto, headers = headers)
            }
            val new = library.filter { f -> saved.none { it.id == f.id } }
            if (new.isNotEmpty() && !secrets.hasTmdbKey()) throw SettingsRejected(R.string.network_library_needs_tmdb)
            val now = library
            saves += {
                prefs.networkLibrary = now
                explorer { if (saved.any { f -> now.none { it.id == f.id } }) dropped(); new.forEach(::explore) }
            }
        }
        if (doc.has("explore")) {
            val folder = library.firstOrNull { it.id == doc.opt("explore") } ?: throw invalid("explore")
            saves += { explorer { explore(folder) } }
        }
        if (doc.has("cancelExplore")) {
            val folder = library.firstOrNull { it.id == doc.opt("cancelExplore") } ?: throw invalid("cancelExplore")
            saves += { explorer { cancel(folder) } }
        }
        doc.optJSONObject("debrid")?.let { d ->
            for (entry in Debrid.entries) {
                if (d.has(entry.name)) {
                    val k = d.text(entry.name, "debrid").takeIf { it.isNotBlank() }
                    if (k != null) asks += { Checked(entry.label, ServiceChecks.debrid(entry, k)) }
                    saves += { secrets.setKey(entry, k) }
                }
            }
        }
        doc.optJSONObject("tmdb")?.let { t ->
            if (t.has("logos")) {
                val names = t.optJSONArray("logos")?.let { a -> List(a.length()) { a.optString(it) } }
                val order = names?.let(LogoKind::parse) ?: throw invalid("tmdb.logos")
                saves += { prefs.logoOrder = order }
            }
            if (t.has("key")) {
                val k = t.text("key", "tmdb").takeIf { it.isNotBlank() }
                if (k != null) asks += { Checked("TMDB", ServiceChecks.tmdb(k)) }
                saves += { secrets.setTmdbKey(k) }
            }
        }
        val traktAction = doc.optJSONObject("trakt")?.let { t -> (t.opt("action") as? String)?.takeIf { app.trakt != null && it in com.nubusoft.replayer.trakt.Trakt.ACTIONS } ?: throw invalid("trakt.action") }
        doc.optJSONObject("playback")?.let { p ->
            if (p.has("combos")) {
                val v = (p.opt("combos") as? JSONArray)?.let(TrackCombo::parse)
                    ?: throw invalid("playback.combos")
                saves += { prefs.trackCombos = v }
            }
            if (p.has("forcedSubtitles")) { val v = bool(p, "forcedSubtitles", "playback"); saves += { prefs.forcedSubtitles = v } }
            if (p.has("maxQuality")) {
                val v = p.text("maxQuality", "playback")
                val q = if (v.isEmpty()) null else Options.MAX_QUALITIES.firstOrNull { it.name == v }
                    ?: throw invalid("playback.maxQuality")
                saves += { prefs.maxQuality = q }
            }
            if (p.has("preferAtmos")) { val v = bool(p, "preferAtmos", "playback"); saves += { prefs.preferAtmos = v } }
            if (p.has("preferRemux")) { val v = bool(p, "preferRemux", "playback"); saves += { prefs.preferRemux = v } }
            if (p.has("engine")) {
                if (!com.nubusoft.replayer.player.mpvAvailable) throw invalid("playback.engine")
                val v = p.optString("engine")
                val e = EngineKind.entries.firstOrNull { it.name == v }
                    ?: throw invalid("playback.engine")
                saves += { prefs.playerEngine = e }
            }
            if (p.has("prepare")) {
                val v = bool(p, "prepare", "playback")
                saves += { prefs.prepare = v; if (!v) Ahead.stop() }
            }
            if (p.has("addonAhead")) {
                val v = bool(p, "addonAhead", "playback")
                saves += { prefs.addonAhead = v; if (!v) Ahead.stop() }
            }
            if (p.has("audioDecoding")) {
                val v = AudioDecoding.entries.firstOrNull { it.name == p.optString("audioDecoding") }
                    ?: throw invalid("playback.audioDecoding")
                saves += { prefs.audioDecoding = v }
            }
            if (p.has("volumeBoost")) {
                val v = p.opt("volumeBoost") as? Int
                if (v !in BOOST_LEVELS) throw invalid("playback.volumeBoost")
                saves += { prefs.volumeBoost = v!! }
            }
            if (p.has("dolbyVisionConvert")) {
                val v = bool(p, "dolbyVisionConvert", "playback"); saves += { prefs.dolbyVisionConvert = v }
            }
            if (p.has("stereo2d")) {
                val v = bool(p, "stereo2d", "playback"); saves += { prefs.stereo2d = v }
            }
            if (p.has("matchResolution")) {
                if (!isTv(app)) throw invalid("playback.matchResolution")
                val v = bool(p, "matchResolution", "playback"); saves += { prefs.matchResolution = v }
            }
            if (p.has("preview")) {
                if (!isTv(app)) throw invalid("playback.preview")
                val v = bool(p, "preview", "playback"); saves += { prefs.preview = v }
            }
            if (p.has("matchFrameRate")) {
                if (!isTv(app)) throw invalid("playback.matchFrameRate")
                val v = bool(p, "matchFrameRate", "playback"); saves += { prefs.matchFrameRate = v }
            }
        }
        doc.optJSONObject("subtitles")?.let { s ->
            val c = prefs.subtitleStyle
            fun int(name: String, allowed: List<Int>, current: Int): Int {
                if (!s.has(name)) return current
                val v = s.opt(name) as? Int ?: throw invalid("subtitles.$name")
                if (v !in allowed) throw invalid("subtitles.$name")
                return v
            }
            fun str(name: String, allowed: Collection<String>, current: String): String {
                if (!s.has(name)) return current
                val v = s.text(name, "subtitles")
                if (v !in allowed) throw invalid("subtitles.$name")
                return v
            }
            val style = SubtitleStyle(
                size = int("size", SubtitleStyle.SIZES, c.size),
                text = str("text", SubtitleStyle.COLOURS.keys, c.text),
                textOpacity = int("textOpacity", SubtitleStyle.TEXT_OPACITIES, c.textOpacity),
                background = str("background", SubtitleStyle.COLOURS.keys, c.background),
                backgroundOpacity = int("backgroundOpacity", SubtitleStyle.BACKGROUND_OPACITIES, c.backgroundOpacity),
                font = str("font", SubtitleStyle.FONTS.keys, c.font),
            )
            saves += { prefs.subtitleStyle = style }
            if (s.has("assFileStyle")) { val v = bool(s, "assFileStyle", "subtitles"); saves += { prefs.assFileStyle = v } }
        }
        doc.optJSONObject("interface")?.let { i ->
            val v = InterfaceMode.entries.firstOrNull { it.name == i.optString("mode") }
                ?: throw invalid("interface.mode")
            saves += {
                prefs.interfaceMode = v
                // It redraws the app, which closes this page's server: once the answer has gone out.
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ interfaceMode.value = v }, 1_000)
            }
        }
        doc.optJSONObject("theme")?.let { t ->
            if (t.has("import")) {
                val text = t.text("import", "theme")
                val name = if (t.has("fileName")) t.text("fileName", "theme") else ""
                app.themes.check(text, name)
                // The only one that can fail: before any other.
                saves.add(0) { runBlocking { app.themes.import(text, name) } }
            } else {
                val ids = (Themes + importedThemes.value).associateBy { it.id }
                val v = ids[t.text(if (t.has("remove")) "remove" else "id", "theme")] ?: throw invalid(if (t.has("remove")) "theme.remove" else "theme.id")
                if (t.has("remove") && v.name == null) throw invalid("theme.remove")
                saves += { if (t.has("remove")) runBlocking { app.themes.remove(v.id) } else app.themes.choose(v) }
            }
        }
        doc.optJSONObject("language")?.let { l ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) throw invalid("language")
            val tag = l.text("tag", "language")
            if (tag !in APP_LANGUAGES) throw invalid("language.tag")
            saves += { app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag) }
        }
        doc.optJSONObject("app")?.let { a ->
            if (a.has("updateCheck")) { val v = bool(a, "updateCheck", "app"); saves += { prefs.updateCheck = v } }
            if (a.has("updateSource")) {
                val v = a.text("updateSource", "app").takeIf { it.isNotBlank() }?.let { Releases.address(it) ?: throw SettingsRejected(R.string.update_source_invalid) }
                saves += { app.updates.lookIn(v) }
            }
            if (a.has("textSize")) {
                val v = a.opt("textSize").takeIf { it in TEXT_SIZES } as Int? ?: throw invalid("app.textSize")
                saves += { prefs.textSize = v; android.os.Handler(android.os.Looper.getMainLooper()).post { textSize.intValue = v } }
            }
            if (a.has("opening")) {
                if (!isTv(app)) throw invalid("app.opening")
                val v = Opening.entries.firstOrNull { it.id == a.opt("opening") }
                    ?: throw invalid("app.opening")
                saves += { prefs.opening = v }
            }
            if (a.has("diskLimit")) {
                val v = (a.opt("diskLimit") as? Number)?.toLong()?.takeIf { it in KeptStore.LIMITS }
                    ?: throw invalid("app.diskLimit")
                saves += { prefs.diskLimit = v; Kept.store.check() }
            }
            if (a.has("emptyStorage")) { val kinds = kindsToEmpty(a.get("emptyStorage")); saves += { kinds.forEach(Kept::empty) } }
        }
        var refresh = false
        var importUrl = ""
        doc.optJSONObject("catalog")?.let { c ->
            if (c.has("backgroundSync")) {
                val v = bool(c, "backgroundSync", "catalog")
                saves += { prefs.backgroundSync = v; CatalogWork.apply(app, v) }
            }
            importUrl = if (c.has("importUrl")) c.text("importUrl", "catalog").trim() else ""
            refresh = c.has("refresh") && bool(c, "refresh", "catalog") || importUrl.isNotEmpty()
            if (importUrl.isEmpty() && refresh && prefs.catalogBoot == null) throw SettingsRejected(R.string.remote_error_no_provider)
            if (importUrl.isEmpty() && refresh && !(doc.optJSONObject("origin")?.optBoolean("nebula") ?: secrets.nebulaEnabled)) throw invalid("catalog.refresh")
            val remove = c.has("removeNebula") && bool(c, "removeNebula", "catalog")
            if (remove && refresh) throw SettingsRejected(R.string.remote_error_conflict)
            if ((refresh || remove) && app.catalog.syncing.value != null) throw SettingsRejected(R.string.remote_error_busy)
            if (remove) saves += { ConfigImporter.remove(prefs); app.catalog.reload() }
            if (importUrl.isNotEmpty()) {
                requireNotice()
                try { ConfigImporter.validatePackageUrl(importUrl) } catch (e: ImportRefused) { throw importRefused(e) }
            }
        }
        // Only now, with the whole document known to be valid, does anything leave the device: the keys, then the download.
        val checked = asks.map { ask -> ask().also { if (it.result == ServiceCheck.REFUSED) throw KeyRefused(it) } }
        if (addons != null) {
            val shared = Addons.shared!!
            val list = addons.map { s ->
                val new = s.address?.let { shared.read(it + Addon.MANIFEST, beside = emptyList()) }
                if (new != null) new.copy(id = s.old?.id ?: new.id, enabled = s.enabled, off = s.off) else s.old!!.copy(enabled = s.enabled, off = s.off)
            }
            saves += { shared.save(list); app.catalog.reload() }
        }
        if (importUrl.isNotEmpty()) {
            val imported = try {
                ConfigImporter.download(importUrl)
            } catch (e: Exception) {
                throw importRefused(e)
            }
            saves += { ConfigImporter.install(imported, prefs) }
        }
        // Nothing is saved if what is secret can't be (standard F16).
        if (saves.isNotEmpty()) secrets.encrypt("")
        saves.forEach { it() }
        if (traktAction != null) app.trakt?.act(traktAction)
        // The sync runs on its own (it can take minutes); the page sees catalog.syncing until it ends.
        if (refresh) prefs.catalogBoot?.let { app.catalog.refresh(it, byHand = true) }
        return checked
    }

    /** It lives in the main thread. */
    private fun explorer(what: NetworkExplorer.() -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { NetworkExplorer.shared?.what() }
    }

    private fun importRefused(e: Exception): ImportFailed {
        Log.w("replayer.remote", "import failed: ${importFailure(e)}")
        return ImportFailed(e)
    }

    private fun bool(o: JSONObject, name: String, section: String): Boolean =
        o.opt(name) as? Boolean ?: throw invalid("$section.$name")

    private object Options {
        /** Same choices as Settings → Playback. */
        val MAX_QUALITIES = listOf(Quality.FHD, Quality.UHD)
    }
}
