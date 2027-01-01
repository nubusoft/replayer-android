// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.net.HttpReply
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant

/** An in-memory Trakt with the shapes of its published contracts: enough to check what ends up on it. */
class FakeTrakt(private val clock: Clock) : TraktHttp {
    class Clock(var now: Instant = Instant.parse("2026-12-20T20:00:00Z")) {
        fun forward(seconds: Long) { now = now.plusSeconds(seconds) }
    }

    data class Call(val method: String, val path: String, val body: JSONObject?, val headers: Map<String, String>)

    val calls = ArrayList<Call>()
    val plays = ArrayList<Pair<String, Instant>>()
    val watchlist = LinkedHashMap<String, Instant>()
    val playback = LinkedHashMap<String, RemotePoint>()
    var access = "access-1"
    var refresh = "refresh-1"
    var refreshes = 0
    var pageSize = 100
    /** How many titles the account's watchlist takes. */
    var room = 1000
    /** Series that it doesn't have. */
    val unknown = HashSet<Long>()
    /** Answers instead of the server when it returns something; throwing is a lost connection. */
    var before: (Call) -> HttpReply? = { null }
    /** Runs once the server has done its part; throwing loses the answer. */
    var after: (Call) -> Unit = {}
    private var version = 0L
    private val touched = HashMap<String, Long>()
    private var ids = 1L

    fun watched(key: String) = plays.filter { it.first == key }.maxOfOrNull { it.second }
    fun touch(vararg what: String) { version++; what.forEach { touched[it] = version } }
    fun play(key: String, at: Instant = clock.now) { plays += key to at; touch(if (key.startsWith("m:")) TraktApi.MOVIES_WATCHED else TraktApi.EPISODES_WATCHED) }
    fun unplay(key: String) { plays.removeAll { it.first == key }; touch(if (key.startsWith("m:")) TraktApi.MOVIES_WATCHED else TraktApi.EPISODES_WATCHED) }
    fun pause(key: String, percent: Double, at: Instant = clock.now, runtime: Int? = 100) {
        playback[key] = RemotePoint(percent, at, ids++, runtime, RemoteTitle("T", null)); touch(TraktApi.MOVIES_PAUSED, TraktApi.EPISODES_PAUSED)
    }
    fun writes() = calls.filter { it.method != "GET" && !it.path.startsWith("/oauth") }.map { it.path }

    override fun send(method: String, url: String, headers: Map<String, String>, json: String?): HttpReply {
        val oauth = url.startsWith("https://auth.trakt.tv/")
        check(oauth || url.startsWith("https://api.trakt.tv/")) { url }
        val call = Call(method, url.removePrefix("https://auth.trakt.tv").removePrefix("https://api.trakt.tv"), json?.let(::JSONObject), headers)
        synchronized(calls) { calls += call }
        check(headers["trakt-api-key"] == "client" && headers["trakt-api-version"] == "2" && headers["User-Agent"] == "replayer-android/test")
        before(call)?.let { return it }
        val reply = if (oauth) oauth(call) else if (headers["Authorization"] != "Bearer $access") reply(401) else api(call)
        after(call)
        return reply
    }

    private fun oauth(c: Call): HttpReply = when (c.path) {
        "/oauth/token" -> if (c.body!!.getString("refresh_token") != refresh) reply(400, """{"error":"invalid_grant","error_description":"session not found"}""") else {
            refreshes++
            access = "access-r$refreshes"; refresh = "refresh-r$refreshes"
            reply(200, tokens())
        }
        "/oauth/device/code" -> reply(200, """{"device_code":"dev","user_code":"ABCD1234","verification_url":"https://auth.trakt.tv/activate","expires_in":600,"interval":5}""")
        "/oauth/device/token" -> reply(400)
        "/oauth/revoke" -> reply(200)
        else -> error(c.path)
    }

    fun tokens() = """{"access_token":"$access","refresh_token":"$refresh","token_type":"bearer","scope":"public","expires_in":604800,"created_at":1}"""

