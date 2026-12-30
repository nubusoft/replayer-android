// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.replayer.app.catalog.TrackCombo
import com.replayer.app.network.FileName
import com.replayer.app.network.LibraryFolder
import com.replayer.app.network.NetworkAddress
import com.replayer.app.player.Opening
import com.replayer.app.ui.InterfaceMode
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class UserPrefsTest {
    private val stored = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("prefs-test", Context.MODE_PRIVATE)
    private val prefs = UserPrefs(stored)

    /** F4 */
    @Test fun `what is stored and isn't valid reads as its default`() {
        for (bad in listOf("", "not json", "{}", "[1]")) {
            stored.edit().putString("track_combos", bad).putString("catalog_boot", bad).commit()
            assertEquals(bad, TrackCombo.defaults("es"), prefs.trackCombos)
            assertNull(bad, prefs.catalogBoot)
        }
    }

    /** F41b */
    @Test fun `one entry that can't be read leaves the others, also once saved`() {
        val at = listOf("a", "b", "c").map { NetworkAddress(it, listOf(FileName("M"))) }
        val combos = listOf("es", "en", "fr").map { TrackCombo(it) }
        val folders = at.map { LibraryFolder(it, id = it.server) }
        fun rows(name: String, bad: Any) = JSONArray(stored.getString(name, null)!!).let { JSONArray(listOf(it.get(0), bad, it.get(1), it.get(0))) }.toString()
        for (bad in listOf<Any>(5, "x", org.json.JSONObject(), org.json.JSONObject().put("audio", 5).put("server", 5))) {
            prefs.run { trackCombos = combos.take(2); networkFavourites = at.take(2); networkLibrary = folders.take(2) }
            for (name in listOf("track_combos", "network_favourites", "network_library")) stored.edit().putString(name, rows(name, bad)).commit()
            assertEquals("$bad", Triple(combos.take(2), at.take(2), folders.take(2)), prefs.run { Triple(trackCombos, networkFavourites, networkLibrary) })
            prefs.run { trackCombos += combos[2]; networkFavourites += at[2]; networkLibrary += folders[2] }
            assertEquals("$bad", Triple(combos, at, folders), UserPrefs(stored).run { Triple(trackCombos, networkFavourites, networkLibrary) })
        }
    }

    /** F139, F41b */
    @Test fun `a server that couldn't be read takes its favourites and catalog folders`() {
        TestKeyStore.install()
        val good = com.replayer.app.network.NetworkServer(com.replayer.app.network.Protocol.WEBDAV, "a.test", id = java.util.UUID.randomUUID().toString())
        val at = listOf(good.id, "gone").map { NetworkAddress(it, listOf(FileName("M"))) }
        fun secrets(network: String?): Secrets { stored.edit().putString("network", network).commit(); return Secrets(stored) }
        val sealed = secrets(null).apply { setNetworkServers(listOf(good)) }
        val row = JSONArray(sealed.decrypt(stored.getString("network", null)!!)).getJSONObject(0)
        assertEquals("the whole list, or none of it", listOf(false, false, false), listOf(secrets(sealed.encrypt("[$row]")), secrets("?"), secrets(null)).map { it.lostServers })
        val lost = secrets(sealed.encrypt("""[$row, {"id": "gone"}]"""))
        assertEquals(true, lost.lostServers)
        prefs.run { networkFavourites = at; networkLibrary = at.map { LibraryFolder(it, id = it.server) } }
        prefs.keepServers(lost.networkServers.map { it.id }.toSet())
        assertEquals(at.take(1) to at.take(1), UserPrefs(stored).run { networkFavourites to networkLibrary.map { it.at } })
    }

    /** B443: a catalog from another place hasn't been brought up to date yet. */
    @Test fun `when the catalog was updated goes with where it comes from`() {
        assertEquals(null, prefs.catalogTitles)
        prefs.catalogUpdated = 5
        prefs.catalogTitles = 3
        assertEquals(5L to 3, prefs.catalogUpdated to prefs.catalogTitles)
        prefs.catalogBoot = com.replayer.app.nebula.Boot("0123456789abcdef", listOf("https://127.0.0.1:1/"), listOf("https://127.0.0.1:1/k"), "")
        assertEquals(0L to null, prefs.catalogUpdated to prefs.catalogTitles)
    }

    /** B157 */
    @Test fun `why an update failed is kept until one works, with where it comes from`() {
        fun boot(id: String) = com.replayer.app.nebula.Boot(id, listOf("https://127.0.0.1:1/"), listOf("https://127.0.0.1:1/k"), "")
        fun failure(of: com.replayer.app.nebula.Boot, why: String) = SyncFailure(of, com.replayer.app.nebula.NebulaException(com.replayer.app.nebula.NebulaError.STORAGE, why), online = false, byHand = true)
        fun kept() = UserPrefs(stored).catalogFailure?.run { listOf(this.boot, error.error, error.noSpace, online, byHand) }
        val boot = boot("0123456789abcdef")
        prefs.catalogBoot = boot
        assertEquals(null, kept())
        prefs.catalogFailure = failure(boot, "No space left at https://secret.test")
        assertEquals(listOf(boot, com.replayer.app.nebula.NebulaError.STORAGE, true, false, true), kept())
        assertEquals("not its words", false, stored.getString("x_catalog_failure", "")!!.contains("secret"))
        prefs.catalogFailure = null
        assertEquals(null, kept())
        prefs.catalogFailure = failure(boot("fedcba9876543210"), "x")
        assertEquals("of one that is gone", null, kept())
        prefs.catalogFailure = failure(boot, "x")
        prefs.catalogBoot = boot("fedcba9876543210")
        assertEquals(null, kept())
        store("x_catalog_failure", "{}")
        assertEquals(null, kept())
    }

    /** F139, B914 */
    @Test fun `favourites keep their order and go with their server`() {
        val all = (1..60).map { NetworkAddress(if (it % 2 == 0) "a" else "b", listOf(FileName("Año: 50%"), FileName("$it"))) }
        prefs.networkFavourites = all
        assertEquals(all, prefs.networkFavourites)
        prefs.forgetServer("a")
        assertEquals(all.filter { it.server == "b" }, prefs.networkFavourites)
        assertEquals("[{\"server\":\"b\",\"path\":\"Año%3A 50%25\\/1\"}]", JSONArray(stored.getString("network_favourites", null)!!).let { JSONArray().put(it.get(0)) }.toString())
        stored.edit().putString("network_favourites", """[1, {}, {"server": "a"}, {"server": "a", "path": ".."}, {"server": "", "path": "x"}, {"server": "a", "path": "x"}, {"server": "a", "path": "x"}]""").commit()
        assertEquals(listOf("net:a/x"), prefs.networkFavourites.map { it.toString() })
    }

    /** F139 */
    @Test fun `the folders in the catalog go with their server`() {
        val all = (1..30).map { LibraryFolder(NetworkAddress(if (it % 2 == 0) "a" else "b", listOf(FileName("$it"))), auto = it % 3 == 0, headers = it % 5 == 0, id = "id$it") }
        prefs.networkLibrary = all
        assertEquals(all, prefs.networkLibrary)
        assertEquals("""{"id":"id3","server":"b","path":"3","mode":"catalog","headers":false}""", JSONArray(stored.getString("network_library", null)!!).getJSONObject(2).toString())
        prefs.forgetServer("a")
        assertEquals(all.filter { it.at.server == "b" }, prefs.networkLibrary)
        stored.edit().putString("network_library", """[1, {"id": "x"}, {"server": "a", "path": "x"}, {"id": "x", "server": "a", "path": "x", "mode": "never"}, {"id": "x", "server": "a", "path": "y"}]""").commit()
        assertEquals(listOf(Triple("x", "net:a/x", false)), prefs.networkLibrary.map { Triple(it.id, it.at.toString(), it.auto) })
    }

    /** B439 */
    @Test fun `the preview is on unless it was switched off`() {
        assertEquals(true, prefs.preview)
        prefs.preview = false
        assertEquals(false, prefs.preview)
    }

    /** F42 */
    @Test fun `the disk limit may be a percentage of what is free`() {
        fun limit(json: String?): Pair<Long?, Long> { stored.edit().putString("disk_limit", json).commit(); return prefs.diskLimit to prefs.diskBytes(1000) }
        val gb = 1L shl 30
        assertEquals(null to 250L, limit("""{"percent": 25}"""))
        assertEquals(2 * gb to 2 * gb, limit("""{"bytes": ${2 * gb}}"""))
        for (n in listOf(64L shl 20, 300_000_000L, 10 * gb)) assertEquals("offered or not", n to n, limit("""{"bytes": $n}"""))
        for (bad in listOf(null, "x", "{}", """{"bytes": 67108863}""", """{"bytes": -1}""", """{"percent": 0}""", """{"percent": 81}""", """{"percent": "9"}""")) assertEquals("$bad", gb to gb, limit(bad))
    }

    /** F41, F42: the names of versions up to 0.7.2, each with its value. */
    @Test fun `old names are changed once, with their values`() {
        val old = mapOf(
            "interface_mode" to "TV", "opening" to "cinema", "player_engine" to "MPV", "update_check" to false, "update_found" to "0.9.0", "update_declined" to "0.8.0",
            "catalog_updated" to 1_766_000_000_000L, "audio_language" to "en", "network_titles" to false,
        )
        assertEquals("all of them", old.keys, UserPrefs.RENAMED.keys)
        val shared = mapOf("theme" to "light", "prefer_atmos" to false, "sub_size" to 130)
        stored.edit().apply {
            for ((k, v) in old + shared) when (v) { is String -> putString(k, v); is Boolean -> putBoolean(k, v); is Long -> putLong(k, v); is Int -> putInt(k, v) }
        }.commit()
        val prefs = UserPrefs(stored)
        val now = shared + old.mapKeys { (k, _) -> if (k == "network_titles") "provider_network" else "x_$k" }
        assertEquals(now, stored.all)
        assertEquals(listOf(InterfaceMode.TV, Opening.of("cinema"), false, "0.9.0", "0.8.0", 1_766_000_000_000L, false), prefs.run { listOf(interfaceMode, opening, updateCheck, updateFound, updateDeclined, catalogUpdated, networkTitles) })
        assertEquals(TrackCombo.defaults("en"), prefs.trackCombos)
        // Again: nothing is written.
        var written = 0
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> written++ }
        stored.registerOnSharedPreferenceChangeListener(listener)
        UserPrefs(stored)
        assertEquals(now to 0, stored.all to written)
        // What an older version wrote since is the last word.
        stored.edit().putString("opening", "wood").commit()
        assertEquals(Opening.of("wood"), UserPrefs(stored).opening)
        assertEquals(now + ("x_opening" to "wood"), stored.all)
    }

    private fun store(name: String, value: Any) = stored.edit().apply {
        when (value) { is String -> putString(name, value); is Boolean -> putBoolean(name, value); is Long -> putLong(name, value); is Int -> putInt(name, value) }
    }.commit()

    /** Each of [bad], and a value of another kind, reads as [default]. */
    private fun <T> defaults(name: String, default: T, vararg bad: Any, read: UserPrefs.() -> T) {
        val otherKinds: List<Any> = when (default) { is Boolean -> emptyList(); is Int -> listOf("7", true, 7L); else -> listOf(7, true) }
        for (v in bad.toList() + otherKinds) {
            store(name, v)
            assertEquals("$name = $v (${v.javaClass.simpleName})", default, prefs.read())
        }
        stored.edit().remove(name).commit()
    }

    /** F42 */
    @Test fun `a yes or no that is something else reads as its default`() {
        val on = mapOf<String, UserPrefs.() -> Boolean>(
            "forced_subtitles" to { forcedSubtitles }, "prefer_atmos" to { preferAtmos }, "prefer_remux" to { preferRemux }, "ass_file_style" to { assFileStyle },
            "dv_convert" to { dolbyVisionConvert }, "prepare" to { prepare }, "preview" to { preview }, "addon_ahead" to { addonAhead }, "background_sync" to { backgroundSync },
            "x_update_check" to { updateCheck }, "provider_network" to { networkTitles },
        )
        val off = mapOf<String, UserPrefs.() -> Boolean>("match_frame_rate" to { matchFrameRate }, "match_resolution" to { matchResolution }, "catalog_notice" to { catalogNotice })
        // A yes or no has no wrong value but one of another kind.
        for ((name, read) in on) defaults(name, true, "false", 0, read = read)
        for ((name, read) in off) defaults(name, false, "true", 1, read = read)
    }

    /** F42 */
    @Test fun `a repository that isn't one reads as the official one`() =
        defaults("update_source", null, "", "http://git.example.org/me/replayer", "https://me:word@git.example.org/me/replayer") { updateSource }

    /** F42 */
    @Test fun `a number outside its values reads as its default`() {
        defaults("volume_boost", 100, 0, 110, 200) { volumeBoost }
        defaults("text_size", 100, 0, 90, 150) { textSize }
        defaults("sub_size", 100, 0, 55, 201) { subtitleStyle.size }
        defaults("sub_text_opacity", 100, 0, 101) { subtitleStyle.textOpacity }
        defaults("sub_bg_opacity", 50, -1, 101) { subtitleStyle.backgroundOpacity }
        store("x_catalog_updated", "yesterday")
        assertEquals(0L, prefs.catalogUpdated)
    }

    /** B700 */
    @Test fun `the first start settles the theme, and only that one`() {
        fun first(light: Boolean, vararg kept: Pair<String, Int>): String {
            stored.edit().clear().apply { kept.forEach { (k, v) -> putInt(k, v) } }.commit()
            return prefs.run { settleTheme(light); settleTheme(!light); theme }
        }
        assertEquals("light", first(true))
        assertEquals("graphite", first(false))
        assertEquals("an update of one already in use", "graphite", first(true, "volume_boost" to 125))
    }

    /** F42 */
    @Test fun `a name that isn't one of its choices reads as its default`() {
        val style = SubtitleStyle()
        defaults("max_quality", null, "", "SD", "uhd") { maxQuality }
        defaults("audio_decoding", com.replayer.app.player.AudioDecoding.AUTO, "", "auto") { audioDecoding }
        defaults("sub_text", style.text, "", "pink") { subtitleStyle.text }
        defaults("sub_bg", style.background, "", "pink") { subtitleStyle.background }
        defaults("sub_font", style.font, "", "comic") { subtitleStyle.font }
        defaults("theme", "graphite", "", "gone") { theme }
        defaults("logo_order", LogoKind.entries.toList(), "", "TEXT", "TEXT,TEXT,TEXT,TEXT,TEXT") { logoOrder }
        defaults("x_interface_mode", InterfaceMode.AUTO, "", "tv") { interfaceMode }
        defaults("x_opening", Opening.SOFT, "", "loud") { opening }
        defaults("x_player_engine", com.replayer.app.player.EngineKind.EXO, "", "VLC") { playerEngine }
    }

    /** F42 */
    @Test fun `a list or an object that can't be read is its default`() {
        defaults("track_combos", TrackCombo.defaults("es"), "{}", "[1]") { trackCombos }
        defaults("disk_limit", KeptStore.DEFAULT_LIMIT, "[]", """{"bytes": 5}""", """{"bytes": "2147483648"}""") { diskLimit }
        defaults("catalog_boot", null, "[]", "{}") { catalogBoot }
        defaults("network_favourites", emptyList(), "{}", "[1]") { networkFavourites }
        defaults("network_library", emptyList(), "{}", "[1]") { networkLibrary }
    }
}
