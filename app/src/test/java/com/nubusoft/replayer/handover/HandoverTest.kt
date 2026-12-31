// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.handover

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.catalog.TrackCombo
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.ProviderField
import com.nubusoft.replayer.data.ResumePoint
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.TestKeyStore
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.player.Opening
import com.nubusoft.replayer.themes.ThemeFile
import com.nubusoft.replayer.handover.FakePrevious.Companion.full
import com.nubusoft.replayer.ui.InterfaceMode
import com.nubusoft.replayer.ui.importedThemes
import org.json.JSONArray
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
import org.robolectric.shadows.ShadowLog
import java.io.File

/** F144 to F149 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class HandoverTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val handover = Handover(context)
    private val previous = FakePrevious(context)

    private fun stored(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun prefs() = UserPrefs(stored("settings"))
    private fun library() = Library(stored("library").getString("json", null)) {}
    private fun everything() = listOf("settings", "secrets", "library", "links", "handover").associateWith { stored(it).all } + ("files" to context.filesDir.walk().filter { it.isFile }.associate { it.path to it.readText() })
    private fun refused() = assertThrows(HandoverRefused::class.java) { handover.read() }.why
    private fun card(id: Long, type: MediaType) = TitleCard(titleId = 0, tmdbId = id, type = type, title = "t", year = null, posterPath = null, backdropPath = null, rating = null, best = Quality.ofRank(0), hasHdr = false)

    /** Taken, and the app started again. */
    private fun take(handed: Handed = handover.read()) = handed.also {
        handover.stage(it)
        handover.apply()
        Playback.secrets = Secrets(stored("secrets"))
    }

    @Before fun start() {
        TestKeyStore.install()
        Playback.secrets = Secrets(stored("secrets"))
    }

    @After fun end() { importedThemes.value = emptyList() }

    /** Replayer with what isn't the person's data: settings, a theme and what was downloaded. */
    private fun filled() {
        prefs().volumeBoost = 125
        File(context.filesDir, "themes").mkdirs()
        File(context.filesDir, "themes/imported-own.tokens.json").writeText("own")
        listOf("nebula.sqlite", "nebula.sqlite-wal", "network.sqlite").forEach { File(context.filesDir, it).writeText("old") }
    }

    @Test fun `the previous Replayer's data is here after the start, as it was`() {
        previous.full().install()
        filled()
        val handed = take()
        assertEquals(emptySet<Part>() to emptySet<Part>(), handed.missing to handover.result())
        assertTrue(handover.holds())
        assertEquals("list, watched marks and resume points", Triple(1, 2, 2), library().counts())
        prefs().run {
            assertEquals(listOf(InterfaceMode.TV, Opening.of("cinema"), false, 150, Quality.FHD, true, 130, false), listOf(interfaceMode, opening, updateCheck, volumeBoost, maxQuality, catalogNotice, subtitleStyle.size, networkTitles))
            assertEquals(TrackCombo.defaults("en"), trackCombos)
            assertEquals("0123456789abcdef", catalogBoot?.fingerprint)
            assertEquals(listOf(FakePrevious.NAS), networkFavourites.map { it.server })
            assertFalse("where that app looked for its versions", "update_source" in stored("settings").all)
            assertNull("that app's own versions", updateFound ?: updateDeclined ?: updateReopen)
            assertEquals("the catalog is due", 0L, catalogUpdated)
            assertTrue("nothing left to set up (F174)", setupDone)
        }
        Playback.secrets.run {
            assertEquals(listOf("ad-key-made-up", "tb-key-made-up", "tmdb-key-made-up"), listOf(key(Debrid.ALLDEBRID), key(Debrid.TORBOX), tmdbKey()))
            assertEquals(listOf("https://resolver.example.org/r", "resolver-secret"), ProviderField.entries.map(::provider))
            assertEquals("news.example.org" to "news-password", usenetAccounts.single().run { host to password })
            assertEquals("nas.example.org" to "nas-password", networkServers.single().run { host to password })
            assertEquals(listOf("https://origin.example.org", true, false, 30), listOf(originUrl, originEnabled, nebulaEnabled, usenetLimit))
            assertEquals("origin-key-made-up", decrypt(stored("secrets").getString("originKey", null)!!))
            assertEquals(Triple("https://addon.example.org/addon-key-made-up", true, setOf(com.nubusoft.replayer.addon.Part.TITLES)), addons.single().run { Triple(address, enabled, off) })
            assertFalse("a secret that Replayer doesn't know", stored("secrets").contains("oldKey"))
        }
        library().run {
            assertEquals(ResumePoint(600_000, 9_000_000), resumePoint("m:19995"))
            assertEquals(setOf(1 to 1), watchedEpisodes(card(1399, MediaType.SERIES)))
            assertEquals(2, watching().size)
            assertEquals("1" to false, tracksFor("nebula://1/2")?.run { audio to old })
            assertEquals("an older form", "1:2" to true, tracksFor("nebula://3/4")?.run { audio to old })
            assertEquals(true to 1.25f, seriesTracksFor(card(1399, MediaType.SERIES))?.run { subtitleOff to speed })
            assertEquals(true, softwareAudioFor(card(19995, MediaType.MOVIE), "nebula://1/2"))
        }
        assertEquals("only that app's theme", listOf(FakePrevious.THEME + ThemeFile.EXTENSION), File(context.filesDir, "themes").list()!!.toList())
        assertEquals("what was downloaded for the data before", emptyList<String>(), context.filesDir.list()!!.filter { "sqlite" in it || it.startsWith("handover") })
        handover.told()
        assertNull(handover.result())
    }

    /** F52: Origin comes whole or not at all. */
    @Test fun `an Origin without its key, its address or a good one is named, and the rest of its settings come`() {
        previous.full().install()
        val whole = previous.files.getValue("secrets.json")
        for (settings in listOf("""{"url": "http://origin.example.org", "enabled": true, "nebula": false}""", """{"nebula": false}""")) {
            previous.files["secrets.json"] = JSONObject(whole).put("catalogSettings", settings).toString()
            assertEquals(settings, setOf(Part.ORIGIN), handover.read().missing)
        }
        previous.files["secrets.json"] = JSONObject(whole).apply { remove("originKey") }.toString()
        assertEquals(setOf(Part.ORIGIN), take().missing)
        assertEquals("" to false, Playback.secrets.run { originUrl to nebulaEnabled })
    }

    @Test fun `without Origin nothing is missing`() {
        previous.full().install()
        previous.files["secrets.json"] = JSONObject(previous.files.getValue("secrets.json")).put("catalogSettings", """{"nebula": false}""").apply { remove("originKey") }.toString()
        assertEquals(emptySet<Part>(), take().missing)
        assertEquals("" to false, Playback.secrets.run { originUrl to nebulaEnabled })
    }

    /** F144, F178: what the other side answers to and looks at. */
    @Test fun `a development build asks a development build, by its provider's name`() {
        assertEquals("com.replayer.app.dev", handover.previous)
        previous.full().install()
        assertEquals("com.replayer.app.dev", context.packageManager.resolveContentProvider("com.replayer.app.dev.handover", 0)?.packageName)
        assertTrue(handover.provides())
    }

    /** F144 */
    @Test fun `a provider of that name in another package is not asked`() {
        previous.full().install(provides = false)
        previous.install(FakePrevious.OURS, owner = "com.example.other")
        assertFalse(handover.provides())
        assertEquals(Why.ABSENT to 0, refused() to previous.asked)
    }

    /** F150 */
    @Test fun `one before 1_0_1 gives nothing`() {
        previous.install(provides = false)
        assertEquals(true to false, handover.genuine() to handover.provides())
        assertEquals(Why.ABSENT to 0, refused() to previous.asked)
    }

    /** F179 */
    @Test fun `trvl is no previous Replayer`() {
        val packages = org.robolectric.Shadows.shadowOf(context.packageManager)
        @Suppress("DEPRECATION")
        for (name in listOf("com.trvl.app", "com.trvl.app.dev")) packages.installPackage(android.content.pm.PackageInfo().apply { packageName = name; signatures = arrayOf(android.content.pm.Signature(FakePrevious.OURS)) })
        assertFalse(handover.installed() || handover.offers())
    }

    @Test fun `only a previous Replayer signed with Replayer's certificate is asked`() {
        previous.full()
        assertEquals("not there", Why.ABSENT, refused())
        assertFalse(handover.installed())
        previous.install(FakePrevious.THEIRS)
        assertTrue(handover.installed())
        assertEquals("another's", Why.ABSENT to 0, refused() to previous.asked)
        previous.install()
        assertEquals(emptySet<Part>(), handover.read().missing)
    }

    @Test fun `a format it doesn't know is refused`() {
        previous.full().install()
        for ((manifest, said) in listOf("""{"format": 2}""" to Why.NEWER, """{"format": "1"}""" to Why.UNREADABLE, "{}" to Why.UNREADABLE)) {
            previous.files["manifest.json"] = manifest
            assertEquals(said, refused())
        }
    }

    @Test fun `what can't be read whole changes nothing`() {
        previous.full().install()
        filled()
        val before = everything()
        for (name in listOf("manifest.json", "settings.json", "secrets.json", "library.json")) {
            val good = previous.files.getValue(name)
            for (bad in listOf(null, "", good.dropLast(1), "[]", "x".repeat(40 shl 20))) {
                if (bad == null) previous.files.remove(name) else previous.files[name] = bad
                assertEquals(name, Why.UNREADABLE, refused())
            }
            previous.files[name] = good
        }
        handover.read()
        assertEquals("reading isn't taking", before, everything())
        handover.apply()
        assertEquals("nor is starting", before, everything())
    }

    @Test fun `a taking cut short while it was written is none, and one cut short while applied is finished`() {
        previous.full().install()
        filled()
        val before = everything()
        val file = File(context.filesDir, "handover.json")
        handover.stage(handover.read())
        val whole = file.readText()
        file.writeText(whole.dropLast(10))
        handover.apply()
        assertEquals(before, everything())
        // As if the app had died after the first of them.
        stored("settings").edit(commit = true) { clear() }
        file.writeText(whole)
        handover.apply()
        assertEquals(150, prefs().volumeBoost)
        assertTrue(Secrets(stored("secrets")).has(Debrid.ALLDEBRID))
    }

    @Test fun `what the previous app couldn't open, or isn't valid, is left out and named`() {
        previous.full().install()
        val whole = previous.files.getValue("secrets.json")
        val parts = mapOf(
            "alldebrid.key" to Part.ALLDEBRID, "torbox.key" to Part.TORBOX, "tmdb_api_key" to Part.TMDB, "usenet" to Part.USENET, "network" to Part.NETWORK, "originKey" to Part.ORIGIN, "addons" to Part.ADDONS,
            "provider_url" to Part.NEBULA, "provider_secret" to Part.NEBULA,
        )
        for ((name, part) in parts) for (bad in listOf(JSONObject.NULL, "", 5)) {
            previous.files["secrets.json"] = JSONObject(whole).put(name, bad).toString()
            val handed = handover.read()
            assertEquals("$name $bad", setOf(part), handed.missing)
        }
        previous.files["secrets.json"] = JSONObject().apply { parts.keys.forEach { put(it, JSONObject.NULL) } }.toString()
        previous.files["themes/${FakePrevious.THEME}${ThemeFile.EXTENSION}"] = "no theme"
        take()
        assertEquals(Part.entries.toSet(), handover.result())
        assertEquals("a folder goes with its server", 0, prefs().networkFavourites.size)
        assertEquals("the rest came", 150 to 2, prefs().volumeBoost to library().counts().second)
    }

    @Test fun `with no room it says so and changes nothing`() {
        previous.full().install()
        val handed = handover.read()
        // A folder where the file goes: it can't be written.
        File(context.filesDir, "handover.json.new/x").mkdirs()
        File(context.filesDir, "handover.json/x").mkdirs()
        assertEquals(Why.SPACE, assertThrows(HandoverRefused::class.java) { handover.stage(handed) }.why)
        assertEquals(emptyMap<String, Any>(), stored("settings").all)
    }

    @Test fun `the language chosen there is Replayer's own, and none follows the device`() {
        previous.full().install()
        val locales = context.getSystemService(LocaleManager::class.java)
        for ((tag, own) in listOf("es" to "es", "en-GB" to "en", null to "", "es-ES" to "es", "fr" to "", "not one" to "", 5 to "")) {
            previous.files["settings.json"] = JSONObject().put("x_language", tag).toString()
            stored("library").edit(commit = true) { clear() }
            stored("secrets").edit(commit = true) { clear() }
            Playback.secrets = Secrets(stored("secrets"))
            take()
            assertEquals("$tag", own, locales.applicationLocales.toLanguageTags())
            assertFalse("x_language" in stored("settings").all)
        }
    }

    @Test @Config(sdk = [32]) fun `before Android 13 the language stays the device's`() {
        previous.full().install()
        previous.files["settings.json"] = """{"x_language": "es", "volume_boost": 150}"""
        take()
        assertEquals(150, prefs().volumeBoost)
        assertFalse(File(context.filesDir, "handover.json").exists())
    }

    @Test fun `one server that can't be read leaves the others`() {
        previous.full().install()
        val secrets = JSONObject(previous.files.getValue("secrets.json"))
        previous.files["secrets.json"] = secrets.put("usenet", JSONArray(secrets.getString("usenet")).put(JSONObject().put("host", "nas.example.org")).toString()).toString()
        assertEquals(setOf(Part.USENET), take().missing)
        assertEquals(1, Playback.secrets.usenetAccounts.size)
    }

    @Test fun `a catalog that isn't one is named, and its secrets stay behind`() {
        previous.full().install()
        previous.files["settings.json"] = """{"catalog_boot": "{}", "volume_boost": 150}"""
        assertEquals(setOf(Part.NEBULA), take().missing)
        assertNull(Playback.secrets.provider(ProviderField.URL))
    }

    @Test fun `a file's name can't leave the folder of themes`() {
        previous.full().install()
        previous.files["themes/../${FakePrevious.THEME}${ThemeFile.EXTENSION}"] = previous.files.getValue("themes/${FakePrevious.THEME}${ThemeFile.EXTENSION}")
        assertEquals(setOf(Part.THEMES), take().missing)
        assertEquals(1, File(context.filesDir, "themes").list()!!.size)
    }

    @Test fun `settings alone aren't data, and each of the others is`() {
        fun any(change: () -> Unit): Boolean {
            listOf("settings", "secrets", "library").forEach { stored(it).edit(commit = true) { clear() } }
            Playback.secrets = Secrets(stored("secrets"))
            change()
            return handover.holds()
        }
        assertFalse(any { prefs().run { volumeBoost = 150; catalogNotice = true } })
        fun library(json: String) = stored("library").edit(commit = true) { putString("json", json) }
        assertFalse(any { library("""{"tracks": {"a": {"audio": 1, "updated": "2026-12-01T20:00:00Z"}}}""") })
        assertTrue(any { library("""{"watched": {"m:1": "2026-12-01T20:00:00Z"}}""") })
        assertTrue(any { library("""{"resume": {"m:1": {"position": 60000, "duration": 1, "updated": "2026-12-01T20:00:00Z"}}}""") })
        assertTrue(any { library("""{"myList": [{"card": {"tmdbId": 1, "type": "movie", "title": "t"}, "added": "2026-12-01T20:00:00Z"}]}""") })
        assertTrue(any { Playback.secrets.setKey(Debrid.TORBOX, "k") })
        assertTrue(any { Playback.secrets.setTmdbKey("k") })
        assertTrue(any { Playback.secrets.setAddons(listOf(com.nubusoft.replayer.addon.FakeAddon.addon())) })
        assertTrue(any { Playback.secrets.setCatalogs("https://origin.example.org", "k", enabled = false, nebula = false) })
    }

    /** F148, whoever asks for it */
    @Test fun `with anything of the person's here nothing is read or taken, and nothing changes`() {
        previous.full().install()
        val handed = handover.read()
        Playback.secrets.setKey(Debrid.TORBOX, "own-key")
        val (before, asked) = everything() to previous.asked
        assertThrows(HoldsData::class.java) { handover.read() }
        assertThrows("something came after it was read", HoldsData::class.java) { handover.stage(handed) }
        handover.apply()
        assertEquals(before to asked, everything() to previous.asked)
        assertFalse(handover.offers())
    }

    /** F150: until the person brings the data. */
    @Test fun `it is offered while nothing is here, and once brought no more, even if there was nothing`() {
        assertFalse("not there", handover.offers())
        previous.install(FakePrevious.THEIRS)
        assertFalse("another's", handover.offers())
        previous.install(provides = false)
        assertTrue("one to be updated first", handover.offers())
        previous.install()
        assertTrue(handover.offers())
        take()
        handover.told()
        assertEquals("nothing came", false to false, handover.holds() to handover.offers())
    }

    @Test fun `no secret is in a log, an error or a file`() {
        fun clean(where: String, text: String) = assertEquals(where, emptyList<String>(), FakePrevious.SECRETS.filter { it in text })
        previous.full().install()
        ShadowLog.clear()
        val good = previous.files.getValue("secrets.json")
        previous.files["secrets.json"] = good.dropLast(1)
        val e = assertThrows(HandoverRefused::class.java) { handover.read() }
        clean("the error", e.stackTraceToString())
        previous.files["secrets.json"] = JSONObject(good).put("usenet", "[\"news-password\"]").put("network", "nas-password").put("alldebrid.key", JSONArray(listOf("ad-key-made-up"))).toString()
        clean("what is left out", handover.read().run { "$this $missing" })
        previous.files["secrets.json"] = good
        val handed = handover.read()
        handover.stage(handed)
        clean("what is staged", File(context.filesDir, "handover.json").readText())
        handover.apply()
        clean("what is stored", everything().toString())
        handover.tell()
        assertEquals("each step leaves its line", listOf("asking the previous app", "asking the previous app", "the previous app answered 5 files", "asking the previous app", "the previous app answered 5 files", "staged", "applied", "told the previous app"),
            ShadowLog.getLogsForTag("replayer.handover").filter { it.type == android.util.Log.INFO }.map { it.msg })
        clean("the log", ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable?.stackTraceToString()}" })
    }
}