    private fun api(c: Call): HttpReply {
        val path = c.path.substringBefore('?')
        return when {
            path == "/sync/last_activities" -> reply(200, JSONObject().apply {
                fun at(k: String) = Instant.ofEpochSecond(touched[k] ?: 0).toString()
                put("movies", JSONObject().put("watched_at", at(TraktApi.MOVIES_WATCHED)).put("paused_at", at(TraktApi.MOVIES_PAUSED)))
                put("episodes", JSONObject().put("watched_at", at(TraktApi.EPISODES_WATCHED)).put("paused_at", at(TraktApi.EPISODES_PAUSED)))
                put("watchlist", JSONObject().put("updated_at", at(TraktApi.WATCHLIST)))
            }.toString())
            path == "/sync/watched/movies" -> page(c, latest("m:").map { (k, at) -> JSONObject().put("plays", 1).put("last_watched_at", at.toString()).put("movie", media(k)) })
            path == "/sync/watched/shows" -> page(c, latest("s:").groupBy { Key.of(it.first).tmdbId }.map { (_, es) ->
                JSONObject().put("show", media(es[0].first)).apply {
                    if ("extended=progress" in c.path) put("seasons", JSONArray(es.groupBy { Key.of(it.first).season }.map { (s, eps) ->
                        JSONObject().put("number", s).put("episodes", JSONArray(eps.map { (k, at) -> JSONObject().put("number", Key.of(k).episode).put("plays", 1).put("last_watched_at", at.toString()) }))
                    }))
                }
            })
            path.startsWith("/sync/watchlist/") && c.method == "GET" -> {
                val (prefix, name) = if ("/movies/" in path) "movie:" to "movie" else "series:" to "show"
                page(c, watchlist.filterKeys { it.startsWith(prefix) }.map { (k, at) ->
                    JSONObject().put("type", name).put("listed_at", at.toString()).put(name, ids(k.substringAfter(':').toLong()))
                })
            }
            path == "/sync/playback" -> page(c, playback.map { (k, p) ->
                val movie = k.startsWith("m:")
                JSONObject().put("id", p.id).put("progress", p.percent).put("paused_at", p.at.toString()).put("type", if (movie) "movie" else "episode").apply {
                    if (movie) put("movie", media(k).put("runtime", p.runtimeMin))
                    else put("show", media(k)).put("episode", JSONObject().put("season", Key.of(k).season).put("number", Key.of(k).episode).put("runtime", p.runtimeMin))
                }
            })
            path == "/sync/history" -> { items(c).forEach { (k, at) -> play(k, Instant.parse(at!!)) }; reply(200, "{}") }
            path == "/sync/history/remove" -> { items(c).forEach { (k, _) -> unplay(k) }; reply(200, "{}") }
            path == "/sync/watchlist" && c.method == "GET" -> page(c, watchlist.keys.map { JSONObject() })
            path == "/users/settings" -> reply(200, """{"limits":{"watchlist":{"item_count":$room}}}""")
            path.startsWith("/search/tmdb/") -> path.substringAfterLast('/').toLong().let { id ->
                reply(200, if (id in unknown) "[]" else JSONArray().put(JSONObject().put("type", "show").put("show", ids(id))).toString())
            }
            // An episode's own id says which one it is.
            path.startsWith("/shows/") -> path.split('/').let { p -> reply(200, """{"ids":{"trakt":${(p[2].toLong() - 1000) * 10_000 + p[4].toLong() * 100 + p[6].toLong()}}}""") }
            path == "/sync/watchlist" && watchlist.size + listed(c).count { it !in watchlist } > room -> reply(420)
            path == "/sync/watchlist" -> { listed(c).forEach { watchlist.putIfAbsent(it, clock.now) }; touch(TraktApi.WATCHLIST); reply(201, "{}") }
            path == "/sync/watchlist/remove" -> { listed(c).forEach(watchlist::remove); touch(TraktApi.WATCHLIST); reply(200, "{}") }
            path == "/scrobble/start" -> { playback.remove(scrobbled(c)); touch(TraktApi.MOVIES_PAUSED); reply(201, "{}") }
            path == "/scrobble/pause" || path == "/scrobble/stop" -> {
                val percent = c.body!!.getDouble("progress")
                val key = scrobbled(c)
                when {
                    percent < 1 -> reply(422)
                    percent < 80 -> { pause(key, percent); reply(201, "{}") }
                    path == "/scrobble/pause" -> reply(422)
                    watched(key).let { it != null && it > clock.now.minusSeconds(600) } -> reply(409, "{}")
                    else -> { playback.remove(key); play(key); reply(201, "{}") }
                }
            }
            path.startsWith("/sync/playback/") && c.method == "DELETE" ->
                if (playback.values.removeAll { it.id == path.substringAfterLast('/').toLong() }) reply(204) else reply(404)
            else -> error(c.path)
        }
    }

    private fun latest(prefix: String) = plays.filter { it.first.startsWith(prefix) }.groupBy { it.first }.map { (k, v) -> k to v.maxOf { it.second } }
    private fun ids(tmdb: Long) = JSONObject().put("title", "T$tmdb").put("ids", JSONObject().put("trakt", tmdb + 1000).put("tmdb", tmdb))
    private fun media(key: String) = ids(Key.of(key).tmdbId)

    private fun page(c: Call, rows: List<JSONObject>): HttpReply {
        val q = c.path.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        val (page, limit) = q.getValue("page").toInt() to minOf(q.getValue("limit").toInt(), pageSize)
        val pages = (rows.size + limit - 1) / limit
        return reply(200, JSONArray(rows.drop((page - 1) * limit).take(limit)).toString(), mapOf("X-Pagination-Page-Count" to "$pages", "X-Pagination-Item-Count" to "${rows.size}"))
    }

