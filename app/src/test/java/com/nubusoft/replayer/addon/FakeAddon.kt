// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import com.nubusoft.replayer.net.HttpResult
import java.io.IOException
import java.util.Collections

/** An addon whose answers are [pages], by the path after its address: modelled on the standard's `/good` and `/faulty`. A null one doesn't answer. */
class FakeAddon(val address: String = "https://addon.test/k3y", vararg pages: Pair<String, String?>) {
    val pages = HashMap(pages.toMap())
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    val headers: MutableList<Map<String, String>> = Collections.synchronizedList(ArrayList())
    var status = 200
    var onAsked: (path: String) -> Unit = {}
    var cacheControl: String? = null

    fun get(url: String, sent: Map<String, String>): HttpResult {
        val path = url.removePrefix("$address/")
        asked += path
        onAsked(path)
        headers += sent
        if (status != 200) return HttpResult(status, ByteArray(0))
        if (path !in pages) return HttpResult(404, ByteArray(0))
        return HttpResult(200, (pages[path] ?: throw IOException("https://addon.test/k3y doesn't answer")).toByteArray(), cacheControl)
    }

    fun client() = AddonClient("replayer-android/test", ::get)

    companion object {
        const val MANIFEST = """{"id": "org.example.good", "version": "1.0.0", "name": "Good test addon", "description": "Titles and files.",
            "resources": ["catalog", {"name": "meta", "types": ["movie", "series"], "idPrefixes": ["tmdb:"]}, {"name": "stream", "types": ["movie", "series"], "idPrefixes": ["tmdb:", "tt"]}],
            "types": ["movie", "series"], "catalogs": [
            {"type": "movie", "id": "popular"}, {"type": "movie", "id": "paged", "extra": [{"name": "skip"}]},
            {"type": "movie", "id": "by-genre", "extra": [{"name": "genre", "isRequired": true}]}, {"type": "movie", "id": "find", "extra": [{"name": "search", "isRequired": true}]},
            {"type": "series", "id": "popular"}], "behaviorHints": {"configurable": true, "configurationRequired": false}}"""

        fun film(id: Int, name: String = "Film $id", more: String = "") = """{"id": "tmdb:$id", "type": "movie", "name": "$name", "releaseInfo": "2008"$more}"""
        fun metas(vararg items: String) = """{"metas": [${items.joinToString(",")}]}"""

        fun addon(id: String = "00000000-0000-0000-0000-000000000001", manifest: String = MANIFEST, address: String = "https://addon.test/k3y") =
            Addon(id, address, true, emptySet(), Manifest.read(manifest.toByteArray()), 0)
    }
}
