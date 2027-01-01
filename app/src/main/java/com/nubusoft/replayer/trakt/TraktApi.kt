// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.BuildConfig
import com.nubusoft.replayer.net.HttpReply
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant

/**
 * The id that this build goes by at Trakt, or "" and then it has no Trakt at all (standard B993, F182). It is public: there is no secret.
 * A development build goes by the Development app's, and a released one by the Production app's. Whoever publishes an app made from this source puts one of their own, or none.
 */
internal fun traktClientId(applicationId: String) =
    if (applicationId.endsWith(".dev")) "ZVDfUdXL1nClKmT379sVIaHyctfaovf5J1-vJwxcv1g" else "kVnyiRPKuK7QzM_awDw7f-7BbOV1pcRsLLDdfsxGRpo"
internal val TRAKT_CLIENT_ID = traktClientId(BuildConfig.APPLICATION_ID)

/** What can go wrong with Trakt, as Settings tells it; in small letters, as the phone page has it (standard F190). */
enum class TraktProblem {
    NETWORK, RESPONSE,
    /** 429: wait and try again. */
    RATE,
    /** 420: the account is full (watchlist size). Trying again does not help. */
    FULL,
    /** The authorisation is gone: the user has to link again. */
    LOST,
    /** 401/403/423: Trakt refuses this app or this account. */
    REFUSED,
    DENIED, EXPIRED,
    /** Unlinked here, but Trakt could not be told. */
    NOT_REVOKED,
    ;

    val id get() = name.lowercase()
}

/** [status] is 0 without an answer, and [error] is Trakt's own name for it, if it gave one. The message never holds a token or a URL. */
class TraktException(val problem: TraktProblem, val status: Int = 0, val retryAfterSec: Long? = null, val error: String? = null) : IOException("trakt: $problem $status") {
    companion object {
        fun of(reply: HttpReply) = TraktException(
            when (reply.status) {
                420 -> TraktProblem.FULL
                429 -> TraktProblem.RATE
                401, 403, 423 -> TraktProblem.REFUSED
                in 500..599 -> TraktProblem.NETWORK
                else -> TraktProblem.RESPONSE
            },
            reply.status, reply.header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(0, 86_400), errorName(reply),
        )
    }
}

/** One HTTP exchange: net/Http.kt in the app, a fake in tests. Throws IOException without an answer. */
fun interface TraktHttp {
    fun send(method: String, url: String, headers: Map<String, String>, json: String?): HttpReply
}

/** Response headers [TraktHttp] must keep. */
val TRAKT_HEADERS = listOf("Retry-After", "X-Pagination-Page-Count", "X-Pagination-Item-Count")

/** A title as Trakt names it, for one that nobody here knows. */
data class RemoteTitle(val title: String, val year: Int?)

/** One of the watchlist, and when it was added. */
data class RemoteListed(val at: Instant, val title: RemoteTitle)

/** A stopped film or episode on Trakt: a percentage, no position. [id] removes it. [title] is the film's or the series'. */
data class RemotePoint(val percent: Double, val at: Instant, val id: Long, val runtimeMin: Int?, val title: RemoteTitle)

