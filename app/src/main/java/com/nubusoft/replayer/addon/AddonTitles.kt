// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.catalog.TmdbImages
import com.nubusoft.replayer.nebula.ResolveException
import com.nubusoft.replayer.net.HttpResult
import com.nubusoft.replayer.network.TitleSearch
import com.nubusoft.replayer.network.titleIdOf
import com.nubusoft.replayer.network.wordsOf
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/** What TMDB and the catalog on the device say of the ids of a title (standard F166). */
class IdSources(
    /** The TMDB ids of those IMDb ids that a catalog on the device has. */
    val here: (type: MediaType, ids: Collection<String>) -> Map<String, Long> = { _, _ -> emptyMap() },
    val hereImdb: (type: MediaType, tmdb: Long) -> String? = { _, _ -> null },
    /** Whether TMDB can be asked. */
    val hasKey: () -> Boolean = { false },
    /** The one that TMDB is asked in. */
    val language: () -> String = { "en-US" },
    /** A path of TMDB's API. Null: there is no such thing. Throws if it doesn't answer. */
    val tmdb: (path: String) -> JSONObject? = { null },
)

/**
 * The titles that the addons' lists have brought, kept on the device under each addon's own id, never its address (standard B950 to B954,
 * F166, F167, F171). [on]: those that are asked for titles, in the person's order. Blocking, any thread but the main one.
 */
