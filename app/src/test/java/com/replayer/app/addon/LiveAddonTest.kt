// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.addon

import android.app.Application
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.replayer.app.catalog.MediaType
import com.replayer.app.nebula.ResolveError
import com.replayer.app.nebula.ResolveException
import com.replayer.app.player.AddonLink
import com.replayer.app.player.videoHttp
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Against the shared standard's fake addons, only when their address and their authority's certificate are given (`testservers/up.sh` there
 * prints both): `REPLAYER_TEST_ADDON=127.0.0.1:<port> REPLAYER_TEST_ADDON_CA=<file> ./gradlew :app:testDebugUnitTest --tests '*LiveAddonTest' --rerun`.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class LiveAddonTest {
    private val host = System.getenv("REPLAYER_TEST_ADDON")
    private val before = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val client = AddonClient("replayer-android/test")

    /** Here alone: the app trusts the device's authorities and no other. */
    @Before fun trust() {
        val ca = System.getenv("REPLAYER_TEST_ADDON_CA")
        assumeTrue("REPLAYER_TEST_ADDON and REPLAYER_TEST_ADDON_CA aren't set", host != null && ca != null)
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            File(ca!!).inputStream().use { setCertificateEntry("ca", CertificateFactory.getInstance("X.509").generateCertificate(it)) }
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory)
    }

    @After fun back() = HttpsURLConnection.setDefaultSSLSocketFactory(before)

    private fun addon(name: String) = Addon("00000000-0000-0000-0000-000000000001", "https://$host/$name", true, emptySet(), client.manifest("https://$host/$name"), 0)
    private fun files(id: String) = filesOf(client.files(addon("good"), MediaType.MOVIE, id).body, "id", null, null)!!

    /** What a player would get of [file]: its status and first bytes. */
    private fun opens(file: AddonFile): AddonLink = AddonLink(file.headers, from = host.substringBefore(":")).also { link ->
        val source = videoHttp()(link).createDataSource()
        try { source.open(DataSpec.Builder().setUri(Uri.parse(file.url)).setLength(16).build()) } finally { source.close() }
    }

    @Test fun `the good one is read, and its lists have titles`() {
        val good = addon("good")
        assertTrue(good.manifest.givesTitles && good.manifest.givesFiles)
        for (list in good.manifest.lists.filter { it.shows }) assertTrue(list.id, pageOf(client.list(good, list).body, list.type)!!.titles.isNotEmpty())
    }

    @Test fun `those that can't be added say why`() {
        for ((name, why) in listOf(
            "broken" to Refusal.MANIFEST, "not-a-manifest" to Refusal.MANIFEST, "configure" to Refusal.CONFIGURE, "nothing" to Refusal.NOTHING,
            "error" to Refusal.UNREACHABLE, "elsewhere" to Refusal.UNREACHABLE,
        )) assertEquals(name, why, assertThrows(AddonRefused::class.java) { client.manifest("https://$host/refused/$name") }.why)
    }

    /** F163: it never stops sending, a byte at a time. */
    @Test fun `an answer that takes too long is given up`() {
        val began = System.nanoTime()
        assertThrows(ResolveException::class.java) { client.files(addon("faulty"), MediaType.MOVIE, "tmdb:10378") }
        assertTrue((System.nanoTime() - began) / 1_000_000 in 14_000..20_000)
    }

    @Test fun `files open with their headers, which no other host is sent`() {
        val all = files("tmdb:10331")
        assertTrue(all.any { it.headers.isNotEmpty() })
        for (f in all.filter { it.headers.isNotEmpty() }) opens(f)
    }

    @Test fun `a link that ends in http isn't opened`() {
        val link = AddonLink(from = host.substringBefore(":"))
        val source = videoHttp()(link).createDataSource()
        assertThrows(java.io.IOException::class.java) { source.open(DataSpec(Uri.parse("https://$host/to-http/"))) }
        source.close()
        assertEquals(ResolveError.INSECURE, link.failure?.error)
    }
}
