// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.trvl

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.Signature
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.replayer.app.data.FakeReleases
import com.replayer.app.data.INSTALL_STATUS
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** F150's download and installation, from a Forgejo of the test's own. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@Suppress("DEPRECATION")
class LastTrvlTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val apk = ByteArray(300_000) { (it * 31).toByte() }
    private val trvl = FakeTrvl(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var progress = 0f

    private val forgejo = FakeReleases("trvl-android", "v0.8.0")
    private val last by lazy { LastTrvl(context, forgejo.releases) }
    private val downloaded get() = File(context.cacheDir, "trvl.apk")
    private val sessions get() = context.packageManager.packageInstaller.mySessions

    @Before fun start() {
        forgejo.files += mapOf("trvl-0.8.0-source.tar.gz" to ByteArray(6), "trvl-0.8.0.apk" to apk)
        forgejo.start(5_000, true)
        trvl.install(provides = false)
        said()
    }

    @After fun end() {
        scope.cancel()
        forgejo.stop()
    }

    /** What Android reads in the file that was downloaded. */
    private fun said(name: String = trvl.name, certificate: String? = FakeTrvl.OURS, version: Int = 24) = shadowOf(context.packageManager)
        .setPackageArchiveInfo(downloaded.path, PackageInfo().apply { packageName = name; versionCode = version; signatures = certificate?.let { arrayOf(Signature(it)) } })

    private fun install() = scope.async { last.install { progress = it } }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "never: $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun why(job: Deferred<Unit> = install(), keeps: Boolean = false): Why? {
        until("it ends") { job.isCompleted }
        assertEquals("what is left of it", keeps to 0, downloaded.exists() to sessions.size)
        return job.getCompletionExceptionOrNull()?.let { (it as HandoverRefused).why }
    }

    private fun handed() = install().also { until("it is with Android") { shadowOf(context).registeredReceivers.any { r -> r.intentFilter.hasAction(INSTALL_STATUS) } } }

    private fun android(status: Int, change: Intent.() -> Unit = {}) {
        context.sendBroadcast(Intent(INSTALL_STATUS).setPackage(context.packageName).putExtra(PackageInstaller.EXTRA_SESSION_ID, sessions.single().sessionId).putExtra(PackageInstaller.EXTRA_STATUS, status).apply(change))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun `trvl's APK of its latest release goes over the one installed once the person accepts`() {
        val job = handed()
        assertEquals(1f, progress)
        assertEquals(trvl.name, sessions.single().appPackageName)
        assertNull(shadowOf(context).nextStartedActivity)
        val question = Intent("android.content.pm.action.CONFIRM_INSTALL")
        android(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, question) }
        val asked = shadowOf(context).nextStartedActivity
        assertEquals("Android's own question, and not an earlier one", question.action to (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK), asked?.action to asked?.flags)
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
            assertEquals("$status", said, why(job, keeps = true))
        }
    }

    @Test fun `what was downloaded and checked isn't downloaded again, unless it changed`() {
        fun downloads() = forgejo.asked.count { it == "trvl-0.8.0.apk" }
        fun refused() {
            val job = handed()
            android(PackageInstaller.STATUS_FAILURE_ABORTED)
            assertEquals(Why.DECLINED, why(job, keeps = true))
        }
        refused()
        progress = 0f
        refused()
        assertEquals("as whole as before", 1 to 1f, downloads() to progress)
        forgejo.answer = { null }
        assertEquals("no network leaves it", Why.DOWNLOAD, why(keeps = true))
        forgejo.answer = { forgejo.json().toString() }
        refused()
        assertEquals(1, downloads())
        downloaded.writeBytes(apk.copyOf().also { it[5]++ })
        refused()
        assertEquals("not what the release says any more", 2, downloads())
        said(version = FakeTrvl.INSTALLED)
        assertEquals("looked at again all the same", Why.NOT_LAST to 2, why() to downloads())
        said()
        val job = handed()
        android(PackageInstaller.STATUS_SUCCESS)
        assertNull(why(job))
    }

    @Test fun `what isn't a newer trvl with Replayer's certificate never reaches Android`() {
        val bad = listOf<() -> Unit>(
            { said(certificate = FakeTrvl.THEIRS) }, { said(certificate = null) }, { said(name = "com.example.other") }, { said(name = "com.trvl.app") },
            { said(version = FakeTrvl.INSTALLED) }, { said(version = FakeTrvl.INSTALLED - 1) },
        )
        for ((i, b) in bad.withIndex()) {
            b()
            assertEquals("$i", Why.NOT_LAST, why())
        }
        said()
        trvl.uninstall()
        assertEquals("gone meanwhile", Why.NOT_LAST, why())
    }

    @Test fun `a download that isn't what the release says is damaged, and a release without trvl is a failed one`() {
        val sums = forgejo.sums!!()
        forgejo.sums = { sums }
        for (b in listOf(apk.copyOf().also { it[5]++ }, apk.copyOf(1000), apk + 1)) {
            forgejo.files["trvl-0.8.0.apk"] = b
            forgejo.release = forgejo.asset("trvl-0.8.0.apk") { put("size", apk.size) }
            assertEquals("${b.size}", Why.DAMAGED, why())
        }
        forgejo.files["trvl-0.8.0.apk"] = apk
        fun trvl(change: JSONObject.() -> Unit) = forgejo.asset("trvl-0.8.0.apk", change)
        val bad = listOf<JSONObject.() -> Unit>(
            { remove("assets") }, trvl { put("name", "trvl-old.apk") }, trvl { put("name", "trvl-0.9.0.apk") }, trvl { put("size", 0) }, trvl { put("size", 300 shl 20) },
            { put("draft", true) }, { put("prerelease", true) }, { put("tag_name", "v0.9.0") }, { put("tag_name", "../v0.8.0") },
        )
        for ((i, b) in bad.withIndex()) {
            forgejo.release = b
            assertEquals("$i", Why.DOWNLOAD, why())
        }
        forgejo.release = {}
        for (none in listOf(null, { "" }, { sums.lines().filterNot { it.endsWith(" trvl-0.8.0.apk") }.joinToString("\n") })) {
            forgejo.sums = none
            assertEquals("no checksum for it", Why.DOWNLOAD, why())
        }
        forgejo.sums = { sums }
        for (a in listOf(null, "not json", "{}")) {
            forgejo.answer = { a }
            assertEquals("$a", Why.DOWNLOAD, why())
        }
        forgejo.answer = { forgejo.json().toString() }
        forgejo.stop()
        assertEquals("no network", Why.DOWNLOAD, why())
    }

    @Test fun `asked from a page, Android's question goes over it`() {
        val page = Robolectric.buildActivity(Activity::class.java).setup().get()
        scope.async { LastTrvl(page, forgejo.releases).install {} }
        until("it is with Android") { shadowOf(context).registeredReceivers.any { r -> r.intentFilter.hasAction(INSTALL_STATUS) } }
        android(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, Intent("android.content.pm.action.CONFIRM_INSTALL")) }
        assertEquals(0, shadowOf(page).nextStartedActivity.flags)
    }

    @Test fun `cancelling leaves nothing with Android`() {
        val job = handed()
        job.cancel()
        until("it is gone") { sessions.isEmpty() }
        assertTrue(shadowOf(context).registeredReceivers.none { it.intentFilter.hasAction(INSTALL_STATUS) })
    }
}
