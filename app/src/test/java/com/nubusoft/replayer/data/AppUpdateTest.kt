// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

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
    private val forgejo = FakeReleases("replayer-android", "v1.2.0")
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
        assertEquals(AppRelease("1.2.0", "**Novedades**\r\n- Una\r\n\r\n**Instalación**\r\nDescarga", "${forgejo.repo}/releases/download/v1.2.0/$apk", 5, FakeReleases.sha256(ByteArray(5))), r)
        assertEquals(r, AppRelease.stored(JSONObject(r.toJson().toString()), forgejo.releases))
        assertNull("one found where the releases were before", AppRelease.stored(r.toJson().put("url", "https://git.example.org/nubusoft/replayer-android/releases/download/v1.2.0/$apk"), forgejo.releases))
    }

    /** B816 */
    @Test fun theNotesAreShownInTheAppsLanguage() {
        val es = "**Novedades**\n- Una\n\n**Instalación**\nDescarga"
        val en = "**News**\n- One\n\n**Installation**\nDownload"
        val (una, one) = "Novedades\n• Una" to "News\n• One"
        val both = "<!-- es -->\n$es\n\n<!-- en -->\n$en\n"
        for ((what, notes, said) in listOf(
            Triple("both", both, una to one), Triple("the other order", "<!-- en -->\n$en\n<!-- es -->\n$es", una to one),
            Triple("trailing spaces", both.replace("-->", "--> \t "), una to one), Triple("CRLF", both.replace("\n", "\r\n"), una to one),
            Triple("only Spanish", "<!-- es -->\n$es", una to una), Triple("only English", "<!-- en -->\n$en", one to one),
            Triple("none", es, una to una), Triple("none, in English", en, one to one), Triple("nothing", "", "" to ""),
            Triple("not a line of its own", "A <!-- en --> b", "A <!-- en --> b" to "A <!-- en --> b"),
        )) assertEquals(what, said, AppRelease.plainNotes(notes, "es") to AppRelease.plainNotes(notes, "en"))
    }

    @Test fun anythingUnexpectedIsNoUpdate() {
        for ((i, bad) in listOf<JSONObject.() -> Unit>(
            { put("tag_name", "nightly") }, { put("tag_name", "1.2.0") }, forgejo.asset(apk) { put("name", "other.apk") }, forgejo.asset(apk) { put("size", 0) },
            forgejo.asset(apk) { put("size", Releases.MAX_APK_BYTES + 1) },
            { put("prerelease", true) }, { put("draft", true) }, { remove("assets") },
        ).withIndex()) {
            forgejo.release = bad
            assertNull("$i", read())
        }
    }

    @Test fun itComesFromTheReleasesOwnAddressWhateverTheServerSays() {
        forgejo.release = forgejo.asset(apk) { put("browser_download_url", "https://example.com/$apk") }
        assertEquals("${forgejo.repo}/releases/download/v1.2.0/$apk", read()?.url)
    }

    @Test fun aGitHubIsReadTheSame() {
        val github = FakeReleases("replayer-android", "v1.2.0", github = true)
        github.files += mapOf(apk to ByteArray(5))
        github.start(5_000, true)
        try {
            val r = AppRelease.of(github.releases.latest()!!)!!
            assertEquals(FakeReleases.sha256(ByteArray(5)) to 5L, r.sha256 to r.size)
            val got = java.io.ByteArrayOutputStream()
            downloadExactly(r.url, r.size, r.sha256, got) {}
            assertEquals(5, got.size())
            github.sums = null
            assertThrows(NoSums::class.java) { AppRelease.of(github.releases.latest()!!) }
        } finally {
            github.stop()
        }
    }

    /** What GitHub answers besides a good release: whoever isn't signed in may ask it 60 times an hour. */
    @Test fun whatElseAGitHubAnswersIsNoUpdateOrAnError() {
        val github = FakeReleases("replayer-android", "v1.2.0", github = true)
        github.files += mapOf(apk to ByteArray(5))
        github.start(5_000, true)
        try {
            for (change in listOf<JSONObject.() -> Unit>({ put("draft", true) }, { put("prerelease", true) }, { put("tag_name", "nightly") })) {
                github.release = change
                assertNull(github.releases.latest())
            }
            github.answer = { null }
            assertNull("a repository with no release", github.releases.latest())
            github.public = false
            assertThrows("one that isn't there", BadAnswer::class.java) { github.releases.latest() }
            github.fails = fi.iki.elonen.NanoHTTPD.Response.Status.FORBIDDEN
            assertThrows("asked too often", BadAnswer::class.java) { github.releases.latest() }
        } finally {
            github.stop()
        }
    }

    /** B810 */
    @Test fun aRepositorysAddressIsHttpsWithAnOwnerAndAName() {
        for ((typed, address) in listOf(
            "https://git.example.org/me/replayer" to "https://git.example.org/me/replayer", " https://GitHub.com/Me/Replayer.android/ " to "https://github.com/Me/Replayer.android",
            "https://git.example.org:3000/me/re_play-er" to "https://git.example.org:3000/me/re_play-er", "HTTPS://192.0.2.1/me/replayer" to "https://192.0.2.1/me/replayer",
            "https://git.example.org/me/replayer.git" to "https://git.example.org/me/replayer", "\thttps://git.example.org/me/replayer.git/ \n" to "https://git.example.org/me/replayer",
            "https://nas:3000/me/replayer" to "https://nas:3000/me/replayer", "https://[2001:DB8::1]:3000/me/replayer" to "https://[2001:db8::1]:3000/me/replayer",
        )) assertEquals(address, Releases.address(typed))
        for (bad in listOf(
            "", "git.example.org/me/replayer", "http://git.example.org/me/replayer", "https://git.example.org/me", "https://git.example.org/me/replayer/releases", "https://git.example.org//replayer",
            "https://me@git.example.org/me/replayer", "https://me:word@git.example.org/me/replayer", "https://git.example.org/me/replayer?a=b", "https://git.example.org/me/replayer#a",
            "https://git.example.org/../replayer", "https://git.example.org/me/..", "https://git.example.org/me/re%2Fplayer", "https://git.example.org:/me/replayer", "https://git.example.org:70000/me/replayer",
            "https://git.example.org\\@example.com/me/replayer", "https://git.example.org/me/replayer\r\nX: y", "https://git.example.org/me/re player", "https:///me/replayer",
            "https://git.example.org/me/replayer//", "https://git.example.org/me/.git", "https://git.example.org/replayer.git", "https://git..example.org/me/replayer", "https://-git.example.org/me/replayer",
            "https://192.0.2.999/me/replayer", "https://[2001:db8::1/me/replayer", "https://[1:2]/me/replayer", "https://git.example.org:0/me/replayer", "ssh://git.example.org/me/replayer",
        )) assertNull(bad, Releases.address(bad))
    }

    @Test fun onlyGitHubHasItsApiElsewhere() {
        assertEquals("https://api.github.com/repos/me/replayer", Releases.apiOf("https://github.com/me/replayer"))
        for (host in listOf("git.example.org:3000", "notgithub.com", "github.com.example.org")) assertEquals("https://$host/api/v1/repos/me/replayer", Releases.apiOf("https://$host/me/replayer"))
    }

    /** The standard's "Not in the standard": where the app's own releases are. */
    @Test fun theOfficialRepositoryIsNubusoftsOnGitHub() {
        assertEquals("https://github.com/nubusoft/replayer-android", REPLAYER_REPO)
        assertEquals("https://api.github.com/repos/nubusoft/replayer-android", Releases.apiOf(REPLAYER_REPO))
        assertEquals(REPLAYER_REPO, Releases.address(REPLAYER_REPO))
        assertEquals("$REPLAYER_REPO/releases/download/v1.1.0/SHA256SUMS", Releases(REPLAYER_REPO).file("v1.1.0", "SHA256SUMS"))
        val asked = AppUpdates::class.java.getDeclaredField("official").apply { isAccessible = true }.get(AppUpdates(context, prefs, CoroutineScope(Dispatchers.Unconfined))) as Releases
        assertEquals("what is asked unless told otherwise", "$REPLAYER_REPO/releases/download/t/n", asked.file("t", "n"))
    }

    @Test fun anotherRepositoryIsAskedInsteadAndTheOldOnesAnswerIsForgotten() {
        runBlocking { updates.check() }
        assertEquals(true, prefs.updateFound != null)
        val other = FakeReleases("fork", "v9.9.9")
        other.files += mapOf("replayer-9.9.9.apk" to ByteArray(7))
        other.start(5_000, true)
        try {
            prefs.updateDeclined = "9.9.9"
            updates.lookIn(other.repo)
            assertEquals(listOf(null, null, null), listOf(prefs.updateFound, prefs.updateDeclined, updates.offered.value))
            assertEquals("${other.repo}/releases/download/v9.9.9/replayer-9.9.9.apk", runBlocking { updates.check() }?.url)
            other.sums = null
            assertThrows(NoSums::class.java) { runBlocking { updates.check() } }
        } finally {
            other.stop()
        }
        updates.lookIn(null)
        assertNull(prefs.updateFound)
        assertNull(prefs.updateSource)
    }

    @Test fun withoutItsChecksumItIsRefused() {
        for (none in listOf(null, { "" }, { "${"a".repeat(64)}  replayer-1.2.0-source.tar.gz\n" }, { "xyz  $apk\n" })) {
            forgejo.sums = none
            assertThrows(NoSums::class.java) { read() }
        }
    }

    @Test fun checksumsAreReadAsSha256sumWritesThem() {
        val (a, b) = "a".repeat(64) to "b".repeat(64)
        assertEquals(a, Releases.sha256Of(apk, "$b  x-$apk\n$b  $apk.asc\n$a  $apk\n"))
        assertEquals("binary mode, and Windows' line ends", a, Releases.sha256Of(apk, "$a *$apk\r\n$b *other\r\n"))
        for (bad in listOf("$a $apk", "$a  ./$apk", "${a.uppercase()}  $apk", "${a}a  $apk", "$a  $apk\n$b  $apk", "SHA256 ($apk) = $a", "")) assertNull(bad, Releases.sha256Of(apk, bad))
    }

    @Test fun whatIsFoundStaysFoundWhileThereIsNoAnswer() = runBlocking {
        val newer = if (AppRelease("1.2.0", "", "", 1, "").newerThan(com.nubusoft.replayer.BuildConfig.VERSION_NAME)) "1.2.0" else null
        assertEquals(newer, updates.check()?.version)
        val found = prefs.updateFound
        forgejo.public = false
        assertThrows("a repository that isn't public", IOException::class.java) { runBlocking { updates.check() } }
        assertEquals(found, prefs.updateFound)
    }

    @Test fun aRepositoryWithNoReleaseHasNothingNewer() = runBlocking {
        updates.check()
        forgejo.answer = { null }
        assertNull(updates.check())
        assertNull("what it had was withdrawn", prefs.updateFound)
        assertNull(updates.offered.value)
    }

    @Test fun aServerThatFailsIsNotTheLatestVersion() {
        val status = fi.iki.elonen.NanoHTTPD.Response.Status.INTERNAL_ERROR
        for ((what, bad) in mapOf<String, () -> Unit>("5xx" to { forgejo.fails = status }, "not JSON" to { forgejo.fails = null; forgejo.answer = { "<html>" } }, "not there" to { forgejo.public = false })) {
            bad()
            assertThrows(what, IOException::class.java) { runBlocking { updates.check() } }
        }
    }

    @Test fun versionsAreComparedAsNumbers() {
        val r = AppRelease("0.4.0", "", "", 1, "")
        for (older in listOf("0.3.9", "0.3.10")) assertTrue(r.newerThan(older))
        for (same in listOf("0.4.0", "0.10.0", "1.0.0")) assertFalse(r.newerThan(same))
    }
}
