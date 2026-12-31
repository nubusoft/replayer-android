// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.handover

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
import com.nubusoft.replayer.addon.FakeAddon
import com.nubusoft.replayer.themes.ThemeFile
import com.nubusoft.replayer.ui.Graphite
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.FileNotFoundException

/** The previous Replayer as this one meets it: a package with a certificate and what its provider answers. The values are made up. */
@Suppress("DEPRECATION")
internal class FakePrevious(private val context: Context) {
    val name = "com.replayer.app.dev"
    /** What each file holds; one that isn't here can't be read. */
    val files = HashMap<String, String>()
    var asked = 0
    /** The calls it got, but for its files. */
    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    /** As one that doesn't know the call, or fails at it. */
    var deaf = false
    /** While it is there, no file is given: whoever asks for one waits. */
    @Volatile var silent: java.util.concurrent.CountDownLatch? = null

    init {
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).signatures = arrayOf(Signature(OURS))
        files["manifest.json"] = """{"format": 1, "version": "1.0.1", "providers": 0, "list": 0, "watched": 0, "resume": 0}"""
        files["settings.json"] = "{}"
        files["secrets.json"] = "{}"
        files["library.json"] = "{}"
    }

    /** [provides]: as version 1.0.1, and not as one before it. [owner]: the package that has the provider. */
    fun install(certificate: String = OURS, provides: Boolean = true, owner: String = name) = apply {
        val provider = ProviderInfo().also { it.packageName = owner; it.authority = "$name.handover"; it.name = Provider::class.java.name; it.exported = true }
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = owner; signatures = arrayOf(Signature(certificate)); if (provides) providers = arrayOf(provider) })
        current = this
        Robolectric.buildContentProvider(Provider::class.java).create(provider)
    }

    fun uninstall() = shadowOf(context.packageManager).deletePackage(name)

    class Provider : ContentProvider() {
        private fun previous() = current.also { it.asked++ }
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { previous().files.keys.filter { it.startsWith("themes/") }.forEach { addRow(arrayOf(it.removePrefix("themes/"))) } }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            previous().silent?.await()
            val text = current.files[uri.path!!.removePrefix("/")] ?: throw FileNotFoundException()
            val file = File.createTempFile("previous", null, context!!.cacheDir).apply { writeText(text) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
            previous().calls += method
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
        const val THEIRS = "3082bb"
        const val THEME = "imported-1b4e28ba-2fa1-41d2-883f-0016d3cca427"
        /** What must never be seen in a log, an error or a file. */
        val SECRETS = listOf("ad-key-made-up", "tb-key-made-up", "tmdb-key-made-up", "old-key-made-up", "origin-key-made-up", "addon-key-made-up", "addon.example.org", "news-password", "nas-password", "resolver-secret", "resolver.example.org", "news.example.org", "nas.example.org")
        lateinit var current: FakePrevious

        private const val AT = "2026-12-01T20:00:00Z"
        private fun card(id: Long, type: String, title: String) = """{"tmdbId": $id, "type": "$type", "title": "$title", "year": 2009, "poster": null, "backdrop": null, "rating": 7.6, "best": 3, "hdr": true}"""
        private const val BOOT = """{"f": "0123456789abcdef", "m": ["https://mirror.example.org/"], "ku": ["https://key.example.org/k"]}"""
        private const val USENET = """[{"id": "7d444840-9dc0-41d1-b245-5ffdce74fad2", "name": "News", "host": "news.example.org", "port": 563, "user": "someone", "connections": 20, "role": "parallel", "enabled": true, "password": "news-password"}]"""
        const val NAS = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"

        /** With something of everything that travels, as version 1.0.1 keeps it. */
        fun FakePrevious.full() = apply {
            files["settings.json"] = JSONObject()
                .put("x_audio_language", "en").put("x_interface_mode", "TV").put("x_update_check", false).put("x_opening", "cinema").put("x_update_found", "9.9.9").put("x_update_declined", "9.9.8")
                .put("x_update_reopen", "9.9.9").put("x_catalog_updated", 1_766_000_000_000L).put("setup_done", true).put("update_source", "https://git.example.org/me/replayer")
                .put("theme", THEME).put("volume_boost", 150).put("max_quality", "FHD").put("catalog_notice", true).put("catalog_boot", BOOT).put("sub_size", 130).put("provider_network", false)
                .put("network_favourites", JSONArray().put(JSONObject().put("server", NAS).put("path", "Films")).toString()).toString()
            files["secrets.json"] = JSONObject()
                .put("alldebrid.key", "ad-key-made-up").put("torbox.key", "tb-key-made-up").put("tmdb_api_key", "tmdb-key-made-up").put("oldKey", "old-key-made-up").put("usenet", USENET)
                .put("provider_url", "https://resolver.example.org/r").put("provider_secret", "resolver-secret")
                .put("catalogSettings", """{"url": "https://origin.example.org", "enabled": true, "nebula": false}""").put("originKey", "origin-key-made-up").put("usenetLimit", 30)
                .put("addons", JSONArray().put(FakeAddon.addon(address = "https://addon.example.org/addon-key-made-up").copy(off = setOf(com.nubusoft.replayer.addon.Part.TITLES)).toJson()).toString())
                .put("network", """[{"id": "$NAS", "name": "Home", "protocol": "smb", "host": "nas.example.org", "port": null, "path": "share",
                "user": "someone", "domain": "", "trusted": null, "password": "nas-password"}]""").toString()
            files["library.json"] = """{
                "resume": {
                    "m:19995": {"position": 600000, "duration": 9000000, "updated": "$AT", "card": ${card(19995, "movie", "Avatar")}, "uri": "nebula://1/2"},
                    "s:1399:1:2": {"position": 0, "duration": 0, "updated": "$AT", "card": ${card(1399, "series", "Thrones")}, "uri": "nebula://3/4", "season": 1, "episode": 2}
                },
                "watched": {"m:603": "$AT", "s:1399:1:1": "$AT"},
                "tracks": {"nebula://1/2": {"audio": 1, "subtitle": "off", "updated": "$AT"}, "nebula://3/4": {"audio": "1:2", "subtitle": "off", "updated": "$AT"}},
                "seriesTracks": {"1399": {"audio": {"language": "en"}, "subtitleOff": true, "speed": 1.25, "updated": "$AT"}},
                "softwareAudio": {"MOVIE:19995": {"on": true, "updated": "$AT"}},
                "myList": [{"card": ${card(603, "movie", "The Matrix")}, "added": "$AT"}]}"""
            files["themes/$THEME${ThemeFile.EXTENSION}"] = ThemeFile.write(Graphite, "Mine").replace("com.nubusoft.replayer", "com.replayer.app")
        }
    }
}
