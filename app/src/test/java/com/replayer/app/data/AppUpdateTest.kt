// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class AppUpdateTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
    private val forgejo = FakeForgejo("replayer-android", "v1.2.0")
    private val updates by lazy { AppUpdates(context, prefs, CoroutineScope(Dispatchers.Unconfined), forgejo.releases) }
    private val apk = "replayer-1.2.0.apk"

    @Before fun start() {
        forgejo.files += mapOf(apk to ByteArray(5), "replayer-1.2.0-source.tar.gz" to ByteArray(6))
        forgejo.start(5_000, true)
    }

    @After fun end() = forgejo.stop()

    private fun read() = forgejo.releases.latest()?.let(AppRelease::of)

    @Test fun aReleaseIsReadAndStored() {
        val r = read()!!
        assertEquals(AppRelease("1.2.0", "Novedades\n• Una", "${forgejo.repo}/releases/download/v1.2.0/$apk", 5, FakeForgejo.sha256(ByteArray(5))), r)
        assertEquals(r, AppRelease.stored(JSONObject(r.toJson().toString()), forgejo.releases))
        assertNull("one found where the releases were before", AppRelease.stored(r.toJson().put("url", "https://github.com/Hammr7/replayer-android/releases/download/v1.2.0/$apk"), forgejo.releases))
    }

    @Test fun anythingUnexpectedIsNoUpdate() {
        for ((i, bad) in listOf<JSONObject.() -> Unit>(
            { put("tag_name", "nightly") }, { put("tag_name", "1.2.0") }, forgejo.asset(apk) { put("name", "other.apk") }, forgejo.asset(apk) { put("size", 0) },
            forgejo.asset(apk) { put("size", Releases.MAX_APK_BYTES + 1) }, forgejo.asset(apk) { put("browser_download_url", "https://example.com/$apk") },
            { put("prerelease", true) }, { put("draft", true) }, { remove("assets") },
        ).withIndex()) {
            forgejo.release = bad
            assertNull("$i", read())
        }
    }

    @Test fun withoutItsChecksumItIsRefused() {
        for (none in listOf(null, { "" }, { "${"a".repeat(64)}  replayer-1.2.0-source.tar.gz\n" }, { "xyz  $apk\n" })) {
            forgejo.sums = none
            assertThrows(IOException::class.java) { read() }
        }
    }

    @Test fun checksumsAreReadAsSha256sumWritesThem() {
        val (a, b) = "a".repeat(64) to "b".repeat(64)
        assertEquals(a, Releases.sha256Of(apk, "$b  x-$apk\n$b  $apk.asc\n$a  $apk\n"))
        assertEquals("binary mode, and Windows' line ends", a, Releases.sha256Of(apk, "$a *$apk\r\n$b *other\r\n"))
        for (bad in listOf("$a $apk", "$a  ./$apk", "${a.uppercase()}  $apk", "${a}a  $apk", "$a  $apk\n$b  $apk", "SHA256 ($apk) = $a", "")) assertNull(bad, Releases.sha256Of(apk, bad))
    }

    @Test fun whatIsFoundStaysFoundWhileThereIsNoAnswer() = runBlocking {
        val newer = if (AppRelease("1.2.0", "", "", 1, "").newerThan(com.replayer.app.BuildConfig.VERSION_NAME)) "1.2.0" else null
        assertEquals(newer, updates.check()?.version)
        val found = prefs.updateFound
        forgejo.answer = { null }
        assertThrows("a repository that isn't public", IOException::class.java) { runBlocking { updates.check() } }
        assertEquals(found, prefs.updateFound)
    }

    @Test fun versionsAreComparedAsNumbers() {
        val r = AppRelease("0.4.0", "", "", 1, "")
        for (older in listOf("0.3.9", "0.3.10")) assertTrue(r.newerThan(older))
        for (same in listOf("0.4.0", "0.10.0", "1.0.0")) assertFalse(r.newerThan(same))
    }
}
