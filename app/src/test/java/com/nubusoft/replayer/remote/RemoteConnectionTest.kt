// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress
import java.security.KeyStore
import java.security.interfaces.ECPublicKey
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

/** How the phone reaches the page: the certificate and the address. */
class RemoteConnectionTest {
    /** F10 */
    @Test fun `the certificate is ECDSA on P-256, lasts an hour and is another each time`() {
        val (_, cert) = RemoteConfigServer.certificate()
        val curve = (cert.publicKey as ECPublicKey).params
        assertEquals(256, curve.order.bitLength())
        assertEquals("P-256's own order", "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", curve.order.toString(16))
        assertEquals("SHA256WITHECDSA", cert.sigAlgName.uppercase())
        cert.verify(cert.publicKey)
        cert.checkValidity()
        assertEquals(60 * 60 * 1000L, cert.notAfter.time - cert.notBefore.time)
        assertNotEquals(cert.publicKey, RemoteConfigServer.certificate().second.publicKey)
    }

    @Test fun `only TLS 1,2 and 1,3 are spoken`() {
        assertEquals(listOf("TLSv1.2"), safeProtocols(arrayOf("SSLv3", "TLSv1", "TLSv1.1", "TLSv1.2")).toList())
        assertEquals(listOf("TLSv1.3", "TLSv1.2"), safeProtocols(arrayOf("TLSv1.3", "TLSv1.2", "TLSv1.1", "SSLv2Hello")).toList())
    }

    /** F11 */
    @Test fun `the address is the one that reaches the internet, or else the first that isn't loopback`() {
        fun ip(text: String) = InetAddress.getByName(text)
        val own = listOf("127.0.0.1", "fe80::1", "192.0.2.2", "198.51.100.20").map(::ip)
        assertEquals(ip("198.51.100.20"), pageAddress(ip("198.51.100.20"), own))
        for (none in listOf(null, ip("0.0.0.0"), ip("127.0.0.1"), ip("2001:db8::1"))) assertEquals("$none", ip("192.0.2.2"), pageAddress(none, own))
        assertNull(pageAddress(null, own.take(2)))
    }

    /** F10 */
    @Test fun `a phone that accepts the certificate gets through`() {
        val made = RemoteConfigServer.certificate()
        val accepted = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null); setCertificateEntry("replayer", made.second) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(accepted) }
        val phone = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory
        val home = InetAddress.getLoopbackAddress()
        (RemoteConfigServer.sslServerSocketFactory(made).createServerSocket(0, 1, home) as SSLServerSocket).use { server ->
            val page = thread { server.accept().use { it.getOutputStream().write(7) } }
            (phone.createSocket(home, server.localPort) as SSLSocket).use {
                it.soTimeout = 10_000
                assertEquals(7, it.inputStream.read())
                assertEquals(made.second, it.session.peerCertificates.single())
            }
            page.join()
        }
    }
}
