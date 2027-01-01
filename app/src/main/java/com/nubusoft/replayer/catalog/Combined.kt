// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.Asked
import com.nubusoft.replayer.addon.FilesOf
import com.nubusoft.replayer.addon.withPictures
import com.nubusoft.replayer.network.wordsOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.askedLanguage
import com.nubusoft.replayer.data.titleKey
import com.nubusoft.replayer.data.TmdbLogos
import com.nubusoft.replayer.net.checkInterrupted
import com.nubusoft.replayer.network.FoundTitle
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.TitleSearch
import com.nubusoft.replayer.network.folded
import com.nubusoft.replayer.network.titleIdOf
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.origin.*
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking

internal fun mergeRanks(vararg lists: List<TitleCard>): List<TitleCard> {
    val seen = HashSet<Pair<MediaType, Long>>()
    return buildList {
        for (i in 0 until lists.maxOf { it.size }) {
            for (c in lists.mapNotNull { it.getOrNull(i) }.sortedByDescending { it.tmdbId }) {
                if (c.tmdbId <= 0 || seen.add(c.type to c.tmdbId)) add(c)
            }
        }
    }
}

/** What a card goes by in [sort], one that the card itself says. */
internal fun orderOf(sort: Sort): Comparator<TitleCard> = when (sort) {
    // As SQLite's NOCASE, in which the catalogs' come.
    Sort.TITLE -> compareBy { c -> String(CharArray(c.title.length) { c.title[it].let { ch -> if (ch in 'A'..'Z') ch + 32 else ch } }) }
    Sort.RATING -> compareByDescending { it.rating ?: 0.0 }
    Sort.NEWEST -> compareByDescending { it.year ?: 0 }
    Sort.POPULAR, Sort.RECENTLY_ADDED -> error("no card says it")
}

/** The first of each of [lists], then the second of each, and so on, once each. */
private fun <T> turns(lists: List<List<T>>): List<T> =
    (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }.distinct()

/** Two lists in the same order of [sort], as one that is truly in it (B264). */
internal fun mergeSorted(a: List<TitleCard>, b: List<TitleCard>, sort: Sort): List<TitleCard> {
    if (sort == Sort.POPULAR || sort == Sort.RECENTLY_ADDED) return mergeRanks(a, b)
    val order = orderOf(sort)
    val seen = HashSet<Pair<MediaType, Long>>()
    var i = 0
    var j = 0
    return buildList {
        while (i < a.size || j < b.size) {
            val c = if (j == b.size || i < a.size && order.compare(a[i], b[j]) <= 0) a[i++] else b[j++]
            if (c.tmdbId <= 0 || seen.add(c.type to c.tmdbId)) add(c)
        }
    }
}

/** One that a search found, with what orders it (B352). */
internal data class Found(val card: TitleCard, val original: String, val popularity: Double) {
    fun begins(words: String) = listOf(card.title, original).any { wordsOf(it).joinToString(" ").startsWith(words) }
}

/** One card for each title of [found], which may come from several providers, in the order of B352. */
internal fun ordered(found: List<Found>, query: String): List<TitleCard> {
    val words = wordsOf(query).joinToString(" ")
    return found.groupBy { if (it.card.tmdbId > 0) it.card.type to it.card.tmdbId else it.card.titleId }.values
        .map { same -> Triple(same.first().card, same.any { it.begins(words) }, same.maxOf { it.popularity }) }
        .sortedWith(compareByDescending<Triple<TitleCard, Boolean, Double>> { it.second }.thenByDescending { it.third }.thenByDescending { it.first.tmdbId })
        .map { it.first }
}

private fun JSONObject.text(k: String) = optString(k).takeUnless { it.isBlank() || it == "null" }
private fun JSONObject.poster() = text("poster")?.substringAfterLast('/')?.let { "/$it" }?.takeIf { TmdbImages.poster(it) != null }

