// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.trvl

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.replayer.app.data.AppRelease
import com.replayer.app.data.INSTALL_STATUS
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Date
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** F150's download and installation, from a GitHub of the test's own, over TLS. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@Suppress("DEPRECATION")
class LastTrvlTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val apk = ByteArray(300_000) { (it * 31).toByte() }
    private val trvl = FakeTrvl(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val trusting = HttpsURLConnection.getDefaultSSLSocketFactory()
    private var served = apk
    private var answer: () -> String = { release().toString() }
    private var progress = 0f

    private val github = object : NanoHTTPD("localhost", 0) {
        override fun serve(session: IHTTPSession): Response = when (session.uri) {
            "/repos/${AppRelease.REPO}/releases/latest" -> answer().let { if (it.isEmpty()) newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "no") else newFixedLengthResponse(it) }
            "/${AppRelease.REPO}/releases/download/v1.2.0/trvl-0.8.0.apk" -> newFixedLengthResponse(Response.Status.OK, "application/octet-stream", served.inputStream(), served.size.toLong())
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "no")
        }
    }
    private val here get() = "https://localhost:${github.listeningPort}"
    private val last by lazy { LastTrvl(context, here, here) }
    private val downloaded get() = File(context.cacheDir, "trvl.apk")
    private val sessions get() = context.packageManager.packageInstaller.mySessions

    /** As a release of Replayer is: its own APK first. */
    private fun release(name: String = "trvl-0.8.0.apk", size: Int = apk.size, digest: String = "sha256:" + sha256(apk), url: String = "$here/${AppRelease.REPO}/releases/download/v1.2.0/trvl-0.8.0.apk") =
        JSONObject().put("tag_name", "v1.2.0").put("assets", JSONArray(listOf(asset("replayer-1.2.0.apk", 5, "sha256:" + "a".repeat(64), "$here/x"), asset("trvl-0.8.0-source.tar.gz", 5, "", "$here/y"), asset(name, size, digest, url))))

    private fun asset(name: String, size: Int, digest: String, url: String) = JSONObject().put("name", name).put("size", size).put("digest", digest).put("browser_download_url", url)
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Before fun start() {
        secure()
        github.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        trvl.install(provides = false)
        said()
    }

    @After fun end() {
        scope.cancel()
        github.stop()
        HttpsURLConnection.setDefaultSSLSocketFactory(trusting)
    }

    /** What Android reads in the file that was downloaded. */
    private fun said(name: String = trvl.name, certificate: String? = FakeTrvl.OURS, version: Int = 24) = shadowOf(context.packageManager)
        .setPackageArchiveInfo(downloaded.path, PackageInfo().apply { packageName = name; versionCode = version; signatures = certificate?.let { arrayOf(Signature(it)) } })

    private fun secure() {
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
        github.makeSecure(tls.serverSocketFactory, null)
        HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
    }

    private fun install() = scope.async { last.install { progress = it } }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "never: $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun why(job: Deferred<Unit> = install()): Why? {
        until("it ends") { job.isCompleted }
        assertFalse("nothing is left of it", downloaded.exists() || sessions.isNotEmpty())
        return job.getCompletionExceptionOrNull()?.let { (it as HandoverRefused).why }
    }

    private fun handed() = install().also { until("it is with Android") { shadowOf(context).registeredReceivers.any { r -> r.intentFilter.hasAction(INSTALL_STATUS) } } }

    private fun android(status: Int, change: Intent.() -> Unit = {}) {
        context.sendBroadcast(Intent(INSTALL_STATUS).setPackage(context.packageName).putExtra(PackageInstaller.EXTRA_SESSION_ID, sessions.single().sessionId).putExtra(PackageInstaller.EXTRA_STATUS, status).apply(change))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun `trvl's APK of Replayer's release goes over the one installed once the person accepts`() {
        val job = handed()
        assertEquals(1f, progress)
        assertEquals(trvl.name, sessions.single().appPackageName)
        assertNull(shadowOf(context).nextStartedActivity)
        val question = Intent("android.content.pm.action.CONFIRM_INSTALL")
        android(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, question) }
        assertEquals("Android's own question", question.action, shadowOf(context).nextStartedActivity?.action)
        assertFalse(job.isCompleted)
        android(PackageInstaller.STATUS_SUCCESS)
        assertNull(why(job))
    }

    @Test fun `what Android answers has its words`() {
        for ((status, said) in listOf(
            PackageInstaller.STATUS_FAILURE_ABORTED to Why.DECLINED, PackageInstaller.STATUS_FAILURE_BLOCKED to Why.DECLINED,
            PackageInstaller.STATUS_FAILURE_CONFLICT to Why.DECLINED, PackageInstaller.STATUS_FAILURE_STORAGE to Why.SPACE,
        )) {
            val job = handed()
            android(status)
            assertEquals("$status", said, why(job))
        }
    }

    @Test fun `what isn't a newer trvl with Replayer's certificate never reaches Android`() {
        val bad = listOf<() -> Unit>(
            { said(certificate = FakeTrvl.THEIRS) }, { said(certificate = null) }, { said(name = "com.example.other") }, { said(name = "com.trvl.app") },
            { said(version = FakeTrvl.INSTALLED) }, { said(version = FakeTrvl.INSTALLED - 1) },
        )
        for ((i, b) in bad.withIndex()) {
            b()
            assertEquals("$i", Why.DOWNLOAD, why())
        }
        said()
        trvl.uninstall()
        assertEquals("gone meanwhile", Why.DOWNLOAD, why())
    }

    @Test fun `a damaged download or a release without trvl is a failed download`() {
        for (b in listOf(apk.copyOf().also { it[5]++ }, apk.copyOf(1000), apk + 1)) {
            served = b
            assertEquals(Why.DOWNLOAD, why())
        }
        served = apk
        val bad: List<() -> String> = listOf(
            { "" }, { "not json" }, { "{}" }, { release(name = "trvl-old.apk").toString() }, { release(name = "trvl-0.9.0.apk").toString() }, { release(digest = "").toString() }, { release(size = 0).toString() },
            { release(size = 300 shl 20).toString() }, { release().put("draft", true).toString() }, { release().put("prerelease", true).toString() }, { release().put("tag_name", "v1.3.0").toString() },
            { release(url = "https://example.org/trvl-0.8.0.apk").toString() },
        )
        for ((i, b) in bad.withIndex()) {
            answer = b
            assertEquals("$i", Why.DOWNLOAD, why())
        }
        answer = { release().toString() }
        github.stop()
        assertEquals("no network", Why.DOWNLOAD, why())
    }

    @Test fun `cancelling leaves nothing behind`() {
        val job = handed()
        job.cancel()
        until("it is gone") { sessions.isEmpty() && !downloaded.exists() }
        assertTrue(shadowOf(context).registeredReceivers.none { it.intentFilter.hasAction(INSTALL_STATUS) })
    }
}