    private fun JSONArray?.objects() = this?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
    private fun JSONObject.tmdb() = getJSONObject("ids").getLong("tmdb")
    private fun items(c: Call): List<Pair<String, String?>> {
        fun JSONObject.at() = optString("watched_at").ifEmpty { null }
        return c.body!!.optJSONArray("movies").objects().map { "m:${it.tmdb()}" to it.at() } +
            c.body.optJSONArray("shows").objects().flatMap { show ->
                show.getJSONArray("seasons").objects().flatMap { s -> s.getJSONArray("episodes").objects().map { "s:${show.tmdb()}:${s.getInt("number")}:${it.getInt("number")}" to it.at() } }
            }
    }
    private fun listed(c: Call) = c.body!!.optJSONArray("movies").objects().map { "movie:${it.tmdb()}" } + c.body.optJSONArray("shows").objects().map { "series:${it.tmdb()}" }
    private fun scrobbled(c: Call): String = c.body!!.optJSONObject("movie")?.let { "m:${it.tmdb()}" }
        ?: c.body.getJSONObject("episode").getJSONObject("ids").getLong("trakt").let { "s:${it / 10_000}:${it / 100 % 100}:${it % 100}" }

    companion object {
        fun reply(status: Int, body: String = "", headers: Map<String, String> = emptyMap()) = HttpReply(status, body.toByteArray(), headers)
        fun offline(): Nothing = throw IOException("offline")
    }
}

/** A device linked to a [FakeTrakt]: the real library, queue and sync, with storage that survives [restart]. */
class Device(val clock: FakeTrakt.Clock = FakeTrakt.Clock(), val trakt: FakeTrakt = FakeTrakt(clock), tokens: TraktTokens? = TraktTokens("access-1", "refresh-1", Instant.parse("9999-01-01T00:00:00Z"))) {
    class Store(var tokens: TraktTokens?) : TokenStore {
        override fun load() = tokens
        override fun save(tokens: TraktTokens?) { this.tokens = tokens }
    }

    val store = Store(tokens)
    var libraryJson: String? = null
    var queueJson: String? = null
    var snapshotJson: String? = null
    /** Titles the catalog has. */
    val inCatalog = (1L..99L).toMutableSet()
    var catalogOpen = true
    var canAsk = false
    /** Titles that only TMDB knows. */
    val onTmdb = HashSet<Long>()
    var idsJson: String? = null
    var mono = 0L
    lateinit var library: Library
    lateinit var queue: TraktQueue
    lateinit var api: TraktApi
    lateinit var sync: TraktSync

    init { restart() }

    fun restart() {
        library = Library(libraryJson) { libraryJson = it }
        queue = TraktQueue(queueJson, { queueJson = it }, { clock.now })
        api = TraktApi("client", "replayer-android/test", trakt, store, { clock.now.toEpochMilli() }, { mono }, { mono += it })
        sync = TraktSync(api, library, queue, { snapshotJson }, { snapshotJson = it }, { if (catalogOpen) Catalog() else null }, { clock.now }, {}, idsJson, { idsJson = it }, { 0.0 })
        library.canAsk = { canAsk }
    }

    /** Linked and past the first sync. */
    fun ready(how: TraktSetup = TraktSetup.MERGE) = apply { queue.choose(how); check(sync.run(true)) { "${sync.problem}" } }

    fun playback(key: String) = if (key.startsWith("m:")) TraktPlayback(sync, key, "T", 2020) else TraktPlayback(sync, key, null, null)

    /** The app is opened again, with a connection or without. */
    fun again(read: Boolean = false): Boolean { sync.opened(); return sync.run(read) }

    inner class Catalog : TraktCatalog {
        override fun card(type: MediaType, tmdbId: Long) = if (tmdbId in inCatalog) card(tmdbId, type).copy(titleId = tmdbId) else null
        override fun told(type: MediaType, tmdbId: Long) = if (tmdbId in onTmdb) card(tmdbId, type).copy(titleId = -tmdbId, posterPath = "/told.jpg") else null
        override fun playing(type: MediaType, tmdbId: Long, season: Int?, episode: Int?) = card(type, tmdbId)?.let { Playing(it, "nebula://$tmdbId-$season-$episode", season, episode) }
        override fun runtimeMs(type: MediaType, tmdbId: Long) = 6_000_000L
        override fun next(after: Playing, watched: (Int, Int) -> Boolean) = (after.episode!! + 1..10).firstOrNull { !watched(after.season!!, it) }
            ?.let { after.copy(uri = "nebula://next", episode = it) }
    }

    companion object {
        fun card(id: Long, type: MediaType = MediaType.MOVIE) = TitleCard(0, id, type, "T$id", 2020, null, null, null, Quality.FHD, false)
    }
}