class CatalogRepository internal constructor(
    private val nebula: NebulaReader?, private val api: Origin?, file: File?, private val network: NetworkTitles? = null,
    /** Those of Stremio's kind, on or off: what each gives now is asked each time (standard B950). */
    internal val addons: Addons? = null,
) : AutoCloseable {
    companion object {
        /** What Nebula's catalog is written in. */
        private const val NEBULA_LANGUAGE = "es-ES"

        fun open(file: File) = NebulaReader.open(file)?.let { CatalogRepository(it, null, null) }

        internal fun combined(file: File): CatalogRepository? {
            val secrets = Playback.secrets
            val api = secrets.origin()
            val network = NetworkTitles.shared?.takeIf { it.shows }
            val addons = Addons.shared
            val n = if (secrets.nebulaEnabled) runCatching { NebulaReader.open(file) }.getOrElse {
                if (api == null && network == null && addons?.givesTitles != true) throw it else null
            } else null
            if (n == null && api == null && network == null && addons?.givesTitles != true) return null
            return CatalogRepository(n, api, File(file.parentFile, "catalog.sqlite"), network, addons)
        }

        /** For when no provider gives titles: what TMDB has can still be searched, and an addon asked for its files (standard B358). Null: none gives any. */
        internal fun ofFiles(file: File): CatalogRepository? =
            Addons.shared?.takeIf { it.givesFiles }?.let { CatalogRepository(null, null, File(file.parentFile, "catalog.sqlite"), null, it) }

        const val TOP_RATED_POOL = NebulaReader.TOP_RATED_POOL
        const val RECENT_LINKS = NebulaReader.RECENT_LINKS
        const val ROW_PAGE = 30
        /** How many titles of TMDB's a search shows. */
        private const val MORE = 40
        /** Where who made a title is in what is kept of TMDB's word. */
        private const val CREDITS = "_credits"
        /** How many times the addons' lists are asked for more to fill one page of a filtered grid. */
        private const val FILTER_ROUNDS = 10

        /** Origin's lists by order. None by title or rating, and nothing says what its "new" goes by, so none by date either (B264). */
        private val ORIGIN_LISTS = mapOf(Sort.POPULAR to "popular", Sort.RECENTLY_ADDED to "recent")
        private val FACT_SORTS = setOf(Sort.TITLE, Sort.RATING, Sort.NEWEST)
        /** How many votes a title of an addon needs to be among the top rated (standard B991). */
        private const val VOTES = 200
        /** How many titles TMDB is asked about at once, and after how many the screens are told. */
        private const val LEARN_AT_ONCE = 4
        private const val TELL_EVERY = 90
        /** How many films and how many series have their facts renewed once those aren't good any longer: those that the lists begin with. */
        private const val RENEWED = 100
        private const val FACTS_MS = 24 * 60 * 60_000L
        /** The app isn't on screen. */
        @Volatile internal var covered = false
    }

    val hasNebula get() = nebula != null
    /** Titles of the user's own servers (B916). */
    val hasNetwork get() = network != null

    /** The addons' titles, if any is asked for them. */
    private val listed get() = addons?.takeIf { it.givesTitles }?.titles

    /** The orders that some provider has a list for: the addons' only one is their popular (standard B951), and with a TMDB key those made of its facts (B991). */
    val sorts: List<Sort> get() = Sort.entries.filter { nebula != null || network != null || api != null && it in ORIGIN_LISTS || it == Sort.POPULAR || it in FACT_SORTS && listed != null && hasKey() }

    fun tmdbOf(type: MediaType, imdb: Collection<String>) = nebula?.tmdbOf(type, imdb).orEmpty()
    fun imdbOf(type: MediaType, tmdb: Long) = nebula?.imdbOf(type, tmdb)

    private val db = file?.let { BundledSQLiteDriver().open(it.path) }
    private val origin = api?.base.orEmpty()
    @Volatile var isClosed = false
        private set
    /** Those that give titles, as they were when this was opened. */
    val providers: Set<String> = setOfNotNull("nebula".takeIf { nebula != null }, "network".takeIf { network != null }, api?.base) +
        addons?.all.orEmpty().filter { it.on(com.nubusoft.replayer.addon.Part.TITLES) }.map { it.id }

    /** Something each time there may be titles to [learn] of; it ends with the catalog. */
    internal val news = Channel<Unit>(Channel.CONFLATED).apply { trySend(Unit) }
    /** Another one when genres and sagas may be more than they were. Compose state. */
    val learned = mutableIntStateOf(0)
    /** Whether there is a TMDB key. */
    internal var hasKey: () -> Boolean = { Playback.secrets.hasTmdbKey() }
    /** As [TmdbLogos.ask]. */
    internal var askTmdb: (path: String, key: String) -> JSONObject? = TmdbLogos::ask
    /** Whether something is playing, or the app isn't on screen: nothing is learnt meanwhile. */
    internal var busy: () -> Boolean = { covered || runCatching { com.nubusoft.replayer.player.Ahead.preparer.playing }.getOrDefault(false) }

    init {
        execute("PRAGMA busy_timeout=5000")
        execute("CREATE TABLE IF NOT EXISTS titles(kind TEXT, tmdb INTEGER, origin TEXT, data TEXT, PRIMARY KEY(kind,tmdb,origin))")
        execute("CREATE TABLE IF NOT EXISTS pages(origin TEXT, list TEXT, kind TEXT, pos INTEGER, tmdb INTEGER, PRIMARY KEY(origin,list,kind,pos))")
        execute("CREATE TABLE IF NOT EXISTS metadata(kind TEXT, tmdb INTEGER, language TEXT, season INTEGER, data TEXT, PRIMARY KEY(kind,tmdb,language,season))")
    }

    @Synchronized private fun execute(sql: String, vararg args: Any): List<String> {
        if (isClosed || db == null) return emptyList()
        return db.prepare(sql).use { st ->
            args.forEachIndexed { i, v -> if (v is Number) st.bindLong(i+1, v.toLong()) else st.bindText(i+1, v.toString()) }
            buildList { while (st.step()) add(st.getText(0)) }
        }
    }

    @Synchronized override fun close() {
        if (isClosed) return
        isClosed = true
        news.close()
        db?.close()
        nebula?.close()
    }

    private fun saved(type: MediaType, id: Long) = if (api == null) null else
        execute("SELECT data FROM titles WHERE kind=? AND tmdb=? AND origin=?", type.db, id, origin).firstOrNull()?.let(::JSONObject)

    private fun remoteCard(type: MediaType, t: JSONObject): TitleCard {
        val id = t.getLong("tmdbid")
        val n = nebula?.card(type, id)
        val title = t.text("title")
        return n?.copy(posterPath = n.posterPath ?: t.poster(), title = listOfNotNull(n.title, title).maxBy { it.length })
            ?.let { c -> originsBest(t).let { (quality, hdr) -> c.copy(best = maxOf(c.best, quality), hasHdr = c.hasHdr || hdr) } }
            ?: TitleCard(titleIdOf(type, id), id, type, title.orEmpty(), t.optInt("year").takeIf { it > 0 },
                t.poster(), null, null, Quality.of(t.optString("quality")), t.optBoolean("hdr"))
    }

    /** What Origin says of a title's files, by their releases' names. */
    private fun originsBest(t: JSONObject) = Quality.of(t.optString("quality")) to t.optBoolean("hdr")

    /** [c] with the best of what every provider that is on has of it (F117). */
    private fun best(c: TitleCard): TitleCard {
        if (c.tmdbId <= 0) return c
        val all = listOfNotNull(c.best to c.hasHdr, saved(c.type, c.tmdbId)?.let(::originsBest), network?.card(c.type, c.tmdbId)?.let { it.best to it.hasHdr }, addons?.best(c.type, c.tmdbId))
        return c.copy(best = all.maxOf { it.first }, hasHdr = all.any { it.second })
    }

    /** One of [network]'s or of an addon's as the catalog shows it: a title has one card, with the best of its files. */
    private fun joined(c: TitleCard): TitleCard {
        val other = nebula?.card(c.type, c.tmdbId) ?: saved(c.type, c.tmdbId)?.let { remoteCard(c.type, it) }
            ?: return if (c.posterPath != null) c else network?.card(c.type, c.tmdbId)?.let { c.withPictures(it.posterPath, it.backdropPath) } ?: c
        return other.withPictures(c.posterPath, c.backdropPath).copy(best = maxOf(other.best, c.best), hasHdr = other.hasHdr || c.hasHdr)
    }

    /** Asks Origin for part of a list and keeps it. Null if it didn't answer. */
    private fun fetch(type: MediaType, list: String, offset: Int, limit: Int): List<JSONObject>? {
        if (api == null || isClosed) return null
        val fresh = runCatching { requireNotNull(api).page(list, type, offset, limit) }.getOrNull() ?: return null
        synchronized(this) {
            execute("BEGIN IMMEDIATE")
            try {
                execute("DELETE FROM pages WHERE origin=? AND list=? AND kind=? AND pos>=? AND pos<?", origin, list, type.db, offset, offset+limit)
                fresh.forEachIndexed { i, t ->
                    val id = t.getLong("tmdbid")
                    execute("INSERT OR REPLACE INTO titles VALUES(?,?,?,?)", type.db, id, origin, t)
                    execute("INSERT OR REPLACE INTO pages VALUES(?,?,?,?,?)", origin, list, type.db, offset+i, id)
                }
                execute("COMMIT")
            } catch (e: Exception) { execute("ROLLBACK"); throw e }
        }
        news.trySend(Unit)
        return fresh
    }

    /** Something of Origin's lists or of an addon's was kept. */
    internal fun hasKept() = execute("SELECT 1 FROM pages WHERE origin=? LIMIT 1", origin).isNotEmpty() || listed?.hasKept() == true

    /** Whether Origin or an addon answers now. Blocking. */
    internal fun answers() = runCatching { fetch(MediaType.MOVIE, "popular", 0, ROW_PAGE) }.getOrNull() != null || listed?.answers() == true

    private fun page(type: MediaType, list: String, offset: Int, limit: Int, refresh: Boolean): List<TitleCard> {
        if (api == null || isClosed) return emptyList()
        val fresh = if (refresh) fetch(type, list, offset, limit) else null
        val items = fresh ?: execute("SELECT data FROM pages JOIN titles USING(kind,tmdb,origin) WHERE origin=? AND list=? AND kind=? AND pos>=? AND pos<? ORDER BY pos",
            origin, list, type.db, offset, offset+limit).map(::JSONObject)
        return items.map { remoteCard(type, it) }
    }

    /** The first [limit] titles of a row, with what was kept of Origin's: it asks nobody. */
    fun row(kind: RowKind, type: MediaType, limit: Int = ROW_PAGE): List<TitleCard> {
        val list = when(kind) { RowKind.NEW_RELEASES -> "new"; RowKind.RECENTLY_ADDED -> "recent"; else -> "popular" }
        val local = nebula?.row(kind, type, limit).orEmpty()
        // Origin has no list by rating: only its first popular ones take part.
        val remote = page(type, list, 0, if (kind == RowKind.TOP_RATED) ROW_PAGE else limit, false)
        return mergeRanks(local, if (kind == RowKind.TOP_RATED) remote.filter { it.rating != null }.sortedByDescending { it.rating } else remote, network?.row(kind, type, limit).orEmpty().map(::joined),
            // Their one list is by popularity (standard B951), and the others are made of TMDB's facts (B991).
            *(if (kind == RowKind.POPULAR) listed?.lists(type, limit).orEmpty().map { it.map(::joined) } else madeRow(kind, type, limit)).toTypedArray()).take(limit).map(::best)
    }

    /** What TMDB says of a title that puts it in the lists that no addon gives (standard B991). [begun]: the days on which it, or a season of it, came out. */
    private class Fact(val popularity: Double, val rating: Double, val votes: Int, val date: String, val begun: List<String>, val at: Long)

    private class Facts(val language: String) { val of = java.util.concurrent.ConcurrentHashMap<Pair<MediaType, Long>, Fact>() }
    @Volatile private var facts: Facts? = null

    /** Those kept in the app's language, read once. */
    private fun facts(): Facts {
        val language = askedLanguage(Playback.language())
        facts?.takeIf { it.language == language }?.let { return it }
        return synchronized(this) {
            facts?.takeIf { it.language == language } ?: Facts(language).also { all ->
                for (type in MediaType.entries) execute("SELECT json_array(tmdb, json_extract(data,'$.popularity'), json_extract(data,'$.vote_average'), json_extract(data,'$.vote_count'), " +
                    "COALESCE(json_extract(data,'$.release_date'), json_extract(data,'$.first_air_date')), json_extract(data,'$._at'), " +
                    "(SELECT json_group_array(json_extract(s.value,'$.air_date')) FROM json_each(data,'$.seasons') s WHERE json_extract(s.value,'$.season_number')>0)) FROM metadata WHERE kind=? AND language=? AND season=-1", type.db, language)
                    .map(::JSONArray).forEach { a ->
                        val seasons = JSONArray(a.optString(6, "[]"))
                        val date = if (a.isNull(4)) "" else a.getString(4)
                        all.of[type to a.getLong(0)] = Fact(a.optDouble(1, 0.0), a.optDouble(2, 0.0), a.optInt(3), date,
                            if (type == MediaType.MOVIE) listOf(date) else List(seasons.length()) { seasons.optString(it) }, a.optLong(5))
                    }
                facts = all
            }
        }
    }

    private fun factOf(type: MediaType, o: JSONObject): Fact {
        val date = o.text("release_date") ?: o.text("first_air_date") ?: ""
        val seasons = o.optJSONArray("seasons")
        return Fact(o.optDouble("popularity", 0.0), o.optDouble("vote_average", 0.0), o.optInt("vote_count"), date,
            if (type == MediaType.MOVIE) listOf(date) else (0 until (seasons?.length() ?: 0)).mapNotNull { seasons?.optJSONObject(it) }.filter { it.optInt("season_number") > 0 }.map { it.optString("air_date") }, o.optLong("_at"))
    }

    /** Each addon's titles of [type] that TMDB's facts are known of. */
    private fun told(titles: com.nubusoft.replayer.addon.AddonTitles, type: MediaType): List<List<Pair<Long, Fact>>> =
        facts().let { f -> titles.known(type).map { ids -> ids.mapNotNull { id -> f.of[type to id]?.let { id to it } } } }

    private val byPopularity = compareByDescending<Pair<Long, Fact>> { it.second.popularity }.thenByDescending { it.first }

    /** The lists of each addon for New and Top rated, which the device makes (standard B991). */
    private fun madeRow(kind: RowKind, type: MediaType, limit: Int): List<List<TitleCard>> {
        val titles = listed?.takeIf { hasKey() && (kind == RowKind.NEW_RELEASES || kind == RowKind.TOP_RATED) } ?: return emptyList()
        val (from, to) = LocalDate.now().let { "${it.minusMonths(12)}" to "$it" }
        val wanted = told(titles, type).map { all ->
            if (kind == RowKind.TOP_RATED) all.filter { it.second.votes >= VOTES && it.second.rating > 0 }.sortedWith(compareByDescending<Pair<Long, Fact>> { it.second.rating }.then(byPopularity))
            else all.filter { (_, f) -> f.begun.any { it in from..to } }.sortedWith(byPopularity)
        }.map { it.take(limit) }
        return dealt(titles, type, wanted).map { it.map(::dressed) }
    }

    /** The cards of [wanted], with TMDB's rating and year, which is what they go by. */
    private fun dealt(titles: com.nubusoft.replayer.addon.AddonTitles, type: MediaType, wanted: List<List<Pair<Long, Fact>>>): List<List<TitleCard>> =
        titles.of(type, wanted.map { all -> all.map { it.first } }).zip(wanted).map { (cards, all) ->
            all.mapNotNull { (id, f) -> cards[id]?.copy(rating = f.rating.takeIf { it > 0 }, year = f.date.take(4).toIntOrNull() ?: cards[id]?.year) }
        }

    /** As [joined], keeping what it was put in its place by. */
    private fun dressed(c: TitleCard) = joined(c).copy(rating = c.rating, year = c.year)

    /** The addons' lists by title, rating or year, as they were when a grid began with them: what is learnt meanwhile would move what it shows. */
    private val begun = java.util.concurrent.ConcurrentHashMap<Pair<MediaType, Sort>, List<List<TitleCard>>>()
    private fun madeGrid(titles: com.nubusoft.replayer.addon.AddonTitles, type: MediaType, sort: Sort, anew: Boolean): List<List<TitleCard>> {
        if (!hasKey() || sort !in FACT_SORTS) return emptyList()
        if (!anew) begun[type to sort]?.let { return it }
        val popular = told(titles, type).map { it.sortedWith(byPopularity) }
        return dealt(titles, type, popular).map { it.sortedWith(orderOf(sort)) }.also { begun[type to sort] = it }
    }

    /** The rows that are an addon's own lists (standard B992). */
    fun ownRows(): List<com.nubusoft.replayer.addon.OwnRow> = listed?.rows().orEmpty()
    fun ownRow(row: com.nubusoft.replayer.addon.OwnRow, limit: Int = ROW_PAGE): List<TitleCard> = listed?.titles(row, limit).orEmpty().map { best(joined(it)) }
    /** Whether the list may have more than is here. */
    fun goesOn(row: com.nubusoft.replayer.addon.OwnRow): Boolean = listed?.goesOn(row) == true
    /** As [rowPage]. */
    fun ownRowPage(id: String, offset: Int): List<TitleCard> {
        val row = ownRows().firstOrNull { it.id == id } ?: return emptyList()
        listed?.ask(row, offset + ROW_PAGE)
        news.trySend(Unit)
        return ownRow(row, offset + ROW_PAGE).drop(offset)
    }

    fun refreshRow(kind: RowKind, type: MediaType) {
        if (kind == RowKind.POPULAR) askLists(type, ROW_PAGE, again = true)
        if (api == null || kind == RowKind.TOP_RATED) return
        page(type, when(kind) { RowKind.NEW_RELEASES -> "new"; RowKind.RECENTLY_ADDED -> "recent"; else -> "popular" }, 0, ROW_PAGE, true)
    }

    /** Whether nothing of [type] (null: of either) is here because the addons' titles need a TMDB key and there is none (standard B990). */
    fun needsTmdb(type: MediaType? = null): Boolean = listed?.needsKey(type) == true && (type?.let(::listOf) ?: MediaType.entries).all { row(RowKind.POPULAR, it, 1).isEmpty() }

    /** Whether a list of [type] that failed can be asked again (standard F181). */
    fun retries(type: MediaType): Boolean = listed?.retries(type) == true

    private fun askLists(type: MediaType, count: Int, again: Boolean) {
        listed?.run { ask(type, count, again); news.trySend(Unit) }
    }

    /**
     * The titles of a row after its first [offset], one page of them; none: that was the end. Null if a provider didn't answer
     * and nothing of its page was kept.
     */
    fun rowPage(kind: RowKind, type: MediaType, offset: Int): List<TitleCard>? {
        val list = when(kind) { RowKind.NEW_RELEASES -> "new"; RowKind.RECENTLY_ADDED -> "recent"; else -> "popular" }
        if (api != null && kind != RowKind.TOP_RATED && fetch(type, list, offset, ROW_PAGE) == null && page(type, list, offset, ROW_PAGE, false).isEmpty()) return null
        if (kind == RowKind.POPULAR) askLists(type, offset + ROW_PAGE, again = false)
        return row(kind, type, offset + ROW_PAGE).drop(offset)
    }

    fun category(category: String, limit: Int = ROW_PAGE, offset: Int = 0) = nebula?.category(category, limit, offset).orEmpty().map(::best)
    fun categories() = nebula?.categories().orEmpty()

    /** Those in use, most common first: Nebula's, and then those that only other titles have. */
    fun genres(type: MediaType) = (nebula?.genres(type).orEmpty() + genresOf(type)).distinctBy(::folded)
    fun allGenres() = (nebula?.allGenres().orEmpty() + MediaType.entries.flatMap(::genresOf)).distinctBy(::folded)

    /** The titles of the user's servers, of Origin and of the addons: none says their genres or saga, so they are TMDB's (B264, B917). */
    private fun others(): Map<MediaType, Set<Long>> {
        val own = network?.ids().orEmpty()
        val addons = listed?.ids().orEmpty()
        return MediaType.entries.associateWith { type ->
            own[type].orEmpty() + addons[type].orEmpty() + if (api == null) emptySet() else execute("SELECT tmdb FROM titles WHERE origin=? AND kind=?", origin, type.db).map { it.toLong() }
        }
    }

    /** [column] of what TMDB said of the [others] of [type], in the app's language. Without the user's key, nothing. */
    private fun told(type: MediaType, column: String, from: String = "metadata", where: String = "1", vararg args: Any): List<String> {
        val ids = others()[type].orEmpty().ifEmpty { return emptyList() }
        if (!hasKey()) return emptyList()
        return execute("SELECT $column FROM $from WHERE metadata.kind=? AND language=? AND season=-1 AND tmdb IN (${ids.joinToString(",")}) AND $where", type.db, askedLanguage(Playback.language()), *args)
    }

    /** The title and the genre of each genre that TMDB says, by the name it has here. */
    private fun genresTold(type: MediaType): List<Pair<Long, String>> {
        val listed = listed
        if (listed != null && !hasKey()) return listed.genres(type).flatMap { (id, names) -> addonGenres(names).map { id to it } }
        val told = told(type, "json_array(tmdb, json_extract(g.value,'$.id'), json_extract(g.value,'$.name'))", "metadata, json_each(metadata.data,'$.genres') g", "json_extract(g.value,'$.name') != ''").map(::JSONArray)
        if (told.isEmpty()) return emptyList()
        val named = genreNames(type)
        return told.map { it.getLong(0) to (named[it.optLong(1)] ?: it.getString(2)).let { name -> ownGenres[folded(name)] ?: it.getString(2) } }
    }

    /** Those of TMDB's among the [names] that an addon gives, by the name each has here (standard F167): only for want of a key. */
    private fun addonGenres(names: List<String>): List<String> = names.mapNotNull(::genreNamed).distinct().map { (english, spanish) ->
        ownGenres[folded(spanish)] ?: if (askedLanguage(Playback.language()) == NEBULA_LANGUAGE) spanish else english
    }

    /** Nebula's genres, which come by name alone. */
    private val ownGenres by lazy { nebula?.allGenres().orEmpty().associateBy(::folded) }

    /** TMDB's genres in the language of Nebula's, by TMDB's id: in an app in another one, that is how the same genre is known. */
    private fun genreNames(type: MediaType): Map<Long, String> =
        execute("SELECT json_array(json_extract(g.value,'$.id'), json_extract(g.value,'$.name')) FROM metadata, json_each(metadata.data,'$.genres') g WHERE metadata.kind=? AND language=?", "genres-${type.db}", NEBULA_LANGUAGE)
            .map(::JSONArray).associate { it.optLong(0) to it.optString(1) }

    private fun learnGenreNames(key: String) {
        if (nebula == null || askedLanguage(Playback.language()) == NEBULA_LANGUAGE) return
        for (type in MediaType.entries) if (genreNames(type).isEmpty()) {
            val names = askTmdb("genre/${if (type == MediaType.SERIES) "tv" else "movie"}/list?language=$NEBULA_LANGUAGE", key) ?: continue
            execute("INSERT OR REPLACE INTO metadata VALUES(?,0,?,-1,?)", "genres-${type.db}", NEBULA_LANGUAGE, names)
        }
    }

    private fun genresOf(type: MediaType) = genresTold(type).groupingBy { it.second }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    private fun ofGenre(genre: String): Map<MediaType, Set<Long>> =
        MediaType.entries.associateWith { type -> genresTold(type).filter { folded(it.second) == folded(genre) }.map { it.first }.toSet() }

    /** A film of a saga, as TMDB says it. */
    private class Member(val saga: String, val id: Long, val date: String, val popularity: Double)
    private fun members() = told(MediaType.MOVIE, "json_array(json_extract(data,'$.belongs_to_collection.name'), tmdb, json_extract(data,'$.release_date'), json_extract(data,'$.popularity'))",
        where = "json_extract(data,'$.belongs_to_collection.name') != ''").map { JSONArray(it) }.map { Member(it.getString(0), it.getLong(1), it.optString(2), it.optDouble(3, 0.0)) }

    private fun sagaKey(name: String) = CollectionInfo.displayName(name).lowercase()

    /** One saga, in release order. */
    fun collection(name: String) = collection(name, members())
    private fun collection(name: String, members: List<Member>): List<TitleCard> {
        val own = nebula?.collection(name).orEmpty()
        val here = own.map { it.tmdbId }.toSet()
        val more = members.filter { sagaKey(it.saga) == sagaKey(name) && it.id !in here }.sortedBy { it.date }.mapNotNull { card(MediaType.MOVIE, it.id) }
        return (if (more.isEmpty()) own else (own + more).sortedBy { it.year ?: Int.MAX_VALUE }).map(::best)
    }

    /** Sagas with two titles or more: Nebula's, with what the others add to them, and then those it hasn't. */
    fun collections(offset: Int, limit: Int): List<CollectionInfo> {
        val members = members()
        if (members.isEmpty()) return nebula?.collections(offset, limit).orEmpty()
        val sagas = members.groupBy { sagaKey(it.saga) }
        val own = nebula?.collections(0, offset + limit).orEmpty().map { c -> if (sagaKey(c.name) in sagas) c.copy(count = collection(c.name, members).size) else c }
        val here = own.map { sagaKey(it.name) }.toSet()
        val more = sagas.filterKeys { it !in here }.values.sortedByDescending { s -> s.sumOf { it.popularity } }.mapNotNull { s ->
            val name = s.first().saga
            val cards = collection(name, members)
            val face = s.maxBy { it.popularity }.id
            if (cards.size < 2) null else CollectionInfo(name, cards.size, (cards.firstOrNull { it.tmdbId == face } ?: cards.first()).posterPath)
        }
        return (own + more).drop(offset).take(limit)
    }

    /** What TMDB doesn't know. */
    private val unknown = HashSet<Pair<MediaType, Long>>()

    /** Asks TMDB about each of the [others] that nothing is kept of, a few at a time; those of Nebula have its own genres. Then, of the addons' titles, those whose facts aren't good any longer (F118). Blocking. */
    internal fun learn() {
        val key = Playback.secrets.tmdbKey() ?: return learnWithoutKey()
        val language = askedLanguage(Playback.language())
        var more = 0
        try {
            val others = others()
            if (others.values.any { it.isNotEmpty() }) learnGenreNames(key)
            val kept = facts().of
            // The addons' as their lists begin, a film and a series by turns, and then the others'.
            val each = listed?.run { MediaType.entries.map { type -> turns(known(type)).map { type to it } } }.orEmpty()
            val addons = turns(each)
            val wanted = (addons + others.flatMap { (type, ids) -> ids.map { type to it } }).distinct().filter { !kept.containsKey(it) && it !in unknown }
            val now = System.currentTimeMillis()
            val stale = turns(each.map { it.take(RENEWED) }).filter { t -> kept[t]?.let { now - it.at !in 0 until FACTS_MS } == true }
            // One alone first: if it doesn't answer, nor will it about the rest.
            val asks = wanted + stale
            for (some in listOf(asks.take(1)) + asks.drop(1).chunked(LEARN_AT_ONCE)) {
                while (busy() && !isClosed) Thread.sleep(1000)
                checkInterrupted()
                if (isClosed) return
                val answers = com.nubusoft.replayer.addon.AddonTitles.allOf(some.filter { (type, id) -> nebula?.card(type, id) == null }.map { (type, id) -> {
                    try { (type to id) to (askAbout(type, id, language, -1, key) != null) } catch (e: IOException) { e }
                } })
                for (answer in answers) if (answer is Pair<*, *>) {
                    @Suppress("UNCHECKED_CAST") if (answer.second == true) more++ else unknown += answer.first as Pair<MediaType, Long>
                }
                answers.firstOrNull { it is IOException }?.let { throw it as IOException }
                if (more >= TELL_EVERY) { more = 0; learned.intValue++ }
            }
        } catch (_: IOException) {
            // It doesn't answer: the rest, the next time.
        } finally {
            if (more > 0) learned.intValue++
        }
    }

    /** The genres that the addons said last, for the screens to know when there are others. */
    private var addonsSaid = emptyList<String>()
    private fun learnWithoutKey() {
        val now = MediaType.entries.flatMap(::genresOf)
        if (now != addonsSaid) { addonsSaid = now; learned.intValue++ }
    }

    fun browse(f: BrowseFilter, offset: Int, limit: Int): List<TitleCard> = listed(f, offset, limit).map(::best)

    private fun listed(f: BrowseFilter, offset: Int, limit: Int): List<TitleCard> {
        val list = ORIGIN_LISTS[f.sort]
        // In an order Origin has no list for, the others' titles alone: truly in it, and nothing shown moves (B264). So with a sound,
        // which it doesn't say.
        val alone = api == null || f.category != null || f.sound != null || list == null
        val among = f.genre?.let(::ofGenre)
        // The user's own servers have a list in every order.
        val own = network?.browse(f, offset + limit, among).orEmpty()
        val added = addonLists(f, among?.get(f.type), offset, limit)
        if (alone && own.isEmpty() && added.isEmpty()) return nebula?.browse(f, offset, limit).orEmpty()
        val local = nebula?.browse(f, 0, offset+limit).orEmpty()
        if (list == null) {
            val made = added.flatten().toHashSet()
            return added.fold(mergeSorted(local, own, f.sort)) { all, more -> mergeSorted(all, more, f.sort) }.drop(offset).take(limit).map { if (it in made) dressed(it) else it }
        }
        val filtered = f.minYear != null || f.maxYear != null || f.uhdOnly || f.hdrOnly || among != null
        val remote = if (alone) emptyList() else if (filtered) matching(f, list, local, own, among?.get(f.type), offset, limit) else page(f.type, list, 0, offset, false) + page(f.type, list, offset, limit, true)
        return mergeRanks(local, remote, own.map(::joined), *added.toTypedArray()).drop(offset).take(limit)
    }

    /**
     * What the addons have for the page of [limit] after [offset], one list each. They know no filters (standard B264): of the year, which a
     * list says, as much more is asked for as the page needs, within reason; what TMDB or the files say is of titles that are here already.
     */
    private fun addonLists(f: BrowseFilter, among: Set<Long>?, offset: Int, limit: Int): List<List<TitleCard>> {
        if (f.category != null || f.sound != null) return emptyList()
        val titles = listed ?: return emptyList()
        if (f.sort != Sort.POPULAR) return madeGrid(titles, f.type, f.sort, anew = offset == 0)
            .map { all -> if (!f.hasFilters) all else all.filter { f.takes(if (f.uhdOnly || f.hdrOnly) best(it) else it, among) } }
        fun BrowseFilter.passes(cards: List<TitleCard>) = cards.map(::joined).filter { takes(best(it), among) }
        if (!f.hasFilters) {
            askLists(f.type, offset + limit, again = offset == 0)
            return titles.lists(f.type, offset + limit).map { it.map(::joined) }
        }
        val asks = !f.uhdOnly && !f.hdrOnly && among == null
        for (round in 1..FILTER_ROUNDS) {
            if (asks) askLists(f.type, offset + limit * round, again = offset == 0 && round == 1)
            val passing = titles.lists(f.type, Int.MAX_VALUE).map { f.passes(it) }
            // A round may bring nothing new, since a list gives its pages in its own size: only the end of all of them ends it sooner.
            if (!asks || round == FILTER_ROUNDS || !titles.goesOn(f.type) || passing.all { it.size >= offset + limit }) return passing
        }
        return emptyList()
    }

    private val BrowseFilter.hasFilters get() = genre != null || minYear != null || maxYear != null || uhdOnly || hdrOnly
    /** [among]: those of its genre. */
    private fun BrowseFilter.takes(c: TitleCard, among: Set<Long>?) =
        SearchFilter(genre, minYear, maxYear, uhdOnly, hdrOnly, sound).matchesCard(c) && (genre == null || c.tmdbId in among.orEmpty())

    /** B380. Keep the library's order and even titles that have left the catalog. No provider requests. */
    internal fun listEntries(cards: List<TitleCard>): List<ListEntry> {
        val genresByType = mutableMapOf<MediaType, Map<Long, List<String>>>()
        return cards.map { saved ->
            val here = find(saved)
            val card = here ?: saved
            val local = if (here != null && here.titleId > 0) nebula?.listEntry(here) else null
            val files = here?.let { files(it.titleId) }.orEmpty()
            val sounds = files.fold(local?.sounds ?: 0) { mask, file -> mask or Sound.mask(file.audioCodecs, file.atmos) }
            if (local != null) return@map local.copy(sounds = sounds)
            val meta = if (db == null || card.tmdbId <= 0) null else keptMetadata(card, askedLanguage(Playback.language()))
            val genres = meta?.optJSONArray("genres")
            val names = if (genres != null) (0 until genres.length()).mapNotNull { genres.optJSONObject(it)?.text("name") }
                else addonGenres(genresByType.getOrPut(card.type) { listed?.genres(card.type).orEmpty() }[card.tmdbId].orEmpty())
            val fact = meta?.let { factOf(card.type, it) }
            ListEntry(card.copy(rating = fact?.rating?.takeIf { it > 0 } ?: card.rating), names, fact?.popularity ?: 0.0, fact?.date.orEmpty(), sounds)
        }
    }

    /** How far each of Origin's lists was asked for since a filtered grid began with it: up to there, what was kept is read. */
    private val asked = java.util.concurrent.ConcurrentHashMap<Pair<MediaType, String>, Int>()

    /**
     * Origin's titles that pass [f], as many as decide the page of [limit] after [offset]: its list knows no filters, and one title
     * missing would leave all those after it out of place (B264). [among]: those of the genre, if there is one, which TMDB only says of
     * titles that are here already: no more of the list is asked for.
     */
    private fun matching(f: BrowseFilter, list: String, local: List<TitleCard>, own: List<TitleCard>, among: Set<Long>?, offset: Int, limit: Int): List<TitleCard> {
        val key = f.type to list
        if (offset == 0) asked.remove(key)
        val found = ArrayList<TitleCard>()
        var at = 0
        var answers = among == null
        while (mergeRanks(local.take(found.size), found, own.take(found.size)).size < offset + limit) {
            if (answers && at >= (asked[key] ?: 0)) {
                answers = fetch(f.type, list, at, limit) != null
                if (answers) asked[key] = at + limit
            }
            val part = page(f.type, list, at, limit, false).ifEmpty { break }
            part.filterTo(found) { f.takes(it, among) }
            at += limit
        }
        return found
    }

    @Volatile internal var unmatched: Pair<String, List<Release>> = "" to emptyList()
        private set

    /**
     * Titles of every provider with each word of [query] at the beginning of one of theirs: first those that begin with it, and by TMDB's
     * popularity (B352). What only Origin has has the popularity that TMDB told of it, if it was asked already.
     */
    fun search(query: String, filter: SearchFilter = SearchFilter(), limit: Int = 40): List<TitleCard> {
        val among = filter.genre?.let(::ofGenre)
        val local = nebula?.search(query, filter, limit).orEmpty() + network?.search(query, filter, limit, among).orEmpty().map { it.copy(card = joined(it.card)) } +
            listed?.search(query).orEmpty().map { found(best(joined(it))) }.filter { filter.takes(it.card, among) }
        if (api == null || query.isBlank()) return ordered(local, query).take(limit).map(::best)
        val hits = runCatching { requireNotNull(api).search(query) }.getOrDefault(emptyList())
        unmatched = query to hits.filter { it.type == null || it.tmdb == null }
        val here = local.map { it.card.type to it.card.tmdbId }.toSet()
        val remote = hits.filter { it.type != null && it.tmdb != null }.groupBy { it.type!! to it.tmdb!! }.map { (title, releases) ->
            val (type, id) = title
            val files = releases.map { it.source(0) }
            val t = saved(type, id) ?: releases.first().let { r ->
                JSONObject().put("tmdbid", id).put("title", r.attrs["tvtitle"] ?: r.name).put("year", r.attrs["year"])
                    .put("quality", files.maxOf { it.quality }.name).put("hdr", files.any { it.hdr })
            }
            execute("INSERT OR IGNORE INTO titles VALUES(?,?,?,?)", type.db, id, origin, t)
            // What was kept of it may be from another search, with fewer of its releases.
            val card = best(remoteCard(type, t)).let { c -> c.copy(best = maxOf(c.best, files.maxOf { it.quality }), hasHdr = c.hasHdr || files.any { it.hdr }) }
            found(card)
        }.filter { (c) -> if (c.type to c.tmdbId in here) filter.copy(genre = null, sound = null).takes(c, null) else filter.takes(c, among) }
        if (hits.isNotEmpty()) news.trySend(Unit)
        return ordered(local + remote, query).take(limit).map(::best)
    }

    /** One that its provider gives without its original title or its popularity, with what TMDB told of it if it was asked already. */
    private fun found(card: TitleCard): Found {
        val meta = keptMetadata(card, askedLanguage(Playback.language()))
        return Found(card, (meta?.text("original_title") ?: meta?.text("original_name")).orEmpty(), meta?.optDouble("popularity", 0.0) ?: 0.0)
    }

    private fun SearchFilter.takes(c: TitleCard, among: Map<MediaType, Set<Long>>?) =
        matchesCard(c) && sound == null && (genre == null || c.tmdbId in among?.get(c.type).orEmpty())

    /** Whether some addon searches by itself, and asking those that do (standard B954): whether they found something, which [search] then has. Blocking. */
    val seeks get() = listed?.searches == true
    fun seek(query: String): Boolean = listed?.seek(query) == true

    /** Titles that only TMDB gave, or that were saved of those, by their id here: no row or grid has them (standard B358). */
    private val sought = java.util.concurrent.ConcurrentHashMap<Long, TitleCard>()
    @Volatile private var told: Pair<String, List<FoundTitle>> = "" to emptyList()

    /** Whether TMDB is searched too: with a key, for what some addon can be asked the files of. */
    val seeksTmdb get() = hasKey() && MediaType.entries.any(::canAsk)

    /** Asks TMDB for [query]: whether it has something, which [more] then has. Blocking. */
    fun seekTmdb(query: String): Boolean {
        val key = Playback.secrets.tmdbKey() ?: return false
        val search = TitleSearch(askedLanguage(Playback.language())) { askTmdb(it, key) }
        // One list of both. Those equally known stay as they come: films first, in TMDB's order.
        val all = MediaType.entries.filter(::canAsk).flatMap { type -> runCatching { search.page(type, query.trim()) }.getOrDefault(emptyList()) }.sortedByDescending { it.popularity }
        told = query to all
        return all.isNotEmpty()
    }

    /** What TMDB had for [query] besides [here], if it was asked. It says nothing of any file, so a filter of those leaves none. */
    fun more(query: String, filter: SearchFilter, here: List<TitleCard>): List<TitleCard> {
        val (asked, all) = told
        if (asked != query || !seeksTmdb || filter.uhdOnly || filter.hdrOnly || filter.sound != null) return emptyList()
        val genre = filter.genre?.let { genreId(it) ?: return emptyList() }
        val shown = here.map { it.type to it.tmdbId }.toSet()
        return all.filter { t ->
            (t.type to t.id) !in shown && canAsk(t.type) && (genre == null || genre in t.genres) &&
                (filter.minYear == null || (t.year ?: 0) >= filter.minYear) && (filter.maxYear == null || (t.year ?: Int.MAX_VALUE) <= filter.maxYear)
        }.distinctBy { it.type to it.id }.take(MORE).map { t ->
            card(t.type, t.id) ?: TitleCard(titleIdOf(t.type, t.id), t.id, t.type, t.title, t.year, t.poster, t.backdrop, t.rating, Quality.UNKNOWN, false).also { sought[it.titleId] = it }
        }
    }

    private fun known(type: MediaType, tmdbId: Long): TitleCard? = (nebula?.card(type, tmdbId) ?: saved(type, tmdbId)?.let { remoteCard(type, it) } ?: network?.card(type, tmdbId) ?: listed?.card(type, tmdbId))?.let(::best)
    fun card(type: MediaType, tmdbId: Long): TitleCard? = known(type, tmdbId) ?: sought[titleIdOf(type, tmdbId)]?.takeIf { canAsk(type) }?.let(::best)
    fun card(titleId: Long): TitleCard? = if (titleId >= 0) nebula?.card(titleId)?.let(::best)
        else card(MediaType.entries[(-titleId % 2).toInt()], -titleId / 2)

    /**
     * The title of a card that may be a saved one, or from the catalog before a sync: its row id is only believed if the
     * title that has it now is still the same.
     */
    fun find(card: TitleCard): TitleCard? {
        val key = titleKey(card)
        if (card.titleId != 0L) card(card.titleId)?.takeIf { titleKey(it) == key }?.let { return it }
        // One that no provider has but that was saved here, as one found on TMDB may be: the addons can still be asked for it.
        return if (card.tmdbId > 0) card(card.type, card.tmdbId) ?: card.takeIf { canAsk(it.type) }?.copy(titleId = titleIdOf(card.type, card.tmdbId))?.also { sought[it.titleId] = it }
        else nebula?.nameless(card.type, card.title)?.firstOrNull { titleKey(it) == key }
    }

    /** [card] with the best of its files now, by the headers that were read of them, or else by the catalog's word or their names (F117, F121). Blocking. */
    fun corrected(card: TitleCard): TitleCard {
        val here = find(card) ?: return card
        val known = nebula?.named(here.titleId).orEmpty() + files(here.titleId)
        if (known.none { FileFactsStore.of(it.uri) != null }) return card.copy(best = here.best.takeIf { it != Quality.UNKNOWN } ?: card.best, hasHdr = here.hasHdr)
        val read = known.map(FileFactsStore::apply)
        // Origin says the best of its files before listing them.
        val unlisted = listOfNotNull(
            if (read.none { it.uri.startsWith("origin:") }) saved(here.type, here.tmdbId)?.let(::originsBest) else null,
            if (read.none { Addons.isOne(it.uri) }) addons?.best(here.type, here.tmdbId) else null,
        )
        return card.copy(best = maxOf(read.maxOf { it.quality }, unlisted.maxOfOrNull { it.first } ?: Quality.UNKNOWN), hasHdr = read.any { it.hdr } || unlisted.any { it.second })
    }

    /**
     * The title of a saved card with its files read, from the providers that are on (standard F7): Origin is asked too for one that
     * none of its lists has brought here, and then it is kept as if it had. Blocking; throws if Origin doesn't answer about that one.
     */
    fun lookUp(card: TitleCard): TitleDetail? {
        if (api != null && card.tmdbId > 0 && known(card.type, card.tmdbId) == null && api.files(card.type, card.tmdbId).isNotEmpty())
            execute("INSERT OR IGNORE INTO titles VALUES(?,?,?,?)", card.type.db, card.tmdbId, origin,
                JSONObject().put("tmdbid", card.tmdbId).put("title", card.title).put("year", card.year).put("poster", card.posterPath))
        return find(card)?.let { detail(it.titleId) }
    }

    /** [credits]: with who made it, which one that was only learnt about doesn't have (standard B336). */
    private fun metadata(c: TitleCard, season: Int = -1, credits: Boolean = false): JSONObject? {
        if (db == null || c.tmdbId <= 0) return null
        val language = askedLanguage(Playback.language())
        val key = Playback.secrets.tmdbKey()
        val cached = keptMetadata(c, language, season)
        if (key == null || (cached != null && (!credits || cached.has(CREDITS)) && System.currentTimeMillis()-cached.optLong("_at") < 86400000)) return cached
        return runCatching { askAbout(c.type, c.tmdbId, language, season, key, credits) }.getOrNull() ?: cached
    }

    /** What TMDB says of a title that no provider here has. Null: no key, or no word of it. Blocking. */
    fun told(type: MediaType, tmdbId: Long): TitleCard? {
        val card = TitleCard(titleIdOf(type, tmdbId), tmdbId, type, "", null, null, null, null, Quality.UNKNOWN, false)
        val m = metadata(card) ?: return null
        val (name, day) = if (type == MediaType.SERIES) "name" to "first_air_date" else "title" to "release_date"
        return card.copy(title = m.text(name) ?: return null, year = m.text(day)?.take(4)?.toIntOrNull(), posterPath = m.text("poster_path"), backdropPath = m.text("backdrop_path"))
    }

    private fun keptMetadata(c: TitleCard, language: String, season: Int = -1): JSONObject? =
        execute("SELECT data FROM metadata WHERE kind=? AND tmdb=? AND language=? AND season=?", c.type.db, c.tmdbId, language, season)
            .firstOrNull()?.let(::JSONObject)

    /** What TMDB says now, kept. Null: it doesn't know it. Blocking; throws if it doesn't answer. */
    private fun askAbout(type: MediaType, id: Long, language: String, season: Int, key: String, credits: Boolean = false): JSONObject? {
        val kind = if (type == MediaType.SERIES) "tv" else "movie"
        val data = askTmdb("$kind/$id" + (if (season < 0) "" else "/season/$season") + "?language=$language" + (if (credits) "&append_to_response=credits" else ""), key) ?: return null
        if (credits) data.keepCredits(type)
        data.put("_at", System.currentTimeMillis())
        execute("INSERT OR REPLACE INTO metadata VALUES(?,?,?,?,?)", type.db, id, language, season, data)
        if (season < 0) facts?.takeIf { it.language == language }?.let { it.of[type to id] = factOf(type, data) }
        return data
    }

    /** In place of everybody who worked in it, whom nothing else is done with. */
    private fun JSONObject.keepCredits(type: MediaType) {
        val all = remove("credits") as? JSONObject
        fun names(list: JSONArray?, most: Int, takes: (JSONObject) -> Boolean = { true }) =
            JSONArray((0 until (list?.length() ?: 0)).asSequence().mapNotNull { list?.optJSONObject(it) }.filter(takes).mapNotNull { it.text("name") }.distinct().take(most).toList())
        val by = if (type == MediaType.SERIES) names(optJSONArray("created_by"), Credits.BY) else names(all?.optJSONArray("crew"), Credits.BY) { it.optString("job") == "Director" }
        put(CREDITS, JSONObject().put("by", by).put("cast", names(all?.optJSONArray("cast"), Credits.CAST)))
    }

    /** TMDB's with a key, the addon's without one. */
    private fun creditsOf(type: MediaType, meta: JSONObject?, told: com.nubusoft.replayer.addon.AddonTitle?): Credits {
        val kept = meta?.optJSONObject(CREDITS)
        fun names(field: String) = kept?.optJSONArray(field)?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
        return if (kept != null) Credits(names("by"), names("cast"), created = type == MediaType.SERIES) else if (told == null || hasKey()) Credits() else Credits(told.directors.take(Credits.BY), told.cast.take(Credits.CAST))
    }

    /** ISO 639-1, from TMDB: null without the user's key. Blocking. */
    fun originalLanguage(c: TitleCard): String? = metadata(c)?.text("original_language")

    private val opened = object : LinkedHashMap<Long, List<Source>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<Source>>?) = size > 4
    }
    fun detail(titleId: Long): TitleDetail? {
        val n = nebula?.detail(titleId)
        val c = n?.card ?: card(titleId) ?: return null
        val r = saved(c.type, c.tmdbId)
        val answer = runCatching { api?.files(c.type, c.tmdbId) }
        synchronized(opened) { opened[titleId] = answer.getOrNull().orEmpty().mapIndexed { i, f -> f.source(i) } }
        val releases = files(titleId)
        val own = network?.title(c.type, c.tmdbId)
        val meta = metadata(c, credits = true)
        // Waited for only when nobody else tells it: an addon that is slow holds up no page (standard B957).
        val here = if (c.type == MediaType.SERIES) n?.seasons.orEmpty().isNotEmpty() || releases.isNotEmpty() else meta != null || n != null
        val said = listed?.run { if (here) said(c.type, c.tmdbId, ask = false).also { addons?.look(c.type, c.tmdbId) } else said(c.type, c.tmdbId, ask = true) }.orEmpty()
        val told = said.firstOrNull()
        val seasons = n?.seasons.orEmpty().associateBy { it.number }.toMutableMap()
        releases.groupBy { it.season }.forEach { (s, files) ->
            val episodes = files.mapNotNull { it.episode }.distinct().size
            if (s != null && s !in seasons && episodes > 0) seasons[s] = SeasonInfo(s, "", null, episodes, null)
        }
        for ((s, count) in airedSeasons(c)) if (s !in seasons) seasons[s] = SeasonInfo(s, "", null, count, null)
        val genres = meta?.optJSONArray("genres") ?: JSONArray()
        val title = meta?.text("title") ?: meta?.text("name") ?: c.title
        return TitleDetail(c.copy(title = title, posterPath = meta?.text("poster_path") ?: c.posterPath,
            backdropPath = meta?.text("backdrop_path") ?: c.backdropPath,
            rating = meta?.optDouble("vote_average")?.takeIf { it > 0 } ?: c.rating ?: told?.rating),
            meta?.text("original_title") ?: meta?.text("original_name") ?: n?.originalTitle ?: own?.original.orEmpty(),
            meta?.text("overview") ?: listOfNotNull(n?.overview, r?.text("overview"), own?.overview).maxByOrNull { it.length }.orEmpty().ifEmpty { told?.overview.orEmpty() },
            meta?.text("release_date") ?: meta?.text("first_air_date") ?: n?.releaseDate ?: r?.text("release_date") ?: own?.date ?: told?.released,
            meta?.optInt("runtime")?.takeIf { it > 0 }?.times(60) ?: n?.durationSec ?: told?.minutes?.times(60),
            (0 until genres.length()).mapNotNull { genres.optJSONObject(it)?.text("name") }.ifEmpty { n?.genres.orEmpty() }.ifEmpty { said.flatMap { it.genres }.let { if (it.isEmpty() || hasKey()) emptyList() else addonGenres(it) } },
            n?.category.orEmpty(), if (n != null) n.collection else meta?.optJSONObject("belongs_to_collection")?.text("name"), n?.imdbId, seasons.values.sortedBy { it.number }, meta?.text("original_language"),
            filesFailed = answer.isFailure && if (c.type == MediaType.MOVIE) nebula?.movieSources(titleId).isNullOrEmpty() && releases.isEmpty() else seasons.isEmpty() && releases.isEmpty(), credits = creditsOf(c.type, meta, told))
    }

    /** What TMDB said of the pictures of addons' titles while this is open. */
    private val pictures = java.util.concurrent.ConcurrentHashMap<Pair<MediaType, Long>, TitleCard>()

    /** [card] with its pictures as far as [pictured] found them, at once. */
    fun withKnownPictures(card: TitleCard): TitleCard = pictures[card.type to card.tmdbId]?.let { card.withPictures(it.posterPath, it.backdropPath) } ?: card

    /**
     * [card] with TMDB's pictures if it is an addon's title without any (standard F167): those of the catalogs here, else TMDB is asked
     * with the user's key, once. Never any other host. Blocking.
     */
    fun pictured(card: TitleCard): TitleCard {
        if (card.posterPath != null || card.tmdbId <= 0) return card
        val titles = listed ?: return card
        fun here() = titles.card(card.type, card.tmdbId)?.let(::joined)
        val found = here() ?: return card
        if (found.posterPath == null && !titles.knowsPictures(card.type, card.tmdbId)) {
            val language = askedLanguage(Playback.language())
            val told = keptMetadata(card, language) ?: Playback.secrets.tmdbKey()?.let { key ->
                try { askAbout(card.type, card.tmdbId, language, -1, key) } catch (_: IOException) { return card }
            } ?: if (hasKey()) null else return card
            titles.keepPictures(card.type, card.tmdbId, told)
        }
        here()?.takeIf { it.posterPath != null }?.let { pictures[card.type to card.tmdbId] = it }
        return withKnownPictures(card)
    }

    /** What is known here of a title, asking nobody: for a grid, where the focus passes over many ([detail] asks Origin and TMDB). Blocking. */
    fun glance(card: TitleCard): Glance {
        val c = find(card) ?: card
        val n = nebula?.detail(c.titleId)
        val meta = if (db == null || c.tmdbId <= 0) null else keptMetadata(c, askedLanguage(Playback.language()))
        val own = network?.title(c.type, c.tmdbId)
        return Glance(
            corrected(c).copy(rating = meta?.optDouble("vote_average")?.takeIf { it > 0 } ?: c.rating),
            meta?.text("overview") ?: listOfNotNull(n?.overview, saved(c.type, c.tmdbId)?.text("overview"), own?.overview).maxByOrNull { it.length }.orEmpty()
                .ifEmpty { listed?.said(c.type, c.tmdbId, ask = false)?.firstOrNull()?.overview.orEmpty() },
            meta?.optInt("runtime")?.takeIf { it > 0 }?.times(60) ?: n?.durationSec,
            n?.seasons?.count { it.number > 0 }?.takeIf { it > 0 } ?: meta?.optInt("number_of_seasons") ?: 0,
            if (c.type == MediaType.MOVIE) movieSources(c.titleId) else emptyList(),
            creditsOf(c.type, meta, listed?.said(c.type, c.tmdbId, ask = false)?.firstOrNull()),
        )
    }

    /**
     * The episodes that have aired of a series that an addon lists, by season (standard B956): those that the addons say, or else TMDB's, as
     * an addon doesn't say which it has files of. None of any other series, whose providers list theirs. It asks nobody but TMDB.
     */
    private fun aired(c: TitleCard): Map<Int, List<Int>>? {
        val said = listed?.said(MediaType.SERIES, c.tmdbId, ask = false)?.flatMap { it.videos }.orEmpty().ifEmpty { return null }
        val today = LocalDate.now().toString()
        return said.filter { it.released == null || it.released <= today }.groupBy({ it.season }, { it.episode }).mapValues { it.value.distinct() }
    }

    private fun byAddon(c: TitleCard) = c.type == MediaType.SERIES && c.tmdbId > 0 && (listed?.card(c.type, c.tmdbId) != null || known(c.type, c.tmdbId) == null && c.titleId in sought.keys)

    /** The seasons of [aired], with how many episodes each has. */
    private fun airedSeasons(c: TitleCard): Map<Int, Int> {
        if (!byAddon(c)) return emptyMap()
        aired(c)?.let { all -> return all.mapValues { it.value.size } }
        val seasons = metadata(c)?.optJSONArray("seasons") ?: return emptyMap()
        val today = LocalDate.now().toString()
        return (0 until seasons.length()).mapNotNull(seasons::optJSONObject)
            .filter { it.optInt("episode_count") > 0 && it.text("air_date")?.let { day -> day <= today } == true }.associate { it.optInt("season_number") to it.optInt("episode_count") }
    }

    private fun airedEpisodes(c: TitleCard, season: Int): List<Int> {
        if (!byAddon(c)) return emptyList()
        aired(c)?.let { return it[season].orEmpty() }
        if (season !in airedSeasons(c)) return emptyList()
        val episodes = metadata(c, season)?.optJSONArray("episodes") ?: return emptyList()
        val today = LocalDate.now().toString()
        return (0 until episodes.length()).mapNotNull(episodes::optJSONObject).filter { it.text("air_date")?.let { day -> day <= today } == true }.map { it.optInt("episode_number") }
    }

    /** Asks the addons for the files of a film or an episode, those that weren't (standard B957). Blocking. */
    fun askAddons(card: TitleCard, season: Int?, episode: Int?) {
        if (card.tmdbId > 0) addons?.let { a -> runBlocking { a.ask(FilesOf(card.type, card.tmdbId, season, episode)) } }
    }

    /** Whether some addon can be asked for files of [type]: then an episode without any may have them. */
    fun canAsk(type: MediaType) = addons?.givesFiles(type) == true

    /** Whether some addon that could have them hasn't been asked for the files of this episode. */
    fun unasked(card: TitleCard, season: Int?, episode: Int?) =
        card.tmdbId > 0 && addons?.state(FilesOf(card.type, card.tmdbId, season, episode)).let { it == Asked.NOT || it == Asked.WAITING }

    /** Origin's of a title that was opened, those of the user's servers and those that the addons were asked for. */
    private fun files(id: Long): List<Source> =
        synchronized(opened) { opened[id].orEmpty() } + (if (network == null && addons?.givesFiles != true) null else card(id)?.let { c -> network?.sources(c.type, c.tmdbId).orEmpty() + addons?.filesOfAny(c.type, c.tmdbId).orEmpty() }).orEmpty()

    /** What belongs to no one episode of a series (standard B334): what holds a whole season, by its number, then what can't be told. */
    fun others(id: Long): List<Source> =
        files(id).filter { it.season == null || it.episode == null }.sortedBy { it.season ?: Int.MAX_VALUE }.map(FileFactsStore::apply)
    fun movieSources(titleId: Long) = (nebula?.movieSources(titleId).orEmpty() + files(titleId)).map(FileFactsStore::apply)
    /** [withoutFiles]: also those that are only known to have aired, which can mean asking TMDB for the season. */
    fun episodes(titleId: Long, season: Int, withoutFiles: Boolean = true): List<Episode> {
        val all = nebula?.episodes(titleId, season).orEmpty().flatMap { it.sources } + files(titleId).filter { it.season == season }
        val files = all.filter { it.episode != null }.groupBy { it.episode!! }
        val listed = (if (withoutFiles) card(titleId) else null)?.let { airedEpisodes(it, season) }.orEmpty().associateWith { emptyList<Source>() }
        return (listed + files).toSortedMap().map { (e, s) -> Episode(season, e, s.map(FileFactsStore::apply)) }
    }

    /** The next season with files of episodes, whatever its number (B660). */
    fun seasonAfter(titleId: Long, season: Int): Int? =
        (listOfNotNull(nebula?.seasonAfter(titleId, season)) + files(titleId).filter { it.episode != null }.mapNotNull { it.season }.filter { it > season } +
            card(titleId)?.let(::airedSeasons).orEmpty().keys.filter { it > season }).minOrNull()

    /** What is told of each episode of [season], by its number. Blocking. */
    fun episodeInfo(id: Long, season: Int): Map<Int, EpisodeInfo> {
        val card = card(id) ?: return emptyMap()
        val data = metadata(card, season)?.optJSONArray("episodes")
            ?: return listed?.said(card.type, card.tmdbId, ask = false).orEmpty().flatMap { it.videos }.filter { it.season == season && it.title.isNotEmpty() }.associate { it.episode to EpisodeInfo(it.title) }
        return (0 until data.length()).mapNotNull { data.optJSONObject(it) }
            .associate { it.optInt("episode_number") to EpisodeInfo(it.optString("name"), it.optInt("runtime").takeIf { m -> m > 0 }) }
    }
}
