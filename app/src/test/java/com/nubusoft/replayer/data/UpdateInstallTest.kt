// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** From finding a new version to giving it to Android's installer, from a Forgejo of the test's own. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class UpdateInstallTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val name = "replayer-2.0.0.apk"
    private val apk = ByteArray(300_000) { (it * 31).toByte() }
    private val forgejo = FakeReleases("replayer-android", "v2.0.0")
    private val downloaded = File(context.cacheDir, name)
    private val updates by lazy { app("1.0.0") }
    private var progress = 0f

    private fun app(installed: String) = AppUpdates(context, prefs, scope, forgejo.releases, installed, on = true)

    @Before fun start() {
        forgejo.files += name to apk
        forgejo.start(5_000, true)
    }

    @After fun end() {
        scope.cancel()
        forgejo.stop()
    }

    private fun downloads() = forgejo.asked.count { it == name }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "never: $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun <T> done(job: Deferred<T>): T {
        until("it ends") { job.isCompleted }
        return job.getCompleted()
    }

    private fun found() = done(scope.async { updates.check() })!!

    private fun install(release: AppRelease) = scope.async { runCatching { updates.install(release) { progress = it } }.exceptionOrNull() }

    /** With Android, which answers no: [UpdateDeclined], as when its question is lost. */
    private fun refused(release: AppRelease) {
        progress = 0f
        val job = install(release)
        until("it is with Android") { shadowOf(context).registeredReceivers.any { it.intentFilter.hasAction(INSTALL_STATUS) } }
        assertEquals(1f, progress)
        val session = context.packageManager.packageInstaller.mySessions.single().sessionId
        context.sendBroadcast(Intent(INSTALL_STATUS).setPackage(context.packageName).putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED))
        assertTrue(done(job) is UpdateDeclined)
        assertTrue("nothing left with Android", context.packageManager.packageInstaller.mySessions.isEmpty())
    }

    /** B816 */
    @Test fun `what was downloaded and checked isn't downloaded again, unless it changed`() {
        val release = found()
        refused(release)
        refused(release)
        refused(found())
        assertEquals("used again, also once looked for again", 1, downloads())
        downloaded.writeBytes(apk.copyOf().also { it[5]++ })
        refused(release)
        assertEquals("the same size, not the same bytes", 2, downloads())
        downloaded.writeBytes(apk.copyOf(1000))
        refused(release)
        assertEquals("cut short", 3, downloads())
    }

    @Test fun `a download that isn't what the release says isn't kept`() {
        val release = found()
        forgejo.files[name] = apk.copyOf().also { it[5]++ }
        assertTrue(done(install(release)) is DownloadDamaged)
        assertTrue(!downloaded.exists() && context.packageManager.packageInstaller.mySessions.isEmpty())
    }

    @Test fun `it goes once its version is installed or a newer one is found`() {
        refused(found())
        updates.onAppShown()
        until("it is offered") { updates.offered.value != null }
        assertTrue("still to install", downloaded.exists())
        prefs.updateCheck = false
        app("2.0.0").onAppShown()
        until("installed") { !downloaded.exists() }

        refused(found())
        val newer = FakeReleases("replayer-android", "v2.1.0")
        newer.files += "replayer-2.1.0.apk" to ByteArray(7)
        newer.start(5_000, true)
        try {
            assertEquals("2.1.0", done(scope.async { AppUpdates(context, prefs, scope, newer.releases, "1.0.0", on = true).check() })?.version)
            assertTrue("a newer one is found", !downloaded.exists())
        } finally {
            newer.stop()
        }
    }

    @Test fun `each time the app comes to the front it is looked for, not only when it starts`() {
        forgejo.answer = { null }
        updates.onAppShown()
        until("asked") { forgejo.asked.size >= 2 }
        until("answered") { prefs.updateFound == null }
        assertNull(updates.offered.value)
        forgejo.answer = { forgejo.json().toString() }
        updates.onAppShown()
        until("it is offered") { updates.offered.value?.version == "2.0.0" }
    }
}