/** The Trakt calls Replayer makes. Blocking. Titles are keyed as in [com.nubusoft.replayer.data.Library], by TMDB id. */
class TraktApi(
    private val clientId: String,
    private val userAgent: String,
    private val http: TraktHttp,
    store: TokenStore,
    now: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    val auth = TraktAuth(clientId, store, { path, body -> exchange("POST", AUTH + path, null, body) }, now)
    private var lastWrite: Long? = null

    private fun exchange(method: String, url: String, token: String?, body: JSONObject?): HttpReply {
        val headers = buildMap {
            put("Content-Type", "application/json")
            put("User-Agent", userAgent)
            put("trakt-api-version", "2")
            put("trakt-api-key", clientId)
            if (token != null) put("Authorization", "Bearer $token")
        }
        return try {
            http.send(method, url, headers, body?.toString())
        } catch (e: TraktException) {
            throw e
        } catch (e: IOException) {
            throw TraktException(TraktProblem.NETWORK)
        }
    }

    /** With the account's token; a 401 refreshes it and tries once more. */
    private fun authorized(method: String, path: String, body: JSONObject? = null): HttpReply {
        fun once(token: String): HttpReply {
            if (method != "GET") {
                lastWrite?.let { sleep((it + WRITE_GAP_MS - monotonicMs()).coerceAtLeast(0)) }
                lastWrite = monotonicMs()
            }
            return exchange(method, API + path, token, body)
        }
        val token = auth.access()
        val reply = once(token)
        return if (reply.status == 401) once(auth.access(rejected = token)) else reply
    }

    /** A write; any status is returned, for the queue to judge. */
    fun post(path: String, body: JSONObject): HttpReply = authorized("POST", path, body)
    fun delete(path: String): HttpReply = authorized("DELETE", path)

    /** When each kind of thing last changed on Trakt, compared as text with the last sync's. */
    fun activities(): Map<String, String> {
        val reply = authorized("GET", "/sync/last_activities")
        if (reply.status != 200) throw TraktException.of(reply)
        return parsing {
            val o = JSONObject(String(reply.body))
            ACTIVITIES.associateWith { path ->
                val (group, field) = path.split('.')
                o.getJSONObject(group).getString(field)
            }
        }
    }

    /**
     * Every page of a list, or an exception: a list that may be incomplete must never look like removals. Checked
     * against Trakt's own count; an empty list only counts when Trakt says zero.
     */
    private fun list(path: String, query: String = ""): List<JSONObject> {
        val items = ArrayList<JSONObject>()
        var page = 1
        while (page <= MAX_PAGES) {
            val reply = authorized("GET", "$path?page=$page&limit=$PAGE_SIZE$query")
            if (reply.status != 200) throw TraktException.of(reply)
            val rows = parsing { JSONArray(String(reply.body)).let { a -> List(a.length()) { a.getJSONObject(it) } } }
            items += rows
            val pages = reply.header("X-Pagination-Page-Count")?.trim()?.toIntOrNull()
            val total = reply.header("X-Pagination-Item-Count")?.trim()?.toIntOrNull()
            if (rows.isEmpty() || (pages != null && page >= pages)) {
                if (total != items.size && (total != null || items.isEmpty())) throw TraktException(TraktProblem.RESPONSE)
                return items
            }
            page++
        }
        throw TraktException(TraktProblem.RESPONSE)
    }

    fun watchedMovies(): Map<String, Instant> = collect(list("/sync/watched/movies")) { row, put ->
        tmdb(row, "movie")?.let { put(movieKey(it), date(row, "last_watched_at")) }
    }

    /** `extended=progress` brings the seasons, which are left out by default since July 2026. */
    fun watchedEpisodes(): Map<String, Instant> = collect(list("/sync/watched/shows", "&extended=progress")) { row, put ->
        val show = tmdb(row, "show")
        for (s in row.getJSONArray("seasons").objects()) for (e in s.getJSONArray("episodes").objects()) {
            val (season, episode) = s.getInt("number") to e.getInt("number")
            if (show != null) put(episodeKey(show, season, episode), date(e, "last_watched_at"))
        }
    }

    /** The watchlist's films and series, by [listKey]. */
    fun watchlist(): Map<String, RemoteListed> = listOf("movie", "show").flatMap { type ->
        parsing {
            list("/sync/watchlist/${type}s/added/asc").mapNotNull { row ->
                tmdb(row, type)?.let { listKey(if (type == "movie") "movie" else "series", it) to RemoteListed(Instant.parse(row.getString("listed_at")), title(row.getJSONObject(type))) }
            }
        }
    }.toMap()

    /** `extended=full` for the runtime: Trakt has no position, only a percentage. */
    fun playback(): Map<String, RemotePoint> = parsing {
        val out = HashMap<String, RemotePoint>()
        for (row in list("/sync/playback", "&extended=full")) {
            val movie = row.getString("type") == "movie"
            val id = tmdb(row, if (movie) "movie" else "show")
            val shown = row.getJSONObject(if (movie) "movie" else "show")
            val item = if (movie) shown else row.getJSONObject("episode")
            val key = if (movie) id?.let(::movieKey) else item.getInt("season").let { s -> item.getInt("number").let { n -> id?.let { episodeKey(it, s, n) } } }
            val point = RemotePoint(
                row.getDouble("progress").also { require(it in 0.0..100.0) }, Instant.parse(row.getString("paused_at")), row.getLong("id"),
                item.optInt("runtime").takeIf { it > 0 }, title(shown),
            )
            if (key != null && out[key].let { it == null || it.at < point.at }) out[key] = point
        }
        out
    }

    /** How many more titles the watchlist takes: what the account may have, less all that is in it, seasons and the like too. */
    fun watchlistRoom(): Int {
        val settings = authorized("GET", "/users/settings")
        if (settings.status != 200) throw TraktException.of(settings)
        val limit = parsing { JSONObject(String(settings.body)).getJSONObject("limits").getJSONObject("watchlist").getInt("item_count") }
        val list = authorized("GET", "/sync/watchlist?page=1&limit=1")
        if (list.status != 200) throw TraktException.of(list)
        val count = list.header("X-Pagination-Item-Count")?.trim()?.toIntOrNull() ?: throw TraktException(TraktProblem.RESPONSE)
        return (limit - count).coerceAtLeast(0)
    }

    /** Trakt's own id of a series, by its TMDB id, or null: it doesn't have it. */
    fun showId(tmdbId: Long): Long? {
        val reply = authorized("GET", "/search/tmdb/$tmdbId?type=show")
        if (reply.status == 404) return null
        if (reply.status != 200) throw TraktException.of(reply)
        return parsing {
            JSONArray(String(reply.body)).objects().firstOrNull { it.optString("type") == "show" && tmdb(it, "show") == tmdbId }
                ?.getJSONObject("show")?.getJSONObject("ids")?.getLong("trakt")?.also { require(it > 0) }
        }
    }

    /** Trakt's own id of an episode of the series [show], which is Trakt's too. */
    fun episodeId(show: Long, season: Int, episode: Int): Long? {
        val reply = authorized("GET", "/shows/$show/seasons/$season/episodes/$episode")
        if (reply.status == 404) return null
        if (reply.status != 200) throw TraktException.of(reply)
        return parsing { JSONObject(String(reply.body)).getJSONObject("ids").getLong("trakt").also { require(it > 0) } }
    }

    private fun collect(rows: List<JSONObject>, each: (JSONObject, (String, Instant) -> Unit) -> Unit): Map<String, Instant> = parsing {
        val out = HashMap<String, Instant>()
        rows.forEach { row -> each(row) { key, at -> out.merge(key, at) { a, b -> maxOf(a, b) } } }
        out
    }

    companion object {
        private const val AUTH = "https://auth.trakt.tv"
        private const val API = "https://api.trakt.tv"

        /** The usual maximum; Trakt applies a lower one where it has one (100 for the seasons) and says so. */
        private const val PAGE_SIZE = 250
        private const val MAX_PAGES = 500

        /** One authenticated write per second is the limit. */
        private const val WRITE_GAP_MS = 1_100L

        const val MOVIES_WATCHED = "movies.watched_at"
        const val EPISODES_WATCHED = "episodes.watched_at"
        const val MOVIES_PAUSED = "movies.paused_at"
        const val EPISODES_PAUSED = "episodes.paused_at"
        const val WATCHLIST = "watchlist.updated_at"
        private val ACTIVITIES = listOf(MOVIES_WATCHED, EPISODES_WATCHED, MOVIES_PAUSED, EPISODES_PAUSED, WATCHLIST)

        fun movieKey(tmdbId: Long) = "m:$tmdbId"
        fun episodeKey(show: Long, season: Int, episode: Int) = "s:$show:$season:$episode"
        fun listKey(type: String, tmdbId: Long) = "$type:$tmdbId"

        /** Null when Trakt has no TMDB id for it: Replayer can't tell which title it is. A missing object is malformed. */
        private fun tmdb(row: JSONObject, name: String): Long? = row.getJSONObject(name).getJSONObject("ids").optLong("tmdb").takeIf { it > 0 }

        private fun title(o: JSONObject) = RemoteTitle(o.optString("title").take(MAX_TITLE), if (o.isNull("year")) null else o.optInt("year").takeIf { it > 0 })
        private const val MAX_TITLE = 300

        /** Trakt allows plays without a date. */
        private fun date(o: JSONObject, name: String): Instant = if (o.isNull(name)) Instant.EPOCH else Instant.parse(o.getString(name))

        private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

        private inline fun <T> parsing(block: () -> T): T = try {
            block()
        } catch (e: IOException) {
            throw e
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) { // JSONException (checked on Android), DateTimeParseException, a failed require
            throw TraktException(TraktProblem.RESPONSE)
        }
    }
}
