// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import okhttp3.OkHttpClient
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * What F132 trusts. An SSH host key only passes if it is the one the user accepted, by its SHA-256 fingerprint: [accepts]. A
 * certificate, of WebDAV or FTPS, that checks against the device's authorities and has the host's name needs nothing; any other is as
 * the SSH key. Both [trustManager] and [hostnameVerifier] go with every connection: neither is enough alone. When one is refused,
 * [refusal] says why.
 */
internal class ServerTrust(private val trusted: String?, authorities: KeyStore? = null) {
    private val system by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(authorities) }.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    /** What to throw instead of the connection's own failure, if it was the key's or the certificate's. */
    @Volatile var refusal: IOException? = null
        private set

    private fun accepted(certificate: X509Certificate) = accepts("TLS", fingerprint(certificate.encoded))

    /** Whether it is the one the user accepted. */
    fun accepts(kind: String, fingerprint: String): Boolean {
        if (fingerprint == trusted) return true
        refusal = if (trusted == null) UntrustedServer(kind, fingerprint) else NetworkFailure(FailureReason.CHANGED)
        return false
    }

    @Suppress("CustomX509TrustManager") // It adds to the system's check, never leaves one out: what that refuses needs the user's word.
    val trustManager: X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            try {
                system.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                if (!accepted(chain[0])) throw e
            }
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    /** For a certificate of a known authority that is another host's. */
    val hostnameVerifier = HostnameVerifier { host, session ->
        NAMES.verify(host, session) || runCatching { session.peerCertificates[0] as X509Certificate }.getOrNull()?.let(::accepted) == true
    }

    companion object {
        /** OkHttp's own, as the platform's isn't the same on every version. */
        private val NAMES: HostnameVerifier by lazy { OkHttpClient().hostnameVerifier }

        /** Of a key or a certificate, as F130 keeps it: [UntrustedServer.shown] is for people. */
        fun fingerprint(encoded: ByteArray) =
            "sha256:" + MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it) }
    }
}
