// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.catalog.SourceInfo
import com.nubusoft.replayer.catalog.TmdbImages
import com.nubusoft.replayer.network.factsIn
import com.nubusoft.replayer.network.namedFacts
import com.nubusoft.replayer.player.stereoIn
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Reading what an addon answers (standard F162 to F172): nothing of it is trusted, and an entry that isn't valid is left out alone. */

/** The object that [body] holds, or null. The mark that some servers begin with is no part of it. */
internal fun jsonOf(body: ByteArray): JSONObject? {
    val text = body.decodeToString().removePrefix("\uFEFF")
    if (!isStrictJson(text)) return null
    return try {
        JSONObject(text)
    } catch (_: JSONException) {
        null
    } catch (_: StackOverflowError) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

/** Only what is text and says something. */
internal fun JSONObject.text(name: String) = (opt(name) as? String)?.takeIf { it.isNotBlank() }
/** Cut before anything looks for something in it (F175). */
private fun JSONObject.text(name: String, most: Int) = text(name)?.cut(most)
private fun String.cut(most: Int) = take(most).let { if (length > most && it.last().isHighSurrogate()) it.dropLast(1) else it }
internal fun JSONArray.objects(most: Int = Int.MAX_VALUE) = (0 until minOf(length(), most)).mapNotNull(::optJSONObject)

/** As it is shown: in one line, without control characters nor those that turn the text around, [most] characters at most. */
internal fun String.shown(most: Int): String {
    val clean = map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }.filterNot { it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
        .joinToString("").replace(Regex(" +"), " ").trim()
    return if (clean.codePointCount(0, clean.length) <= most) clean else clean.substring(0, clean.offsetByCodePoints(0, most))
}

private fun JSONObject.whole(name: String, among: IntRange) = (opt(name) as? Number)?.toDouble()?.takeIf { it % 1 == 0.0 && it >= among.first && it <= among.last }?.toInt()

/** How a title is known: by TMDB's id, by IMDb's, or by both; by neither, if its id is the addon's own (F166). */
internal data class TitleId(val tmdb: Long?, val imdb: String?) {
    val isOwn get() = tmdb == null && imdb == null
}

private val IMDB = Regex("tt\\d{1,10}")
internal fun isImdb(id: String) = IMDB.matches(id)
private val TMDB = Regex("tmdb:(\\d{1,10})")

private val DIGITS = Regex("[0-9]{1,10}")
/** Databases of anime: their entries are seasons, of which several would become one title. */
private val SEASONS = listOf("mal:", "kitsu:", "anilist:", "anidb:")

/** Null: there is none that can be used. */
internal fun idsOf(item: JSONObject): TitleId? {
    val id = item.text("id") ?: return null
    fun valid(n: Long?) = n?.takeIf { it in 1..Int.MAX_VALUE.toLong() }
    fun given(field: String) = valid(item.whole(field, 1..Int.MAX_VALUE)?.toLong() ?: item.text(field)?.takeIf(DIGITS::matches)?.toLong())
    fun by(imdb: String) = TitleId(given("moviedb_id") ?: given("_tmdbId"), imdb)
    if (IMDB.matches(id)) return by(id)
    valid(TMDB.matchEntire(id)?.groupValues?.get(1)?.toLong())?.let { return TitleId(it, null) }
    if (id.length > Manifest.ID) return null
    return item.text("imdb_id")?.takeIf { isImdb(it) && SEASONS.none(id::startsWith) }?.let(::by) ?: TitleId(null, null)
}

/** One title of a list, or what an addon says of one (F167). */
internal data class AddonTitle(
    /** [own]: its id as the addon writes it, which it is asked by. */
    val type: MediaType, val own: String, val id: TitleId, val name: String, val year: Int?, val overview: String, val rating: Double?,
    /** TMDB's own paths: no other picture is asked for (F115). */
    val poster: String?, val backdrop: String?, val released: String?, val minutes: Int?, val videos: List<AddonVideo>,
    /** As the addon writes them: what is TMDB's among them is for whoever asks ([com.nubusoft.replayer.catalog.genreNamed]). */
    val genres: List<String> = emptyList(),
    val directors: List<String> = emptyList(), val cast: List<String> = emptyList(),
) {
    /** The one it is looked for by, when its id tells nothing. */
    val outYear get() = year ?: released?.take(4)?.toInt()
}

/** As [titleOf] reads it, without what nothing is done with. */
internal fun AddonTitle.toJson(): JSONObject = JSONObject().put("type", type.db).put("id", own).put("moviedb_id", id.tmdb).put("imdb_id", id.imdb).put("name", name).put("releaseInfo", year?.toString())
    .put("description", overview).put("imdbRating", rating).put("poster", poster?.let(::pictured)).put("background", backdrop?.let(::pictured)).put("released", released).put("runtime", minutes).put("genres", JSONArray(genres))
    .put("director", JSONArray(directors)).put("cast", JSONArray(cast))
    .put("videos", JSONArray(videos.map { JSONObject().put("id", it.id).put("season", it.season).put("episode", it.episode).put("title", it.title).put("released", it.released) }))

/** An episode that an addon lists. [id]: what its files are asked by. */
internal data class AddonVideo(val id: String, val season: Int, val episode: Int, val title: String, val released: String?)

private val PICTURE = Regex("https://image\\.tmdb\\.org/t/p/[A-Za-z0-9_]{1,40}(/[^/?#]+)")
private fun picture(address: String?) = address?.let { PICTURE.matchEntire(it) }?.groupValues?.get(1)?.takeIf { TmdbImages.poster(it) != null }

private fun pictured(path: String) = "https://image.tmdb.org/t/p/original$path"

/** The day that something came out, `YYYY-MM-DD`. */
private fun day(text: String?) = text?.take(10)?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }

