// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import com.nubusoft.replayer.catalog.MediaType
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.math.abs

/** What is kept of a title that TMDB knows. */
data class FoundTitle(
    val type: MediaType, val id: Long, val title: String, val original: String, val date: String?, val poster: String?, val backdrop: String?,
    val rating: Double?, val popularity: Double, val overview: String,
    /** TMDB's ids, which only its search says. */
    val genres: List<Int> = emptyList(),
) {
    val year get() = date?.take(4)?.toIntOrNull()
}

/**
 * Which title of TMDB a file is of (F140). [ask] gets a path of its API: null when there is no such thing, and it throws when there
 * is no answer. [language]: the app's; what isn't found by its title there is looked for by the English one.
 */
class TitleSearch(private val language: String, private val ask: (path: String) -> JSONObject?) {
    /** What the answer is kept by. */
    fun keyOf(n: Named) = if (n.id != null) "${n.type.db}#${n.id}" else "${n.type.db}|${folded(n.title)}|${n.year ?: ""}"

    /** Null: none is it. Blocking. */
    fun find(n: Named): FoundTitle? {
        val kind = if (n.type == MediaType.SERIES) "tv" else "movie"
        if (n.id != null) return ask("$kind/${n.id}?language=$language")?.let { read(n.type, it) }?.takeIf { it.id == n.id }
        val query = "search/$kind?query=" + URLEncoder.encode(n.title, "UTF-8") + (if (n.type == MediaType.MOVIE && n.year != null) "&year=${n.year}" else "") + "&language="
        val here = results(n.type, ask(query + language))
        val same = here.filter { it.isOne(n) }
        if (same.isNotEmpty() || language == ENGLISH) return same.pick(n)
        val id = results(n.type, ask(query + ENGLISH)).filter { it.isOne(n) }.pick(n) ?: return null
        return here.firstOrNull { it.id == id.id } ?: id
    }

    /** The first, but of a film without its year the only one: of several, any would be a guess. */
    private fun List<FoundTitle>.pick(n: Named) = if (n.type == MediaType.MOVIE && n.year == null) distinctBy { it.id }.singleOrNull() else firstOrNull()

    private fun FoundTitle.isOne(n: Named) = folded(n.title).let { it.isNotEmpty() && (folded(title) == it || folded(original) == it) } &&
        (n.type == MediaType.SERIES || n.year == null || year?.let { abs(it - n.year) <= 1 } == true)

    /** The first page of what TMDB has for [words] (standard B358). Blocking. */
    fun page(type: MediaType, words: String): List<FoundTitle> =
        results(type, ask("search/${if (type == MediaType.SERIES) "tv" else "movie"}?query=" + URLEncoder.encode(words, "UTF-8") + "&language=$language"))

    private fun results(type: MediaType, answer: JSONObject?): List<FoundTitle> {
        val all = answer?.optJSONArray("results") ?: return emptyList()
        return (0 until all.length()).mapNotNull { i -> all.optJSONObject(i)?.let { read(type, it) } }
    }

    private fun read(type: MediaType, o: JSONObject): FoundTitle? {
        fun text(vararg names: String) = names.firstNotNullOfOrNull { k -> if (o.isNull(k)) null else o.optString(k).ifBlank { null } }?.take(MOST_TEXT)
        fun number(name: String) = o.optDouble(name).takeIf { it.isFinite() && it > 0 }
        return FoundTitle(
            type, o.optLong("id").takeIf { it in 1..Int.MAX_VALUE } ?: return null, text("title", "name") ?: return null, text("original_title", "original_name").orEmpty(),
            text("release_date", "first_air_date")?.takeIf { DATE.matches(it) }, text("poster_path"), text("backdrop_path"), number("vote_average"), number("popularity") ?: 0.0, text("overview").orEmpty(),
            o.optJSONArray("genre_ids")?.let { ids -> (0 until ids.length()).map(ids::optInt) }.orEmpty(),
        )
    }

    private companion object {
        const val ENGLISH = "en-US"
        const val MOST_TEXT = 4_000
        val DATE = Regex("""\d{4}-\d\d-\d\d""")
    }
}
