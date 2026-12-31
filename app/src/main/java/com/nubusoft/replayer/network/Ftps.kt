// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import org.apache.commons.net.ftp.FTPSClient
import java.io.IOException
import java.security.KeyStore
import java.security.cert.Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/** FTP with explicit TLS (RFC 4217) for commands and data. */
internal fun openFtps(server: NetworkServer, wait: FirstAnswer = FirstAnswer()): ServerFiles = openFtps(server, null, wait)

/** [authorities]: instead of the device's, for tests. */
internal fun openFtps(server: NetworkServer, authorities: KeyStore?, wait: FirstAnswer = FirstAnswer()): ServerFiles = FtpFiles(server) {
    val trust = ServerTrust(server.trusted, authorities)
    SecureFtp(server, trust, SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust.trustManager), null) })
}.apply { connect(wait) }

/**
 * The library's own trust only looks at a certificate's dates: [context] and the verifier put [trust] in its place. The context is
 * of this sign-in alone, so that its data connections go on with its own TLS session, which many servers demand of them.
 */
private class SecureFtp(private val server: NetworkServer, private val trust: ServerTrust, private val context: SSLContext) : FTPSClient(false, context), FtpLink {
    override val client get() = this
    override val sockets = FtpSockets(server.realPort)
    private val versions = context.supportedSSLParameters.protocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
    private var certificate: Certificate? = null

    init {
        hostnameVerifier = trust.hostnameVerifier
        enabledProtocols = versions
    }

    override fun sslNegotiation() {
        super.sslNegotiation()
        certificate = (_socket_ as SSLSocket).session.peerCertificates[0]
    }

    override fun protect() {
        try {
            execPBSZ(0)
            execPROT("P")
        } catch (_: SSLException) {
            // It would send the files unprotected.
            throw NetworkFailure(FailureReason.PROTOCOL)
        }
        // That put the library's own there, which would start a new TLS session for each data connection.
        setSocketFactory(sockets)
    }

    override fun data(command: String, argument: String?): FtpData? {
        val raw = _openDataConnection_(command, argument) ?: return null
        val tls = context.socketFactory.createSocket(raw, server.host, server.realPort, true) as SSLSocket
        tls.enabledProtocols = versions
        tls.soTimeout = raw.soTimeout
        tls.startHandshake()
        // The same server at the other end, not just one that is trusted too.
        if (tls.session.peerCertificates[0] != certificate) throw NetworkFailure(FailureReason.CHANGED)
        return FtpData(raw, tls)
    }

    /** Only the first connection can ask for a certificate to be accepted: a data connection has to show that same one. */
    override fun refusal(connecting: Boolean): IOException? = trust.refusal?.let { if (connecting) it else NetworkFailure(FailureReason.CHANGED) }
}