internal const val PAGE_TITLES = 500
private const val EPISODES = 5000
private const val OVERVIEW = 4000
/** Of a text that something is looked for in. */
internal const val ANALYSED = 1000
private const val TITLE = 300
private const val LINKED = 200
private const val GENRE = 60
private const val GENRES = 30
private const val NAME = 100
private const val NAMES = 10

private fun ratingOf(text: String) = text.trim().toDoubleOrNull()?.takeIf { it > 0 && it <= 10 }

/** The texts of a list, or one alone. */
private fun textsOf(value: Any?): List<String> = when (value) {
    is String -> listOf(value)
    is JSONArray -> (0 until minOf(value.length(), LINKED)).mapNotNull { value.opt(it) as? String }
    else -> emptyList()
}.map { it.take(ANALYSED) }.filter { it.isNotBlank() }

/** Null if [item] isn't a title of [type] that can be known here. */
internal fun titleOf(item: JSONObject, type: MediaType): AddonTitle? {
    if (item.text("type") != type.db) return null
    val name = item.text("name", ANALYSED)?.shown(TITLE)?.ifEmpty { null } ?: return null
    val id = idsOf(item) ?: return null
    fun said(field: String) = when (val v = item.opt(field)) { is String -> v.take(ANALYSED); is Number -> v.toString(); else -> "" }
    // What they say alone: where they lead to is neither read nor opened.
    val links = item.optJSONArray("links")?.objects(LINKED).orEmpty().mapNotNull { l -> l.text("category", ANALYSED)?.let { c -> l.text("name", ANALYSED)?.let { c to it } } }
    fun names(field: String, category: String) = (textsOf(item.opt(field)) + links.filter { it.first.equals(category, ignoreCase = true) }.map { it.second })
        .map { it.shown(NAME) }.filter { it.isNotEmpty() }.distinct().take(NAMES)
    return AddonTitle(
        type, item.text("id")!!, id, name,
        Regex("(?<!\\d)\\d{4}(?!\\d)").find(said("releaseInfo"))?.value?.toInt()?.takeIf { it > 0 },
        item.text("description", OVERVIEW)?.shown(OVERVIEW).orEmpty(), ratingOf(said("imdbRating")) ?: links.firstOrNull { it.first.equals("imdb", ignoreCase = true) }?.let { ratingOf(it.second.replace(',', '.')) },
        picture(item.text("poster")), picture(item.text("background")), day(item.text("released")),
        Regex("\\d+").find(said("runtime"))?.value?.toIntOrNull()?.takeIf { it in 1..6000 },
        item.optJSONArray("videos")?.objects(EPISODES).orEmpty().mapNotNull { v ->
            AddonVideo(
                v.text("id")?.takeIf { it.length <= Manifest.ID } ?: return@mapNotNull null,
                v.whole("season", 0..9999) ?: return@mapNotNull null, v.whole("episode", 0..99999) ?: return@mapNotNull null,
                v.text("title", ANALYSED)?.shown(TITLE).orEmpty(), day(v.text("released")),
            )
        }.distinctBy { it.season to it.episode },
        (textsOf(item.opt("genres") ?: item.opt("genre")) + links.filter { it.first.equals("Genres", ignoreCase = true) }.map { it.second }).map { it.shown(GENRE) }.distinct().take(GENRES),
        names("director", "Directors"), names("cast", "Cast"),
    )
}

