// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.origin

import com.nubusoft.replayer.catalog.*
import com.nubusoft.replayer.data.KeptStore
import com.nubusoft.replayer.data.Refusals
import com.nubusoft.replayer.net.HttpResult
import com.nubusoft.replayer.net.httpGet
import com.nubusoft.replayer.net.httpRequest
import com.nubusoft.replayer.network.factsIn
import com.nubusoft.replayer.network.filledFrom
import com.nubusoft.replayer.usenet.*
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import org.json.JSONObject
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

private val identifier = Regex("[A-Za-z0-9_-]{1,128}")
/** Standard F52. [URI] refuses a `%` without its two hex digits, and its `path` is decoded once: `%2e%2e` is `..`, `%252e%252e` only a name. */
internal fun validBase(value: String) = runCatching {
    val u = URI(value)
    u.scheme == "https" && !u.host.isNullOrEmpty() && u.rawUserInfo == null &&
        u.rawQuery == null && u.rawFragment == null && u.port in -1..65535 && u.port != 0 &&
        !value.endsWith('/') && u.path.split('/').none { it == ".." || it == "." } && value.length <= 2048
}.getOrDefault(false)

internal open class Origin(
    val base: String, key: String,
    private val ask: (url: String, headers: Map<String, String>) -> HttpResult = { url, headers -> httpGet(url, 4L shl 20, headers, keyed = true) },
) {
    init { require(validBase(base) && key.length in 1..512 && key.all { it in '!'..'~' }) }
    private val headers = mapOf("X-Api-Key" to key)
    private val who = "$base\n$key"
    /** It refused the key the last time it was asked for something (B449). Observable. */
    val refused get() = Refusals.has(who)
    fun forgetRefusal() = Refusals.forget(who)
    private fun noted(status: Int) = status.also { Refusals.note(who, it) }

    /** The HTTP status of the smallest request that needs the key: 401 or 403 when it is refused. */
    fun status(): Int = ask("$base/api/v1/public/catalog/popular?type=movie&limit=1&offset=0", headers).status.let(::noted)

    private fun get(path: String): ByteArray {
        val response = ask(base + path, headers)
        if (noted(response.status) != 200) throw IOException("Catalog request failed")
        return response.body
    }

    open fun page(list: String, type: MediaType, offset: Int, limit: Int): List<JSONObject> {
        val data = get("/api/v1/public/catalog/$list?type=${type.db}&limit=$limit&offset=$offset")
        val items = JSONObject(data.decodeToString()).getJSONArray("items")
        return (0 until minOf(limit, items.length())).mapNotNull { i ->
            val t = items.getJSONObject(i)
            t.takeIf { it.optString("meta_source") == "tmdb" && it.optString("type") == type.db && it.optLong("tmdbid") in 1..Int.MAX_VALUE.toLong() }
        }
    }

    open fun search(query: String) = releases(get("/api?t=search&q=" + URLEncoder.encode(query, "UTF-8") + "&limit=100"))

    open fun files(type: MediaType, id: Long): List<Release> {
        val mode = if (type == MediaType.MOVIE) "movie" else "tvsearch"
        val result = mutableListOf<Release>()
        var offset = 0
        while (offset < 5000) {
            val page = releases(get("/api?t=$mode&tmdbid=$id&limit=100&offset=$offset"))
            if (page.isEmpty() || result.lastOrNull()?.id == page.last().id) break
            result += page
            if (page.size < 100) break
            offset += page.size
        }
        return result.filter { it.type == type && it.tmdb == id }.distinctBy { it.id }
    }

    /** The videos of a release. Its NZB is kept in [store]: an indexer may count each download, so two at once ask only once. */
    fun videos(store: KeptStore, id: String): List<NzbFile> {
        require(identifier.matches(id))
        return NZB_LOCKS.withKey(id) {
            store.get(KeptStore.NZBS, "$base/$id") { it.inputStream() }?.buffered()?.use(::parseNzb) ?: download(store, id)
        }
    }

    private fun download(store: KeptStore, id: String): List<NzbFile> {
        val tmp = File.createTempFile("replayer", ".nzb")
        try {
            val status = tmp.outputStream().buffered().use {
                httpRequest("$base/api?t=get&id=$id", it, MAX_NZB_BYTES.toLong(), headers, keyed = true)
            }
            if (noted(status) != 200) throw IOException("NZB unavailable")
            val videos = tmp.inputStream().buffered().use(::parseNzb)
            store.put(KeptStore.NZBS, "$base/$id", tmp.length()) { out -> tmp.inputStream().use { it.copyTo(out) } }
            return videos
        } finally { tmp.delete() }
    }
}

