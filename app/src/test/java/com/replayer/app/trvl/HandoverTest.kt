// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.trvl

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.replayer.app.catalog.MediaType
import com.replayer.app.catalog.Quality
import com.replayer.app.catalog.TitleCard
import com.replayer.app.catalog.TrackCombo
import com.replayer.app.data.Library
import com.replayer.app.data.Playback
import com.replayer.app.data.ProviderField
import com.replayer.app.data.ResumePoint
import com.replayer.app.data.Secrets
import com.replayer.app.data.TestKeyStore
import com.replayer.app.data.UserPrefs
import com.replayer.app.debrid.Debrid
import com.replayer.app.player.Opening
import com.replayer.app.themes.ThemeFile
import com.replayer.app.trvl.FakeTrvl.Companion.later
import com.replayer.app.trvl.FakeTrvl.Companion.released
import com.replayer.app.ui.InterfaceMode
import com.replayer.app.ui.importedThemes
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
    private val trvl = FakeTrvl(context)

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

    @Test fun `the released trvl's data is here after the start, under today's names`() {
        trvl.released().install()
        filled()
        val handed = take()
        assertEquals(emptySet<Part>() to emptySet<Part>(), handed.missing to handover.result())
        assertTrue(handover.holds())
        assertEquals("list, watched marks and resume points", Triple(1, 2, 2), library().counts())
        prefs().run {
            assertEquals(listOf(InterfaceMode.TV, false, 150, Quality.FHD, true, 130), listOf(interfaceMode, updateCheck, volumeBoost, maxQuality, catalogNotice, subtitleStyle.size))
            assertEquals(TrackCombo.defaults("en"), trackCombos)
            assertEquals("0123456789abcdef", catalogBoot?.fingerprint)
            assertNull("trvl's own versions", updateFound ?: updateDeclined)
            assertTrue("nothing left to set up (F174)", setupDone)
        }
        assertFalse(stored("settings").all.keys.any { "update_found" in it || "update_declined" in it || "audio_language" == it })
        Playback.secrets.run {
            assertEquals(listOf("ad-key-made-up", "tb-key-made-up", "tmdb-key-made-up"), listOf(key(Debrid.ALLDEBRID), key(Debrid.TORBOX), tmdbKey()))
            assertEquals(listOf("https://resolver.example.org/r", "resolver-secret"), ProviderField.entries.map(::provider))
            assertEquals("news.example.org" to "news-password", usenetAccounts.single().run { host to password })
            assertEquals(listOf("", false, true, 30), listOf(originUrl, originEnabled, nebulaEnabled, usenetLimit))
            assertFalse("a secret that Replayer doesn't know", stored("secrets").contains("oldKey"))
        }
        library().run {
            assertEquals(ResumePoint(600_000, 9_000_000), resumePoint("m:19995"))
            assertEquals(setOf(1 to 1), watchedEpisodes(card(1399, MediaType.SERIES)))
            assertEquals(2, watching().size)
            assertEquals(Triple("1:2", "off", true), tracksFor("nebula://1/2")?.run { Triple(audio, subtitle, old) })
            assertEquals(true, seriesTracksFor(card(1399, MediaType.SERIES))?.subtitleOff)
            assertEquals(true, softwareAudioFor(card(19995, MediaType.MOVIE), "nebula://1/2"))
        }
        assertEquals("only trvl's theme", listOf(FakeTrvl.THEME + ThemeFile.EXTENSION), File(context.filesDir, "themes").list()!!.toList())
        assertEquals("what was downloaded for the data before", emptyList<String>(), context.filesDir.list()!!.filter { "sqlite" in it || it.startsWith("handover") })
        handover.told()
        assertNull(handover.result())
    }

    @Test fun `the later trvl's data is here as it was`() {
        trvl.later().install()
        assertEquals(emptySet<Part>(), take().missing)
        prefs().run {
            assertEquals(listOf(InterfaceMode.TV, Opening.of("cinema"), false, false), listOf(interfaceMode, opening, updateCheck, networkTitles))
            assertEquals(listOf(FakeTrvl.NAS), networkFavourites.map { it.server })
            assertEquals("the catalog is due", 0L, catalogUpdated)
            assertNull(updateReopen)
        }
        assertEquals("nas.example.org" to "nas-password", Playback.secrets.networkServers.single().run { host to password })
        assertEquals(1.25f, library().seriesTracksFor(card(1399, MediaType.SERIES))?.speed)
        assertEquals("1" to false, library().tracksFor("nebula://1/2")?.run { audio to old })
    }

    @Test fun `only trvl signed with Replayer's certificate is asked`() {
        trvl.released()
        assertEquals("not there", Why.ABSENT, refused())
        assertFalse(handover.installed())
        trvl.install(FakeTrvl.THEIRS)
        assertTrue(handover.installed())
        assertEquals("another's", Why.ABSENT to 0, refused() to trvl.asked)
        trvl.install()
        assertEquals(emptySet<Part>(), handover.read().missing)
    }

    @Test fun `a format of a later trvl is refused`() {
        trvl.released().install()
        for ((manifest, said) in listOf("""{"format": 2}""" to Why.NEWER, """{"format": "1"}""" to Why.UNREADABLE, "{}" to Why.UNREADABLE)) {
            trvl.files["manifest.json"] = manifest
            assertEquals(said, refused())
        }
    }

    @Test fun `what can't be read whole changes nothing`() {
        trvl.released().install()
        filled()
        val before = everything()
        for (name in listOf("manifest.json", "settings.json", "secrets.json", "library.json")) {
            val good = trvl.files.getValue(name)
            for (bad in listOf(null, "", good.dropLast(1), "[]", "x".repeat(40 shl 20))) {
                if (bad == null) trvl.files.remove(name) else trvl.files[name] = bad
                assertEquals(name, Why.UNREADABLE, refused())
            }
            trvl.files[name] = good
        }
        handover.read()
        assertEquals("reading isn't taking", before, everything())
        handover.apply()
        assertEquals("nor is starting", before, everything())
    }

    @Test fun `a taking cut short while it was written is none, and one cut short while applied is finished`() {
        trvl.released().install()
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

    @Test fun `what trvl couldn't open, or isn't valid, is left out and named`() {
        trvl.later().install()
        val whole = trvl.files.getValue("secrets.json")
        val parts = mapOf(
            "alldebrid.key" to Part.ALLDEBRID, "torbox.key" to Part.TORBOX, "tmdb_api_key" to Part.TMDB, "usenet" to Part.USENET, "network" to Part.NETWORK,
            "provider_url" to Part.NEBULA, "provider_secret" to Part.NEBULA,
        )
        for ((name, part) in parts) for (bad in listOf(JSONObject.NULL, "", 5)) {
            trvl.files["secrets.json"] = JSONObject(whole).put(name, bad).toString()
            val handed = handover.read()
            assertEquals("$name $bad", setOf(part), handed.missing)
        }
        trvl.files["secrets.json"] = JSONObject().apply { parts.keys.forEach { put(it, JSONObject.NULL) } }.toString()
        trvl.files["themes/${FakeTrvl.THEME}${ThemeFile.EXTENSION}"] = "no theme"
        take()
        assertEquals(Part.entries.toSet(), handover.result())
        assertEquals("a folder goes with its server", 0, prefs().networkFavourites.size)
        assertEquals("the rest came", 150 to 2, prefs().volumeBoost to library().counts().second)
    }

    @Test fun `with no room it says so and changes nothing`() {
        trvl.released().install()
        val handed = handover.read()
        // A folder where the file goes: it can't be written.
        File(context.filesDir, "handover.json.new/x").mkdirs()
        File(context.filesDir, "handover.json/x").mkdirs()
        assertEquals(Why.SPACE, assertThrows(HandoverRefused::class.java) { handover.stage(handed) }.why)
        assertEquals(emptyMap<String, Any>(), stored("settings").all)
    }

    @Test fun `the language chosen in trvl is Replayer's own, and none follows the device`() {
        trvl.released().install()
        val locales = context.getSystemService(LocaleManager::class.java)
        for ((tag, own) in listOf("es" to "es", "en-GB" to "en", null to "", "es-ES" to "es", "fr" to "", "not one" to "", 5 to "")) {
            trvl.files["settings.json"] = JSONObject().put("x_language", tag).toString()
            stored("library").edit(commit = true) { clear() }
            stored("secrets").edit(commit = true) { clear() }
            Playback.secrets = Secrets(stored("secrets"))
            take()
            assertEquals("$tag", own, locales.applicationLocales.toLanguageTags())
            assertFalse("x_language" in stored("settings").all)
        }
    }

    @Test @Config(sdk = [32]) fun `before Android 13 the language stays the device's`() {
        trvl.released().install()
        trvl.files["settings.json"] = """{"x_language": "es", "volume_boost": 150}"""
        take()
        assertEquals(150, prefs().volumeBoost)
        assertFalse(File(context.filesDir, "handover.json").exists())
    }

    @Test fun `one server that can't be read leaves the others`() {
        trvl.released().install()
        val secrets = JSONObject(trvl.files.getValue("secrets.json"))
        trvl.files["secrets.json"] = secrets.put("usenet", JSONArray(secrets.getString("usenet")).put(JSONObject().put("host", "nas.example.org")).toString()).toString()
        assertEquals(setOf(Part.USENET), take().missing)
        assertEquals(1, Playback.secrets.usenetAccounts.size)
    }

    @Test fun `a catalog that isn't one is named, and its secrets stay behind`() {
        trvl.released().install()
        trvl.files["settings.json"] = """{"catalog_boot": "{}", "volume_boost": 150}"""
        assertEquals(setOf(Part.NEBULA), take().missing)
        assertNull(Playback.secrets.provider(ProviderField.URL))
    }

    @Test fun `a file's name can't leave the folder of themes`() {
        trvl.released().install()
        trvl.files["themes/../${FakeTrvl.THEME}${ThemeFile.EXTENSION}"] = trvl.files.getValue("themes/${FakeTrvl.THEME}${ThemeFile.EXTENSION}")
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
        assertTrue(any { Playback.secrets.setAddons(listOf(com.replayer.app.addon.FakeAddon.addon())) })
        assertTrue(any { Playback.secrets.setCatalogs("https://origin.example.org", "k", enabled = false, nebula = false) })
    }

    /** F148, whoever asks for it */
    @Test fun `with anything of the person's here nothing is read or taken, and nothing changes`() {
        trvl.released().install()
        val handed = handover.read()
        Playback.secrets.setKey(Debrid.TORBOX, "own-key")
        val (before, asked) = everything() to trvl.asked
        assertThrows(HoldsData::class.java) { handover.read() }
        assertThrows("something came after it was read", HoldsData::class.java) { handover.stage(handed) }
        handover.apply()
        assertEquals(before to asked, everything() to trvl.asked)
        assertFalse(handover.offers())
    }

    /** F150: until the person brings the data. */
    @Test fun `it is offered while nothing is here, and once brought no more, even if trvl had nothing`() {
        assertFalse("no trvl", handover.offers())
        trvl.install(FakeTrvl.THEIRS)
        assertFalse("another's", handover.offers())
        trvl.install(provides = false)
        assertTrue("one to be updated first", handover.offers())
        trvl.install()
        assertTrue(handover.offers())
        take()
        handover.told()
        assertEquals("nothing came", false to false, handover.holds() to handover.offers())
    }

    @Test fun `no secret is in a log, an error or a file`() {
        fun clean(where: String, text: String) = assertEquals(where, emptyList<String>(), FakeTrvl.SECRETS.filter { it in text })
        trvl.later().install()
        ShadowLog.clear()
        val good = trvl.files.getValue("secrets.json")
        trvl.files["secrets.json"] = good.dropLast(1)
        val e = assertThrows(HandoverRefused::class.java) { handover.read() }
        clean("the error", e.stackTraceToString())
        trvl.files["secrets.json"] = JSONObject(good).put("usenet", "[\"news-password\"]").put("network", "nas-password").put("alldebrid.key", JSONArray(listOf("ad-key-made-up"))).toString()
        clean("what is left out", handover.read().run { "$this $missing" })
        trvl.files["secrets.json"] = good
        val handed = handover.read()
        handover.stage(handed)
        clean("what is staged", File(context.filesDir, "handover.json").readText())
        handover.apply()
        clean("what is stored", everything().toString())
        handover.tell()
        assertEquals("each step leaves its line", listOf("asking trvl", "asking trvl", "trvl answered 5 files", "asking trvl", "trvl answered 5 files", "staged", "applied", "told trvl"),
            ShadowLog.getLogsForTag("replayer.handover").filter { it.type == android.util.Log.INFO }.map { it.msg })
        clean("the log", ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable?.stackTraceToString()}" })
    }
}