/** One page of a list: [received] says where the next one begins, whatever was left out of this one. Null: it isn't one. */
internal class AddonPage(val titles: List<AddonTitle>, val received: Int)
internal fun pageOf(body: ByteArray, type: MediaType): AddonPage? {
    val items = jsonOf(body)?.optJSONArray("metas") ?: return null
    return AddonPage(items.objects(PAGE_TITLES).mapNotNull { titleOf(it, type) }, items.length())
}

/** A file that an addon has for a title (F168). [url] and [headers] are secrets: they can hold keys. */
class AddonFile internal constructor(val source: Source, val filename: String?, val url: String, val headers: Map<String, String>) {
    override fun toString() = "AddonFile(${source.uri})"
}

private const val FILES = 500
private const val LINKS = -1_000_000_000_000L
private const val URL_MOST = 8192

/** The files among `streams`, each once, or null if it isn't a list of them. [season] and [episode]: what they were asked for. */
internal fun filesOf(body: ByteArray, addon: String, season: Int?, episode: Int?): List<AddonFile>? {
    val entries = jsonOf(body)?.optJSONArray("streams") ?: return null
    return entries.objects(FILES).mapNotNull { fileOf(it, addon, season, episode) }.distinctBy { it.source.uri }
}

private fun fileOf(entry: JSONObject, addon: String, season: Int?, episode: Int?): AddonFile? {
    val url = entry.text("url")?.trim()?.takeIf { u ->
        u.length <= URL_MOST && u.all { it in '!'..'~' } && runCatching { URI(u) }.getOrNull()?.let { it.scheme?.lowercase() in setOf("https", "http") && !it.host.isNullOrEmpty() } == true
    } ?: return null
    val hints = entry.optJSONObject("behaviorHints")
    val headers = if (hints?.has("proxyHeaders") == true) headersOf(hints.optJSONObject("proxyHeaders")) ?: return null else emptyMap()
    val filename = hints?.text("filename")
    val size = (hints?.opt("videoSize") as? Number)?.toDouble()?.takeIf { it >= 1 && it < 1e15 }?.toLong()
    val name = entry.text("name", ANALYSED)
    val texts = listOfNotNull(filename?.cut(ANALYSED), name, (entry.text("description", ANALYSED) ?: entry.text("title", ANALYSED))?.let(::withoutTitle))
    // The file's name first, and each of the others for what is still unknown.
    val facts = texts.mapIndexed { i, text -> if (i == 0 && filename != null) namedFacts(text) else factsIn(text) }
    val atmos = facts.any { it.atmos }
    val stereo = texts.firstNotNullOfOrNull(::stereoIn)
    val uri = "addon:$addon/" + hash(if (filename != null && size != null) "$filename\n$size" else url)
    return AddonFile(
        Source(
            // Below those of the user's servers, each its own: the lists on screen go by it.
            LINKS - hash(uri).take(12).toLong(16), uri, facts.firstOrNull { it.quality != Quality.UNKNOWN }?.quality ?: Quality.UNKNOWN,
            facts.any { it.hdr }, facts.any { it.remux }, texts.flatMap(SourceInfo::namedLanguages).distinct(),
            SourceInfo.withAtmos(facts.firstOrNull { it.audio.isNotEmpty() }?.audio.orEmpty(), atmos), atmos, size ?: 0,
            season = season, episode = episode, threeD = stereo != null, stereo = stereo, secure = url.startsWith("https://", ignoreCase = true),
            service = serviceOf(hints, name.orEmpty()), ready = hints?.opt("cached") != false && !FETCHES_FIRST.containsMatchIn(name.orEmpty()),
        ),
        filename?.cut(ANALYSED)?.shown(TITLE), url, headers,
    )
}