private val NZB_LOCKS = com.nubusoft.replayer.data.KeyLocks()

internal data class Release(val id: String, val name: String, val type: MediaType?, val tmdb: Long?, val attrs: Map<String, String>) {
    fun source(index: Int): Source {
        fun number(key: String) = attrs[key]?.trimStart('S','E')?.toIntOrNull()
        val threeD = isThreeD(name)
        val sound = SourceInfo.audio(attrs["audio"].orEmpty())
        // Its catalog names the format and never says Atmos, which the name does.
        val atmos = sound.atmos || name.contains("atmos", true)
        return Source(-1L - index, "origin:$id", Quality.of(attrs["resolution"].orEmpty()), hdr = false, remux = name.contains("remux", true),
            attrs["language"].orEmpty().split(',').mapNotNull {
                when (it.trim().lowercase()) { "spa" -> "es"; "eng" -> "en"; "fra", "fre" -> "fr"; "ita" -> "it"; "deu", "ger" -> "de"; else -> it.takeIf { code -> code.length == 2 } }
            }, SourceInfo.withAtmos(sound.codecs, atmos), atmos,
            attrs["size"]?.toLongOrNull() ?: 0, videoCodec = attrs["video"],
            season = number("season"), episode = number("episode"), playable = !threeD, threeD = threeD, name = name).filledFrom(factsIn(name))
    }
}

/** "3D" alone may be the title, and SBS alone a television channel. In two steps: as one expression it would go through the rest of the text again for each `3D` in it. */
internal fun isThreeD(text: String) = text.lineSequence().any { line -> THREE_D.find(line)?.let { PACKED.find(line, it.range.last + 1) } != null }
private val THREE_D = Regex("""\b3D\b""", RegexOption.IGNORE_CASE)
private val PACKED = Regex("""\b(H|HALF|F|FULL)?[-. ]?(SBS|OU|TAB)\b""", RegexOption.IGNORE_CASE)

internal fun releases(bytes: ByteArray): List<Release> {
    val xml = bytes.decodeToString(throwOnInvalidSequence = true)
    require("<!DOCTYPE" !in xml && "<!ENTITY" !in xml && '\u0000' !in xml)
    val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw IOException("External entity") }
    val doc = builder.parse(org.xml.sax.InputSource(xml.reader()))
    val items = doc.getElementsByTagName("item")
    return (0 until minOf(100, items.length)).mapNotNull { i ->
        val item = items.item(i) as Element
        fun text(key: String) = item.getElementsByTagName(key).item(0)?.textContent.orEmpty().trim()
        val id = text("guid")
        if (!identifier.matches(id)) return@mapNotNull null
        val nodes = item.getElementsByTagNameNS("*", "attr")
        val attrs = mutableMapOf<String, String>()
        for (j in 0 until nodes.length) {
            val a = nodes.item(j) as Element
            attrs[a.getAttribute("name")] = a.getAttribute("value").take(512)
        }
        val type = when (attrs["category"]?.firstOrNull()) { '2' -> MediaType.MOVIE; '5' -> MediaType.SERIES; else -> null }
        val tmdb = attrs["tmdbid"]?.toLongOrNull()?.takeIf { it in 1..Int.MAX_VALUE.toLong() && attrs["metasource"] == "tmdb" }
        Release(id, text("title").take(512), type, tmdb, attrs)
    }
}

internal fun matchingVideos(files: List<NzbFile>, season: Int?, episode: Int?): List<NzbFile> {
    if (season == null || episode == null) return files
    val token = Regex("""(?i)(?:^|[^a-z0-9])(?:s(\d{1,3})[ ._-]*e|(\d{1,3})x)(\d{1,4})(?!\d)""")
    val matches = files.groupBy { f ->
        val hit = token.find(f.filename)?.groupValues ?: return@groupBy null
        hit[1].ifEmpty { hit[2] }.toInt() == season && hit[3].toInt() == episode
    }
    return matches[true] ?: matches[null].orEmpty()
}