class AddonTitles(
    file: File, private val client: AddonClient, private val on: () -> List<Addon>, var ids: IdSources = IdSources(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** How many titles of each addon are kept (F175). */
    private val most: Int = 50_000,
) : AutoCloseable {
    private val db by lazy { BundledSQLiteDriver().open(file.path).also(::create) }

    private fun create(db: SQLiteConnection) {
        fun run(sql: String) = db.prepare(sql).use { it.step() }
        run("CREATE TABLE IF NOT EXISTS titles(addon TEXT, kind TEXT, tmdb INTEGER, words TEXT, data TEXT, PRIMARY KEY(addon,kind,tmdb))")
        run("CREATE TABLE IF NOT EXISTS pages(addon TEXT, list TEXT, kind TEXT, pos INTEGER, tmdb INTEGER, PRIMARY KEY(addon,list,kind,pos))")
        // [next]: how many items were received; [unknown]: how many of them were left out for want of a TMDB id; [last]: what the last page was.
        run("CREATE TABLE IF NOT EXISTS lists(addon TEXT, list TEXT, kind TEXT, next INTEGER, done INTEGER, until INTEGER, unknown INTEGER, last TEXT, PRIMARY KEY(addon,list,kind))")
        // Whose word it is: an addon's, for itself alone, or TMDB's (empty). A tmdb of 0, or an empty imdb: TMDB knows none. [BY_NAME]: TMDB's
        // about a name and its year, in the place of the imdb.
        run("CREATE TABLE IF NOT EXISTS ids(who TEXT, kind TEXT, imdb TEXT, tmdb INTEGER, at INTEGER, PRIMARY KEY(who,kind,imdb,tmdb))")
        run("CREATE INDEX IF NOT EXISTS ids_tmdb ON ids(kind, tmdb)")
        run("CREATE TABLE IF NOT EXISTS metas(addon TEXT, kind TEXT, tmdb INTEGER, data TEXT, until INTEGER, PRIMARY KEY(addon,kind,tmdb))")
        // TMDB's own of a title whose addon gives none that is taken (F167); without a poster: TMDB has none.
        run("CREATE TABLE IF NOT EXISTS pictures(kind TEXT, tmdb INTEGER, poster TEXT, backdrop TEXT, at INTEGER, PRIMARY KEY(kind,tmdb))")
        // The best of the files it had when it was asked (B953).
        run("CREATE TABLE IF NOT EXISTS best(addon TEXT, kind TEXT, tmdb INTEGER, quality INTEGER, hdr INTEGER, PRIMARY KEY(addon,kind,tmdb))")
    }

    private fun run(sql: String, vararg args: Any?) { query(sql, *args) { } }

    @Synchronized
    private fun <T> query(sql: String, vararg args: Any?, read: (SQLiteStatement) -> T): List<T> = db.prepare(sql).use { st ->
        args.forEachIndexed { i, v -> when (v) { null -> st.bindNull(i + 1); is Number -> st.bindLong(i + 1, v.toLong()); else -> st.bindText(i + 1, v.toString()) } }
        buildList { while (st.step()) add(read(st)) }
    }

    @Synchronized
    private fun together(changes: () -> Unit) {
        run("BEGIN IMMEDIATE")
        try { changes(); run("COMMIT") } catch (e: Exception) { run("ROLLBACK"); throw e }
    }

    @Synchronized override fun close() = db.close()

    /** Those of the addons that aren't among [addons] any more go. */
    fun keepOnly(addons: Collection<String>) {
        val tables = listOf("titles", "pages", "lists", "metas", "best")
        val gone = query(tables.joinToString(" UNION ") { "SELECT addon FROM $it" } + " UNION SELECT who FROM ids WHERE who NOT IN ('','$BY_NAME')") { it.getText(0) } - addons.toSet()
        if (gone.isNotEmpty()) together { for (id in gone) { tables.forEach { run("DELETE FROM $it WHERE addon=?", id) }; run("DELETE FROM ids WHERE who=?", id) } }
    }

    // Lists

    /** One list of an addon, as far as it was asked. */
    private inner class Kept(val addon: Addon, val list: AddonList) {
        private val state = query("SELECT next, done, until, unknown, last FROM lists WHERE addon=? AND list=? AND kind=?", addon.id, list.id, list.type.db) { st ->
            listOf(st.getLong(0), st.getLong(1), st.getLong(2), st.getLong(3)) to st.getText(4)
        }.firstOrNull()
        val asked = state != null
        val next = state?.first?.get(0)?.toInt() ?: 0
        val last = state?.second.orEmpty()
        val unknown = state?.first?.get(3)?.toInt() ?: 0
        /** To be asked for again from its beginning: also once a key can tell what was left out. */
        val stale = state == null || state.first[2] <= clock() || unknown > 0 && ids.hasKey() || renewed?.contains(key) == false
        val titles by lazy { query("SELECT tmdb FROM pages WHERE addon=? AND list=? AND kind=? ORDER BY pos", addon.id, list.id, list.type.db) { it.getLong(0) } }
        /** There may be more after what is here. One that failed is left out, and the rest go on (B951). */
        val goesOn = state != null && state.first[1] == 0L && !failed.containsKey(this.key)
        val key get() = Triple(addon.id, list.type, list.id)
    }

    private val failed = ConcurrentHashMap<Triple<String, MediaType, String>, Long>()
    /** Since [forget], the lists that were asked again. Null: nothing was forgotten. */
    @Volatile private var renewed: MutableSet<Triple<String, MediaType, String>>? = null

    /**
     * What the lists can show changed (the TMDB key, or the addons): no failure and no stop counts any longer, and each list is asked again from
     * its first page the next time something wants it (F181). What was kept stays until then.
     */
    fun forget() {
        renewed = ConcurrentHashMap.newKeySet()
        failed.clear()
    }

    /** Whether a list of [type] failed long enough ago to be asked again (F181). */
    fun retries(type: MediaType): Boolean = on().any { a -> failed.any { (key, at) -> key.first == a.id && key.second == type && clock() - at !in 0 until AddonClient.FAILED } }

    private fun listsOf(addon: Addon, type: MediaType) = addon.manifest.lists.filter { it.type == type && it.shows }.map { Kept(addon, it) }
    private fun mixOf(lists: List<Kept>) = mixed(lists.map { it.titles }, lists.map { it.goesOn })

    /** What each addon has of [type], in the one order that it has (B951), with what was kept: it asks nobody. */
    fun lists(type: MediaType, limit: Int): List<List<TitleCard>> = on().map { a ->
        val wanted = mixOf(listsOf(a, type)).titles.take(limit)
        cards(a, type, wanted).let { cards -> wanted.mapNotNull(cards::get) }
    }

    /** Each list that has a row of its own on Home (standard B992), in the order of the rows: of each addon, the first with titles. */
    fun rows(): List<OwnRow> = on().filter { it.on(Part.ROWS) }.flatMap { a ->
        MediaType.entries.asSequence().flatMap { type -> a.manifest.lists.filter { it.type == type && it.shows } }.filter { Kept(a, it).titles.isNotEmpty() }.take(MOST_ROWS).toList().map { OwnRow(a.id, a.manifest.name, it) }
    }

    private fun kept(row: OwnRow) = on().firstOrNull { it.id == row.addon && it.on(Part.ROWS) }?.let { Kept(it, row.list) }

    /** The first [limit] titles of a list in the addon's own order, with what was kept: it asks nobody. */
    fun titles(row: OwnRow, limit: Int): List<TitleCard> {
        val of = kept(row) ?: return emptyList()
        val wanted = of.titles.take(limit)
        return cards(of.addon, row.list.type, wanted).let { cards -> wanted.mapNotNull(cards::get) }
    }

    fun goesOn(row: OwnRow): Boolean = kept(row)?.goesOn == true

    /** Asks for as much of a list as its first [count] titles. */
    fun ask(row: OwnRow, count: Int) {
        repeat(MOST_PAGES) {
            val of = kept(row)?.takeIf { it.goesOn && it.titles.size < count } ?: return
            fetch(of, of.next)
        }
    }

    /** Every title of each addon, those that its lists began with first. */
    fun known(type: MediaType): List<List<Long>> = on().map { a ->
        (query("SELECT tmdb FROM pages WHERE addon=? AND kind=? GROUP BY tmdb ORDER BY MIN(pos)", a.id, type.db) { it.getLong(0) } +
            query("SELECT tmdb FROM titles WHERE addon=? AND kind=?", a.id, type.db) { it.getLong(0) }).distinct()
    }

    /** What each addon that gives titles has of [wanted], one answer for each of its lists. */
    fun of(type: MediaType, wanted: List<List<Long>>): List<Map<Long, TitleCard>> = on().zip(wanted).map { (a, ids) -> cards(a, type, ids) }

    private fun cards(addon: Addon, type: MediaType, ids: List<Long>): Map<Long, TitleCard> =
        ids.chunked(500).flatMap { some -> cards(addon, type, " AND t.tmdb IN (${some.joinToString(",")})") }.associateBy { it.tmdbId }

    /** Whether any of the lists of [type] may have more. */
    fun goesOn(type: MediaType): Boolean = on().any { a -> listsOf(a, type).any { it.goesOn } }

    /**
     * Asks the addons for as much of their lists of [type] as decides the first [count] titles of each. [again]: from the beginning, those
     * that aren't good any longer (F171).
     */
    fun ask(type: MediaType, count: Int, again: Boolean) { allOf(on().map { a -> { ask(a, type, count, again) } }) }

    /** How many more ids TMDB may be asked about, of each addon's films or series, until its lists are read again (F175). */
    private val asks = ConcurrentHashMap<Pair<String, MediaType>, AtomicInteger>()

    private fun ask(addon: Addon, type: MediaType, count: Int, again: Boolean) {
        if (again) {
            asks[addon.id to type] = AtomicInteger(TMDB_MOST)
            for ((key, at) in failed) if (key.first == addon.id && key.second == type && clock() - at !in 0 until AddonClient.FAILED) failed.remove(key)
            allOf(listsOf(addon, type).filter { it.stale && !failed.containsKey(it.key) }.map { { fetch(it, 0) } })
        }
        // Bounded: an addon could go on for ever without anything that is new.
        repeat(MOST_PAGES) {
            val lists = listsOf(addon, type)
            val mix = mixOf(lists)
            if (mix.titles.size >= count) return
            val short = lists.filter { it.goesOn && it.titles.size <= mix.round }.ifEmpty { return }
            allOf(short.map { { fetch(it, it.next) } })
        }
    }

    private fun fetch(of: Kept, skip: Int) {
        val (addon, list) = of.addon to of.list
        val asked = renewed
        val hadKey = ids.hasKey()
        val answer = try { client.list(addon, list, skip) } catch (_: ResolveException) { null }
        val page = answer?.let { pageOf(it.body, list.type) }
        if (page == null) { if (asked === renewed) failed[of.key] = clock(); return }
        val found = tmdbOf(addon, list.type, page.titles, asks.getOrPut(addon.id to list.type) { AtomicInteger(TMDB_MOST) })
        val name = hash(page.titles.joinToString("\n") { it.own } + "\n${page.received}")
        val until = if (found.failed) clock() + AddonClient.FAILED else goodFor(answer)
        // What was asked before [forget] says nothing of after it.
        if (asked !== renewed) return
        // A list may have been removed with its addon meanwhile.
        if (on().none { it.id == addon.id && it.address == addon.address }) return
        together {
            if (skip == 0) run("DELETE FROM pages WHERE addon=? AND list=? AND kind=?", addon.id, list.id, list.type.db)
            val here = if (skip == 0) emptySet() else of.titles.toSet()
            val new = found.titles.filter { (id) -> id !in here }.distinctBy { it.first }
            keep(addon, found.titles)
            new.forEachIndexed { i, (id) -> run("INSERT OR REPLACE INTO pages VALUES(?,?,?,?,?)", addon.id, list.id, list.type.db, here.size + i, id) }
            // Also at a page that is the one before: an addon may take no notice of where it is asked to begin.
            val done = !list.pages || page.received == 0 || skip > 0 && (name == of.last || new.isEmpty() && found.unknown == 0) ||
                // None of it can be shown, and nor can what follows, until something changes: asking on for nothing makes an addon refuse (F181).
                found.titles.isEmpty() && !found.failed && (!hadKey || page.titles.isEmpty())
            run("INSERT OR REPLACE INTO lists VALUES(?,?,?,?,?,?,?,?)", addon.id, list.id, list.type.db, skip + page.received, if (done) 1 else 0,
                if (skip == 0) until else query("SELECT until FROM lists WHERE addon=? AND list=? AND kind=?", addon.id, list.id, list.type.db) { it.getLong(0) }.firstOrNull() ?: until,
                found.unknown + if (skip == 0) 0 else of.unknown, name)
        }
        if (skip == 0) asked?.add(of.key)
    }

    private fun goodFor(answer: HttpResult) = clock() + AddonClient.lasts(answer.cacheControl, AddonClient.LISTS, AddonClient.LISTS_SILENT)

    private fun keep(addon: Addon, titles: List<Pair<Long, AddonTitle>>) {
        for ((id, t) in titles.distinctBy { it.first }) {
            // One that the addon itself says is this title has the place, and is what it is asked by.
            if (t.id.isOwn && listed(addon, t.type, id)?.id?.isOwn == false) continue
            run("INSERT OR REPLACE INTO titles VALUES(?,?,?,?,?)", addon.id, t.type.db, id, " " + wordsOf(t.name).joinToString(" "), t.copy(videos = emptyList()).toJson())
        }
        onlyMost("titles", "addon", addon)
        onlyMost("ids", "who", addon)
    }

    /** Each time a row is written it goes to the end, so the first ones are those not seen for the longest. */
    private fun onlyMost(table: String, of: String, addon: Addon) {
        val over = query("SELECT COUNT(*) FROM $table WHERE $of=?", addon.id) { it.getLong(0) }.first() - most
        if (over > 0) run("DELETE FROM $table WHERE rowid IN (SELECT rowid FROM $table WHERE $of=? ORDER BY rowid LIMIT ?)", addon.id, over)
    }

    /** Whether something of [type], or of any, was kept of the addons that are on. */
    fun hasKept(): Boolean = on().any { a -> query("SELECT 1 FROM pages WHERE addon=? LIMIT 1", a.id) { }.isNotEmpty() }

    /** Whether any of the addons answers now. */
    fun answers(): Boolean {
        for (type in MediaType.entries) ask(type, 1, again = true)
        return on().any { a -> MediaType.entries.any { type -> listsOf(a, type).any { it.asked } } }
    }

    /** Whether the addons list films or series (null: either) and all of them are left out for want of a TMDB key (F181). */
    fun needsKey(type: MediaType?): Boolean = !ids.hasKey() && (type?.let(::listOf) ?: MediaType.entries).let { types ->
        val lists = on().flatMap { a -> types.flatMap { listsOf(a, it) } }
        lists.any { it.unknown > 0 } && lists.all { it.titles.isEmpty() }
    }

    /** Whether titles of [addon] were left out that a TMDB key would tell (F166). */
    fun needsKey(addon: Addon): Boolean = !ids.hasKey() && query("SELECT 1 FROM lists WHERE addon=? AND unknown>0 LIMIT 1", addon.id) { }.isNotEmpty()

    /** Each addon that searches is asked for [words], a request for each type, the first page (B954). What it finds is kept, for [search] to find. Whether there was any. */
    fun seek(words: String): Boolean = allOf(on().flatMap { a ->
        MediaType.entries.mapNotNull { type -> a.manifest.lists.firstOrNull { it.type == type && it.searches }?.let { list -> {
            val page = try { pageOf(client.list(a, list, words = words).body, type) } catch (_: ResolveException) { null }
            val found = page?.let { tmdbOf(a, type, it.titles, AtomicInteger(TMDB_MOST)) }?.titles.orEmpty()
            if (found.isNotEmpty()) together { keep(a, found) }
            found.isNotEmpty()
        } } }
    }).any { it }

    val searches get() = on().any { a -> a.manifest.lists.any { it.searches } }

    /** Those kept with every word of [words] at the beginning of one of theirs. */
    fun search(words: String): List<TitleCard> {
        val each = wordsOf(words).take(8).ifEmpty { return emptyList() }
        return on().flatMap { a -> MediaType.entries.flatMap { type -> cards(a, type, each.joinToString("") { " AND t.words LIKE ?" }, *each.map { "% $it%" }.toTypedArray()) } }
            .distinctBy { it.type to it.tmdbId }
    }

    // Titles

    private fun cards(addon: Addon, type: MediaType, where: String, vararg args: Any): List<TitleCard> =
        query("SELECT t.tmdb, t.data, COALESCE(b.quality,0), COALESCE(b.hdr,0), p.poster, p.backdrop FROM titles t LEFT JOIN best b USING(addon,kind,tmdb) LEFT JOIN pictures p USING(kind,tmdb) WHERE t.addon=? AND t.kind=?$where", addon.id, type.db, *args) { st ->
            titleOf(JSONObject(st.getText(1)), type)?.let { card(st.getLong(0), it).copy(best = Quality.ofRank(st.getLong(2).toInt()), hasHdr = st.getLong(3) != 0L)
                .withPictures(if (st.isNull(4)) null else st.getText(4), if (st.isNull(5)) null else st.getText(5)) }
        }.filterNotNull()

    private fun card(id: Long, t: AddonTitle) = TitleCard(titleIdOf(t.type, id), id, t.type, t.name, t.year, t.poster, t.backdrop, t.rating, Quality.UNKNOWN, false)

    /** Keeps what [told] of TMDB says are the pictures of a title. Null: it doesn't know the title. */
    internal fun keepPictures(type: MediaType, tmdb: Long, told: JSONObject?) {
        fun path(field: String) = told?.text(field)?.takeIf { TmdbImages.poster(it) != null }
        run("INSERT OR REPLACE INTO pictures VALUES(?,?,?,?,?)", type.db, tmdb, path("poster_path"), path("backdrop_path"), clock())
    }

    /** Whether TMDB said what the pictures of a title are: for good, and that it has none, for a while. */
    internal fun knowsPictures(type: MediaType, tmdb: Long): Boolean =
        query("SELECT poster IS NOT NULL, at FROM pictures WHERE kind=? AND tmdb=?", type.db, tmdb) { it.getLong(0) != 0L || clock() - it.getLong(1) in 0 until MISS_MS }.any { it }

    /** As the first of the addons that has it says, with the best of what any of them had (B953, B961). */
    fun card(type: MediaType, tmdb: Long): TitleCard? {
        val all = on().flatMap { cards(it, type, " AND t.tmdb=?", tmdb) }
        return all.firstOrNull()?.withPictures(all.firstNotNullOfOrNull { it.posterPath }, all.firstNotNullOfOrNull { it.backdropPath })?.copy(best = all.maxOf { it.best }, hasHdr = all.any { it.hasHdr })
    }

    /** The best of its files, once they were asked for, whoever the title came from. */
    fun best(type: MediaType, tmdb: Long, from: Collection<Addon>): Pair<Quality, Boolean>? {
        val all = from.flatMap { a -> query("SELECT quality, hdr FROM best WHERE addon=? AND kind=? AND tmdb=?", a.id, type.db, tmdb) { Quality.ofRank(it.getLong(0).toInt()) to (it.getLong(1) != 0L) } }
        return if (all.isEmpty()) null else all.maxOf { it.first } to all.any { it.second }
    }

    /** [quality] and [hdr]: of the files that [addon] has for it now. Of a series, one episode's say nothing against another's. */
    fun noteBest(addon: Addon, type: MediaType, tmdb: Long, quality: Quality, hdr: Boolean) {
        val before = if (type == MediaType.SERIES) best(type, tmdb, listOf(addon)) else null
        run("INSERT OR REPLACE INTO best VALUES(?,?,?,?,?)", addon.id, type.db, tmdb, maxOf(quality, before?.first ?: Quality.UNKNOWN).rank, if (hdr || before?.second == true) 1 else 0)
    }

    /** Every title, by TMDB's id. */
    fun ids(): Map<MediaType, Set<Long>> = MediaType.entries.associateWith { type ->
        on().flatMapTo(HashSet()) { a -> query("SELECT tmdb FROM titles WHERE addon=? AND kind=?", a.id, type.db) { it.getLong(0) } }
    }

    /** The genres of each title of [type] that the addons give any of, as they write them. */
    fun genres(type: MediaType): Map<Long, List<String>> = on().flatMap { a ->
        listOf("titles", "metas").flatMap { from ->
            query("SELECT tmdb, json_extract(data,'$.genres') FROM $from WHERE addon=? AND kind=? AND json_array_length(data,'$.genres')>0", a.id, type.db) { st ->
                val names = JSONArray(st.getText(1))
                st.getLong(0) to List(names.length(), names::getString)
            }
        }
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.flatten().distinct() }

    /** What the addons say of a title, the first of them that has it first: its details if they give any, else what their lists said. [ask]: them too, if what is kept isn't good any longer. */
    internal fun said(type: MediaType, tmdb: Long, ask: Boolean): List<AddonTitle> = allOf(on().map { a -> { details(a, type, tmdb, ask) } }).filterNotNull()

    /** The episodes that [addon] itself lists of a series. */
    internal fun videos(addon: Addon, tmdb: Long): List<AddonVideo> = details(addon, MediaType.SERIES, tmdb, ask = false)?.videos.orEmpty()

    private fun details(addon: Addon, type: MediaType, tmdb: Long, ask: Boolean): AddonTitle? {
        val listed = listed(addon, type, tmdb) ?: return null
        val (kept, until) = query("SELECT data, until FROM metas WHERE addon=? AND kind=? AND tmdb=?", addon.id, type.db, tmdb) { titleOf(JSONObject(it.getText(0)), type) to it.getLong(1) }.firstOrNull() ?: (null to 0L)
        if (!ask || until > clock() || addon.manifest.meta?.takes(type, listed.own) != true) return kept ?: listed
        val answer = try { client.meta(addon, type, listed.own) } catch (_: ResolveException) { return kept ?: listed }
        // It must be of the title it was asked about: one's episodes in another's place would play the wrong thing.
        val told = jsonOf(answer.body)?.optJSONObject("meta")?.let { titleOf(it, type) }?.takeIf { it.own == listed.own } ?: return kept ?: listed
        run("INSERT OR REPLACE INTO metas VALUES(?,?,?,?,?)", addon.id, type.db, tmdb, told.toJson(), goodFor(answer))
        return told
    }

    private fun listed(addon: Addon, type: MediaType, tmdb: Long): AddonTitle? =
        query("SELECT data FROM titles WHERE addon=? AND kind=? AND tmdb=?", addon.id, type.db, tmdb) { titleOf(JSONObject(it.getText(0)), type) }.firstOrNull()

    // Ids

    /** The id of [addon]'s own that it has a title by, which only its name and year placed (F166). */
    internal fun ownId(addon: Addon, type: MediaType, tmdb: Long): String? = listed(addon, type, tmdb)?.takeIf { it.id.isOwn }?.own

    /** The id that [addon] lists a title by, which its item's IMDb id told and not that one (F166). */
    internal fun listedId(addon: Addon, type: MediaType, tmdb: Long): String? = listed(addon, type, tmdb)?.takeIf { it.id.imdb != null && it.own != it.id.imdb }?.own

    private class Found(val titles: List<Pair<Long, AddonTitle>>, val unknown: Int, val failed: Boolean)

    /** [titles] with their TMDB ids, by what tells them first (F166). [asks]: how many TMDB may still be asked about; the rest are unknown. */
    private fun tmdbOf(addon: Addon, type: MediaType, titles: List<AddonTitle>, asks: AtomicInteger): Found {
        fun <T> List<T>.asked() = take(asks.getAndUpdate { maxOf(0, it - size) })
        val known = HashMap<String, Long>()
        for (t in titles) if (t.id.tmdb != null && t.id.imdb != null) {
            known[t.id.imdb] = t.id.tmdb
            run("INSERT OR REPLACE INTO ids VALUES(?,?,?,?,?)", addon.id, type.db, t.id.imdb, t.id.tmdb, clock())
        }
        fun missing() = titles.mapNotNull { t -> t.id.imdb.takeIf { t.id.tmdb == null && it !in known } }.distinct()
        missing().ifEmpty { null }?.let { known += ids.here(type, it) }
        for (imdb in missing()) toldTmdb(type, imdb)?.let { known[imdb] = it }
        var failed = false
        val unasked = missing()
        if (unasked.isNotEmpty() && ids.hasKey()) for (some in unasked.asked().chunked(TMDB_AT_ONCE)) {
            val answers = allOf(some.map { imdb -> { imdb to runCatching { findTmdb(type, imdb) }.onFailure { if (it is InterruptedException) throw it } } })
            for ((imdb, id) in answers) if (id.isSuccess) known[imdb] = id.getOrThrow() else failed = true
            // It doesn't answer: nor will it about the rest.
            if (failed) break
        }
        val placed = HashMap<AddonTitle, Long>()
        val own = titles.filter { it.id.isOwn && it.outYear != null && wordsOf(it.name).isNotEmpty() }
        own.forEach { t -> toldTmdb(type, nameKey(t), BY_NAME)?.let { placed[t] = it } }
        if (ids.hasKey() && !failed) for (some in own.filter { it !in placed }.asked().chunked(TMDB_AT_ONCE)) {
            val answers = allOf(some.map { t -> { t to runCatching { place(t) }.onFailure { if (it is InterruptedException) throw it } } })
            for ((t, id) in answers) if (id.isSuccess) placed[t] = id.getOrThrow() else failed = true
            if (failed) break
        }
        // What their ids tell goes first: the same title may be there by its name too.
        val found = titles.mapNotNull { t -> (t.id.tmdb ?: known[t.id.imdb] ?: placed[t])?.takeIf { it > 0 }?.let { it to t } }
        val told = found.filter { !it.second.id.isOwn }.map { it.first }.toSet()
        return Found(found.filter { (id, t) -> !t.id.isOwn || id !in told }, unasked.count { it !in known } + own.count { it !in placed }, failed)
    }

    /** What TMDB said of [imdb] before: 0, that it knows none. */
    private fun toldTmdb(type: MediaType, imdb: String, who: String = ""): Long? =
        query("SELECT tmdb, at FROM ids WHERE who=? AND kind=? AND imdb=? ORDER BY tmdb DESC", who, type.db, imdb) { it.getLong(0) to it.getLong(1) }.firstOrNull { (id, at) -> id > 0 || clock() - at in 0 until MISS_MS }?.first

    private fun nameKey(t: AddonTitle) = wordsOf(t.name).joinToString(" ") + "|" + t.outYear

    /** The one title of TMDB's with the name of [t] and its year, give or take one: of several, or of none, nothing (0), as a wrong one would have its pictures and marks. */
    private fun place(t: AddonTitle): Long {
        val name = wordsOf(t.name)
        val same = TitleSearch(ids.language(), ids.tmdb).page(t.type, t.name).filter { f ->
            (wordsOf(f.title) == name || wordsOf(f.original) == name) && f.year?.let { abs(it - t.outYear!!) <= 1 } == true
        }.distinctBy { it.id }
        val id = same.singleOrNull()?.id ?: 0
        run("DELETE FROM ids WHERE who=? AND kind=? AND imdb=?", BY_NAME, t.type.db, nameKey(t))
        run("INSERT OR REPLACE INTO ids VALUES(?,?,?,?,?)", BY_NAME, t.type.db, nameKey(t), id, clock())
        return id
    }

    private fun findTmdb(type: MediaType, imdb: String): Long {
        val all = ids.tmdb("find/$imdb?external_source=imdb_id&language=${ids.language()}")?.optJSONArray(if (type == MediaType.SERIES) "tv_results" else "movie_results")
        val first = all?.optJSONObject(0)
        val id = first?.optLong("id")?.takeIf { it in 1..Int.MAX_VALUE.toLong() } ?: 0
        if (id > 0) keepPictures(type, id, first)
        run("INSERT OR REPLACE INTO ids VALUES('',?,?,?,?)", type.db, imdb, id, clock())
        return id
    }

    /** The IMDb id that [addon] takes a title by; null if nothing tells it. Throws [IOException] if TMDB doesn't answer. */
    fun imdbOf(addon: Addon, type: MediaType, tmdb: Long): String? {
        query("SELECT data FROM titles WHERE addon=? AND kind=? AND tmdb=?", addon.id, type.db, tmdb) { titleOf(JSONObject(it.getText(0)), type)?.id?.imdb }.firstOrNull()?.let { return it }
        query("SELECT imdb FROM ids WHERE who=? AND kind=? AND tmdb=?", addon.id, type.db, tmdb) { it.getText(0) }.firstOrNull()?.let { return it }
        ids.hereImdb(type, tmdb)?.takeIf(::isImdb)?.let { return it }
        val told = query("SELECT imdb, at FROM ids WHERE who='' AND kind=? AND tmdb=? ORDER BY imdb DESC", type.db, tmdb) { it.getText(0) to it.getLong(1) }
        told.firstOrNull { (imdb, at) -> imdb.isNotEmpty() || clock() - at in 0 until MISS_MS }?.let { return it.first.ifEmpty { null } }
        if (!ids.hasKey()) return null
        val imdb = ids.tmdb("${if (type == MediaType.SERIES) "tv" else "movie"}/$tmdb/external_ids")?.text("imdb_id")?.takeIf(::isImdb).orEmpty()
        run("INSERT OR REPLACE INTO ids VALUES('',?,?,?,?)", type.db, imdb, tmdb, clock())
        return imdb.ifEmpty { null }
    }

    companion object {
        /** How many pages of its lists an addon is asked for at a time. */
        private const val MOST_PAGES = 10
        /** Of one addon's on Home (B992). */
        private const val MOST_ROWS = 12
        private const val TMDB_AT_ONCE = 6
        private const val TMDB_MOST = 1000
        private const val BY_NAME = "name"
        private const val MISS_MS = 30L * 24 * 60 * 60 * 1000

        private val threads = Executors.newCachedThreadPool { Thread(it, "addons").apply { isDaemon = true } }

        /** All of [asks] at once, and their results in the same order. Interrupted, so are they. */
        internal fun <T> allOf(asks: List<() -> T>): List<T> = when (asks.size) {
            0 -> emptyList()
            1 -> listOf(asks.single()())
            else -> threads.invokeAll(asks.map { Callable { it() } }).map { try { it.get() } catch (e: ExecutionException) { throw e.cause ?: e } }
        }

        private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** [poster] and [backdrop] where it has none of its own. */
internal fun TitleCard.withPictures(poster: String?, backdrop: String?) = copy(posterPath = posterPath ?: poster, backdropPath = backdropPath ?: backdrop)

/** A list of an addon that is a row of its own on Home (standard B992). */
data class OwnRow(val addon: String, val name: String, val list: AddonList) {
    val id get() = "addon:$addon:${list.type.db}:${list.id}"
    /** [type]: what films or series are called. */
    fun title(type: String) = list.name.orEmpty().let { if (it.isEmpty()) name else if (it.startsWith(name, ignoreCase = true)) it else "$name · $it" } + " · $type"
}

/** [titles], and the [round] at which a list that goes on has nothing more yet. */
internal class Mix(val titles: List<Long>, val round: Int)

/** One list of several, by turns and without repeats (standard B951), as far as nothing that is still to come can change it: [more], for each, whether it goes on. */
internal fun mixed(lists: List<List<Long>>, more: List<Boolean>): Mix {
    val all = LinkedHashSet<Long>()
    val longest = lists.maxOfOrNull { it.size } ?: 0
    for (round in 0..longest) for (i in lists.indices) {
        val title = lists[i].getOrNull(round)
        if (title != null) all += title else if (more[i]) return Mix(all.toList(), round)
    }
    return Mix(all.toList(), longest)
}
