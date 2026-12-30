// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.trvl

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.replayer.app.themes.ThemeFile
import com.replayer.app.ui.Graphite
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.FileNotFoundException

/** trvl as Replayer meets it: a package with a certificate and what its provider answers. The values are made up. */
@Suppress("DEPRECATION")
internal class FakeTrvl(private val context: Context) {
    val name = "com.trvl.app.dev"
    /** What each file holds; one that isn't here can't be read. */
    val files = HashMap<String, String>()
    var asked = 0
    /** The calls it got, but for its files. */
    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    /** As a trvl that doesn't know the call, or fails at it. */
    var deaf = false
    /** While it is there, no file is given: whoever asks for one waits. */
    @Volatile var silent: java.util.concurrent.CountDownLatch? = null

    init {
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).signatures = arrayOf(Signature(OURS))
        files["manifest.json"] = """{"format": 1, "version": "0.7.2", "providers": 0, "list": 0, "watched": 0, "resume": 0}"""
        files["settings.json"] = "{}"
        files["secrets.json"] = "{}"
        files["library.json"] = "{}"
    }

    /** [provides]: as the last trvl, and not as the one that people have. */
    fun install(certificate: String = OURS, provides: Boolean = true) = apply {
        val provider = ProviderInfo().also { it.packageName = name; it.authority = "$name.handover"; it.name = Provider::class.java.name; it.exported = true }
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = this@FakeTrvl.name; signatures = arrayOf(Signature(certificate)); versionCode = INSTALLED; if (provides) providers = arrayOf(provider) })
        current = this
        Robolectric.buildContentProvider(Provider::class.java).create(provider)
    }

    fun uninstall() = shadowOf(context.packageManager).deletePackage(name)

    class Provider : ContentProvider() {
        private fun trvl() = current.also { it.asked++ }
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { trvl().files.keys.filter { it.startsWith("themes/") }.forEach { addRow(arrayOf(it.removePrefix("themes/"))) } }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            trvl().silent?.await()
            val text = current.files[uri.path!!.removePrefix("/")] ?: throw FileNotFoundException()
            val file = File.createTempFile("trvl", null, context!!.cacheDir).apply { writeText(text) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            trvl().calls += method
            check(!current.deaf)
            return null
        }
        override fun getType(uri: Uri) = null
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    companion object {
        const val OURS = "3082aa"
        const val INSTALLED = 23
        const val THEIRS = "3082bb"
        const val THEME = "imported-1b4e28ba-2fa1-41d2-883f-0016d3cca427"
        /** What must never be seen in a log, an error or a file. */
        val SECRETS = listOf("ad-key-made-up", "tb-key-made-up", "tmdb-key-made-up", "old-key-made-up", "news-password", "nas-password", "resolver-secret", "resolver.example.org", "news.example.org", "nas.example.org")
        lateinit var current: FakeTrvl

        private const val AT = "2026-12-01T20:00:00Z"
        private fun card(id: Long, type: String, title: String) = """{"tmdbId": $id, "type": "$type", "title": "$title", "year": 2009, "poster": null, "backdrop": null, "rating": 7.6, "best": 3, "hdr": true}"""
        private const val BOOT = """{"f": "0123456789abcdef", "m": ["https://mirror.example.org/"], "ku": ["https://key.example.org/k"]}"""
        private const val USENET = """[{"id": "7d444840-9dc0-41d1-b245-5ffdce74fad2", "name": "News", "host": "news.example.org", "port": 563, "user": "someone", "connections": 20, "role": "parallel", "enabled": true, "password": "news-password"}]"""
        const val NAS = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"

        /** As trvl 0.7.2 keeps it: names that have changed since, loose releases under their name, tracks by a text. */
        fun FakeTrvl.released() = apply {
            files["settings.json"] = JSONObject()
                .put("audio_language", "en").put("interface_mode", "TV").put("player_engine", "MPV").put("update_check", false).put("update_found", "9.9.9").put("update_declined", "9.9.8")
                .put("theme", THEME).put("volume_boost", 150).put("max_quality", "FHD").put("catalog_notice", true).put("catalog_boot", BOOT).put("sub_size", 130).toString()
            files["secrets.json"] = JSONObject()
                .put("alldebrid.key", "ad-key-made-up").put("torbox.key", "tb-key-made-up").put("tmdb_api_key", "tmdb-key-made-up").put("oldKey", "old-key-made-up").put("usenet", USENET)
                .put("provider_url", "https://resolver.example.org/r").put("provider_secret", "resolver-secret")
                .put("catalogSettings", """{"url": "https://old.example.org", "enabled": true, "nebula": true}""").put("usenetLimit", 30).toString()
            files["library.json"] = """{
                "resume": {
                    "m:19995": {"position": 600000, "duration": 9000000, "updated": "$AT", "card": ${card(19995, "movie", "Avatar")}, "uri": "nebula://1/2"},
                    "s:1399:1:2": {"position": 0, "duration": 0, "updated": "$AT", "card": ${card(1399, "series", "Thrones")}, "uri": "nebula://3/4", "season": 1, "episode": 2}
                },
                "watched": {"m:603": "$AT", "s:1399:1:1": "$AT"},
                "tracks": {"nebula://1/2": {"audio": "1:2", "subtitle": "off", "updated": "$AT"}},
                "seriesTracks": {"1399": {"audio": {"language": "en"}, "subtitleOff": true, "updated": "$AT"}},
                "softwareAudio": {"MOVIE:19995": {"on": true, "updated": "$AT"}},
                "myList": [{"card": ${card(603, "movie", "The Matrix")}, "added": "$AT"}]}"""
            files["themes/$THEME${ThemeFile.EXTENSION}"] = ThemeFile.write(Graphite, "Mine").replace("com.replayer.app", "com.trvl.app")
        }

        /** As the later, unreleased trvl keeps it, which is as Replayer does. */
        fun FakeTrvl.later() = apply {
            released()
            files["settings.json"] = JSONObject()
                .put("x_audio_language", "en").put("x_interface_mode", "TV").put("x_update_check", false).put("x_opening", "cinema").put("x_update_reopen", "9.9.9").put("x_catalog_updated", 1_766_000_000_000L)
                .put("theme", THEME).put("volume_boost", 150).put("catalog_notice", true).put("catalog_boot", BOOT).put("provider_network", false)
                .put("network_favourites", JSONArray().put(JSONObject().put("server", NAS).put("path", "Films")).toString()).toString()
            files["secrets.json"] = JSONObject(files.getValue("secrets.json")).put("network", """[{"id": "$NAS", "name": "Home", "protocol": "smb", "host": "nas.example.org", "port": null, "path": "share",
                "user": "someone", "domain": "", "trusted": null, "password": "nas-password"}]""").toString()
            files["library.json"] = JSONObject(files.getValue("library.json"))
                .put("tracks", JSONObject("""{"nebula://1/2": {"audio": 1, "subtitle": "off", "updated": "$AT"}}"""))
                .put("seriesTracks", JSONObject("""{"1399": {"audio": {"language": "en"}, "speed": 1.25, "updated": "$AT"}}""")).toString()
        }
    }
}
