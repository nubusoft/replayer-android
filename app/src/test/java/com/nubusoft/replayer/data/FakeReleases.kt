// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import fi.iki.elonen.NanoHTTPD
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Date
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Forgejo of the test's own with one release, [tag], of the repository [name], over TLS: its answers are as version 15 gives them. Or a [github]:
 * its API elsewhere, and its files after a redirection. [stop] it at the end.
 */
class FakeReleases(private val name: String, private val tag: String, private val github: Boolean = false) : NanoHTTPD("localhost", 0) {
    private val trusting: javax.net.ssl.SSLSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
    val files = linkedMapOf<String, ByteArray>()
    /** The files asked for, in order. */
    val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** The file `SHA256SUMS`; null: the release has none. */
    var sums: (() -> String)? = { files.entries.joinToString("") { (name, bytes) -> "${sha256(bytes)}  $name\n" } }
    /** What changes in the answer; and another answer altogether, null being the 404 of a repository with no release. */
    var release: JSONObject.() -> Unit = {}
    var answer: () -> String? = { json().toString() }
    /** One that isn't public, or isn't there, answers 404 to everything. */
    var public = true
    /** Instead of any answer. */
    var fails: Response.Status? = null
    val repo get() = "https://localhost:$listeningPort/nubusoft/$name"
    private val api = if (github) "/repos/nubusoft/$name" else "/api/v1/repos/nubusoft/$name"
    val releases by lazy { if (github) Releases(repo, "https://localhost:$listeningPort$api") else Releases(repo) }

    fun json(): JSONObject {
        val sizes = files.mapValues { it.value.size } + (sums?.let { mapOf("SHA256SUMS" to it().length) } ?: emptyMap())
        return JSONObject().put("id", 1).put("tag_name", tag).put("body", "**Novedades**\r\n- Una\r\n\r\n**Instalación**\r\nDescarga").put("draft", false).put("prerelease", false)
            .put("assets", JSONArray(sizes.map { (name, size) -> JSONObject().put("name", name).put("size", size).put("type", "attachment").put("browser_download_url", "$repo/releases/download/$tag/$name") }))
            .apply(release)
    }

    fun asset(name: String, change: JSONObject.() -> Unit): JSONObject.() -> Unit = {
        getJSONArray("assets").let { all -> (0 until all.length()).map(all::getJSONObject).single { it.getString("name") == name }.change() }
    }

    override fun serve(session: IHTTPSession): Response {
        val page = "/nubusoft/$name/releases/download/$tag/"
        if (github && session.uri.startsWith(page)) return newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "")
            .apply { addHeader("Location", "https://localhost:$listeningPort/objects/${session.uri.removePrefix(page)}?signed=1") }
        fails?.let { return newFixedLengthResponse(it, "text/plain", "") }
        val file = session.uri.removePrefix(if (github) "/objects/" else page)
        asked += file
        val bytes = when {
            session.uri == api -> "{}".toByteArray().takeIf { public }
            session.uri == "$api/releases/latest" -> answer()?.toByteArray()?.takeIf { public }
            file == "SHA256SUMS" -> sums?.invoke()?.toByteArray()
            else -> files[file]
        } ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "application/json", """{"message":"The target couldn't be found."}""")
        return newFixedLengthResponse(Response.Status.OK, "application/octet-stream", bytes.inputStream(), bytes.size.toLong())
    }

    init {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val own = X500Name("CN=localhost")
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(own, BigInteger.ONE, Date(now - 60_000), Date(now + 3_600_000), own, pair.public)
            .addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.dNSName, "localhost")))
        val certificate = JcaX509CertificateConverter().getCertificate(builder.build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private)))
        val keys = KeyStore.getInstance("PKCS12").apply { load(null, null); setKeyEntry("a", pair.private, CharArray(0), arrayOf(certificate)); setCertificateEntry("b", certificate) }
        val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, CharArray(0)) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        val tls = SSLContext.getInstance("TLS").apply { init(manager.keyManagers, trust.trustManagers, null) }
        makeSecure(tls.serverSocketFactory, null)
        HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
    }

    override fun stop() {
        super.stop()
        HttpsURLConnection.setDefaultSSLSocketFactory(trusting)
    }

    companion object {
        fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}