internal fun knownService(name: String?) = SERVICES.values.firstOrNull { it == name }

private val SERVICES = mapOf(
    "realdebrid" to "Real-Debrid", "alldebrid" to "AllDebrid", "torbox" to "TorBox", "premiumize" to "Premiumize", "debridlink" to "Debrid-Link",
    "offcloud" to "Offcloud", "easynews" to "Easynews", "putio" to "put.io",
)
private val CODES = mapOf("RD" to "realdebrid", "AD" to "alldebrid", "TB" to "torbox", "PM" to "premiumize", "DL" to "debridlink", "OC" to "offcloud", "EN" to "easynews")
/** The line that some addons give the film's name in, whose words say nothing of the file: one called "Atmos" has none for that. */
private fun withoutTitle(description: String) = description.lineSequence().filterNot { it.trimStart().startsWith("🎬") }.joinToString("\n")

/** Each as a word, whatever spaces, `-` and `_` it is written with, and `put.io` as it writes itself. */
private val WRITTEN = SERVICES.keys.associateWith { Regex("(?<![\\p{L}\\p{N}])${it.toList().joinToString(if (it == "putio") "[\\s._-]*" else "[\\s_-]*")}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) }
// Elsewhere than in brackets, `EN` is a language.
private val CODE = Regex("\\[(${CODES.keys.joinToString("|")})(?:\\+| download)?]|(?<![^\\s\\[])(?<![Ww][Ee][Bb] )(${(CODES.keys - "EN").joinToString("|")})(?![^\\s\\]])")
private val FETCHES_FIRST = Regex("⏳|\\[(?:${CODES.keys.joinToString("|")}) download]")

/** The service that serves a file, in any of the ways that addons say it, the first of them in its name (F168). `WEB-DL` is none. */
private fun serviceOf(hints: JSONObject?, name: String): String? {
    SERVICES[hints?.text("service", ANALYSED)?.lowercase(Locale.ROOT)?.replace(Regex("[\\s_-]|(?<=put)\\.(?=io)"), "")]?.let { return it }
    val said = WRITTEN.mapNotNull { (id, written) -> written.find(name)?.let { it.range.first to id } } + listOfNotNull(CODE.find(name)?.let { it.range.first to CODES[it.groupValues[1] + it.groupValues[2]] })
    return SERVICES[said.minByOrNull { it.first }?.second]
}

private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

private val TOKEN = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
/** Those that say how to carry a request, which only whoever makes it can say. */
private val OURS = setOf("host", "connection", "keep-alive", "te", "trailer", "transfer-encoding", "upgrade", "range", "accept-encoding", "expect")
private val OURS_BEGIN = listOf("proxy-", "sec-", "content-", "if-")

/** What goes with every request for a file (F172). Null: they can't be sent, so neither can the file be asked for. */
internal fun headersOf(proxy: JSONObject?): Map<String, String>? {
    if (proxy == null) return null
    if (!proxy.has("request")) return emptyMap()
    val request = proxy.optJSONObject("request") ?: return null
    val names = request.keys().asSequence().toList()
    if (names.size > 16 || names.distinctBy { it.lowercase() }.size < names.size) return null
    val all = names.associateWith { name -> (request.opt(name) as? String)?.takeIf { v -> TOKEN.matches(name) && v.length <= 1024 && v.all { it in ' '..'~' } } ?: return null }
    if (all.entries.sumOf { it.key.length + it.value.length } > 4096) return null
    return all.filterKeys { name -> name.lowercase().let { n -> n !in OURS && OURS_BEGIN.none(n::startsWith) } }
}
