// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import com.nubusoft.replayer.catalog.Found
import androidx.compose.runtime.mutableIntStateOf
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nubusoft.replayer.catalog.BrowseFilter
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.RowKind
import com.nubusoft.replayer.catalog.SearchFilter
import com.nubusoft.replayer.catalog.Sort
import com.nubusoft.replayer.catalog.Sound
import com.nubusoft.replayer.catalog.SoundChoice
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.player.FileFacts
import com.nubusoft.replayer.player.FileFactsStore
import java.io.File

/** A file of a folder in the catalog. [title]: null when it wasn't recognised, or not yet, as [facts]. */
class LibraryFile(val uri: String, val size: Long?, val title: FoundTitle?, val season: Int?, val episode: Int?, val facts: NamedFacts?, val changed: Long? = null)

/** How the last exploring of a folder ended (B934). [atMs]: 0 if none has; [pending]: one was left half done (B919); [unread]: folders under it. */
data class ExploreResult(val atMs: Long, val titles: Int, val left: Int, val failure: FailureReason?, val pending: Boolean, val unread: Int = 0)

/** The film or episode that a file is of. */
class FileTitle(val card: TitleCard, val season: Int?, val episode: Int?)

/** The id by which a title is known when Nebula has none for it: below 0. */
fun titleIdOf(type: MediaType, tmdbId: Long) = -(tmdbId * 2 + type.ordinal)

/**
 * What exploring the folders in the catalog found (F142), and TMDB's answers: a provider of titles like the others ([on]), in a file of
 * its own. One connection, so calls are serialised. [revision] is Compose state.
 */
class NetworkTitles(file: File, private val on: () -> Boolean = { true }, private val clock: () -> Long = System::currentTimeMillis) : AutoCloseable {
    /** Opened by the first who asks, who isn't the main thread. */
    private val db by lazy { BundledSQLiteDriver().open(file.path).also(::create) }
    val revision = mutableIntStateOf(0)

    private fun create(db: SQLiteConnection) {
        fun run(sql: String) = db.prepare(sql).use { it.step() }
        run("CREATE TABLE IF NOT EXISTS files(folder TEXT, $FILE, PRIMARY KEY(folder,uri))")
        // One from before the date of change was kept.
        if (!db.prepare("SELECT 1 FROM pragma_table_info('files') WHERE name='changed'").use { it.step() }) run("ALTER TABLE files ADD COLUMN changed INTEGER")
        // Nor, later, the kinds of sound ([Sound.mask]).
        if (!db.prepare("SELECT 1 FROM pragma_table_info('files') WHERE name='sound'").use { it.step() }) {
            run("ALTER TABLE files ADD COLUMN sound INTEGER")
            val uris = db.prepare("SELECT DISTINCT uri FROM files").use { st -> buildList { while (st.step()) add(st.getText(0)) } }
            run("BEGIN IMMEDIATE")
            db.prepare("UPDATE files SET sound=? WHERE uri=?").use { st -> for (uri in uris) { st.reset(); st.bindLong(1, soundOf(uri).toLong()); st.bindText(2, uri); st.step() } }
            run("COMMIT")
        }
        // What is being found, until all of it is: then it takes the place of what [files] has of its folder.
        run("CREATE TABLE IF NOT EXISTS found(folder TEXT, $FILE, PRIMARY KEY(folder,uri))")
        run("CREATE INDEX IF NOT EXISTS files_title ON files(kind, tmdb)")
        run("CREATE INDEX IF NOT EXISTS files_uri ON files(uri)")
        // [words]: the title and the original one, for the search.
        run("CREATE TABLE IF NOT EXISTS titles(kind TEXT, tmdb INTEGER, title TEXT, original TEXT, words TEXT, date TEXT, poster TEXT, backdrop TEXT, rating REAL, popularity REAL, overview TEXT, PRIMARY KEY(kind,tmdb))")
        run("CREATE TABLE IF NOT EXISTS answers(name TEXT PRIMARY KEY, at INTEGER, tmdb INTEGER)")
        // What a file played as such is of, for its card alone (B909).
        run("CREATE TABLE IF NOT EXISTS played(uri TEXT PRIMARY KEY, kind TEXT, tmdb INTEGER, season INTEGER, episode INTEGER)")
        run("CREATE TABLE IF NOT EXISTS folders(id TEXT PRIMARY KEY, at INTEGER, titles INTEGER, left_out INTEGER, failure TEXT, pending INTEGER)")
        // The folders under it that couldn't be read the last time.
        run("CREATE TABLE IF NOT EXISTS unread(folder TEXT, uri TEXT, PRIMARY KEY(folder,uri))")
    }

    private fun run(sql: String, vararg args: Any?) { query(sql, *args) { } }

    @Synchronized
    private fun <T> query(sql: String, vararg args: Any?, read: (SQLiteStatement) -> T): List<T> = db.prepare(sql).use { st ->
        args.forEachIndexed { i, v -> when (v) { null -> st.bindNull(i + 1); is Double -> st.bindDouble(i + 1, v); is Number -> st.bindLong(i + 1, v.toLong()); else -> st.bindText(i + 1, v.toString()) } }
        buildList { while (st.step()) add(read(st)) }
    }

    private fun SQLiteStatement.text(i: Int) = if (isNull(i)) null else getText(i)
    private fun SQLiteStatement.int(i: Int) = if (isNull(i)) null else getLong(i).toInt()

    @Synchronized
    private fun together(changes: () -> Unit) {
        run("BEGIN IMMEDIATE")
        try { changes(); run("COMMIT") } catch (e: Exception) { run("ROLLBACK"); throw e }
    }

    @Synchronized override fun close() = db.close()

    // Exploring

    fun result(folder: String): ExploreResult? = query("SELECT at, titles, left_out, failure, pending, (SELECT COUNT(*) FROM unread WHERE folder=id) FROM folders WHERE id=?", folder) { st ->
        ExploreResult(st.getLong(0), st.getLong(1).toInt(), st.getLong(2).toInt(), st.text(3)?.let { n -> FailureReason.entries.firstOrNull { it.name == n } }, st.getLong(4) != 0L, st.getLong(5).toInt())
    }.firstOrNull()

    /** It begins: until it ends, one way or another, it is to be started over (B919). */
    fun begin(folder: String) = run("INSERT INTO folders VALUES(?,0,0,0,NULL,1) ON CONFLICT(id) DO UPDATE SET pending=1", folder)

    /** It has read all that it had to, or was stopped by the user: then what there was stays. */
    fun done(folder: String) = together {
        run("UPDATE folders SET pending=0 WHERE id=?", folder)
        run("DELETE FROM found WHERE folder=?", folder)
    }

    /** It failed: what there was stays (B918). */
    fun failed(folder: String, reason: FailureReason) {
        run("UPDATE folders SET failure=?, pending=0 WHERE id=?", reason.name, folder)
        run("DELETE FROM found WHERE folder=?", folder)
        revision.intValue++
    }

    /** Forgets what was being found in [folder]. */
    fun clear(folder: String) = run("DELETE FROM found WHERE folder=?", folder)

    /** More files of [folder], or what they turn out to be. */
    fun put(folder: String, files: List<LibraryFile>) = together {
        for (f in files) {
            f.title?.let(::keep)
            run("INSERT OR REPLACE INTO found VALUES(?,?,?,?,?,?,?,NULL,?,?,?,?)", folder, f.uri, f.size, f.title?.type?.db, f.title?.id, f.season, f.episode,
                f.facts?.quality?.rank, if (f.facts?.hdr == true) 1 else 0, f.changed, f.facts?.let { soundOf(f.uri) })
        }
    }

    /** The [PAGE] files found in [folder] after the one at [after], in the order of their addresses. */
    fun found(folder: String, after: String): List<LibraryFile> = page("found", folder, after)

    /** The same of those that are of a title, once [save]d. */
    fun saved(folder: String, after: String): List<LibraryFile> = page("files", folder, after, " AND tmdb IS NOT NULL")

    private fun page(table: String, folder: String, after: String, where: String = "") =
        query("SELECT uri, size, changed FROM $table WHERE folder=? AND uri>?$where ORDER BY uri LIMIT $PAGE", folder, after) { st ->
            LibraryFile(st.getText(0), if (st.isNull(1)) null else st.getLong(1), null, null, null, null, if (st.isNull(2)) null else st.getLong(2))
        }

    /** What the file at [uri] was of when [folder] was explored before; null if it is new or wasn't recognised. */
    fun known(folder: String, uri: String): LibraryFile? =
        query("SELECT kind, tmdb, season, episode FROM files WHERE folder=? AND uri=? AND tmdb IS NOT NULL", folder, uri) { st -> listOf(st.getText(0), st.getLong(1), st.int(2), st.int(3)) }
            .firstOrNull()?.let { (kind, id, season, episode) -> title(MediaType.of(kind as String), id as Long)?.let { LibraryFile(uri, null, it, season as Int?, episode as Int?, null) } }

    /**
     * What was [put] is all that [folder] holds now: the rest of it goes. What isn't new keeps the day it was found. [pending]: there is still something
     * to read of them. [unread]: the folders under it that couldn't be read, and why: what they had stays, unless the server says that they aren't there (B934).
     */
    fun save(folder: String, pending: Boolean = false, unread: Map<String, FailureReason> = emptyMap()) = together {
        val now = clock()
        run("DELETE FROM unread WHERE folder=?", folder)
        for ((uri, why) in unread) {
            run("INSERT INTO unread VALUES(?,?)", folder, uri)
            // `0` comes right after `/`.
            if (why != FailureReason.PATH) run("INSERT OR IGNORE INTO found(folder, $COLUMNS) SELECT folder, $COLUMNS FROM files WHERE folder=? AND uri>? AND uri<?", folder, "$uri/", "${uri}0")
        }
        run("UPDATE found SET added=COALESCE((SELECT f.added FROM files f WHERE f.folder=found.folder AND f.uri=found.uri), ?) WHERE folder=?", now, folder)
        run("DELETE FROM files WHERE folder=?", folder)
        run("INSERT INTO files(folder, $COLUMNS) SELECT folder, $COLUMNS FROM found WHERE folder=?", folder)
        run("DELETE FROM found WHERE folder=?", folder)
        run("INSERT OR REPLACE INTO folders SELECT ?, ?, (SELECT COUNT(*) FROM (SELECT DISTINCT kind, tmdb FROM files WHERE folder=?1 AND tmdb IS NOT NULL)), (SELECT COUNT(*) FROM files WHERE folder=?1 AND tmdb IS NULL), NULL, ?",
            folder, now, if (pending) 1 else 0)
    }.also { revision.intValue++ }

    /** A file's own header has said better (F121, F141). */
    fun correct(uri: String, read: FileFacts) = read.applyTo(named(uri)).let { s ->
        run("UPDATE files SET quality=?, hdr=?, sound=? WHERE uri=?", s.quality.rank, if (s.hdr) 1 else 0, Sound.mask(s.audioCodecs, s.atmos), uri)
    }

    /** By its header if it was read, else by its name. */
    private fun soundOf(uri: String) = FileFactsStore.apply(named(uri)).let { Sound.mask(it.audioCodecs, it.atmos) }

    /** What its name says of a file. */
    private fun named(uri: String): Source {
        val name = NetworkAddress.parse(uri)?.name?.text.orEmpty()
        val said = namedFacts(name)
        return Source(0, uri, said.quality, said.hdr, said.remux, emptyList(), said.audio, said.atmos, 0, name = name)
    }

    /** Folders that are no longer in the catalog. */
    fun keepOnly(folders: Collection<String>) {
        val gone = query("SELECT id FROM folders UNION SELECT DISTINCT folder FROM files") { it.getText(0) } - folders.toSet()
        if (gone.isEmpty()) return
        together { for (id in gone) { run("DELETE FROM files WHERE folder=?", id); run("DELETE FROM found WHERE folder=?", id); run("DELETE FROM unread WHERE folder=?", id); run("DELETE FROM folders WHERE id=?", id) } }
        revision.intValue++
    }

    /** The folders under it that couldn't be read, by their address (B934). */
    fun unread(folder: String): List<String> = query("SELECT uri FROM unread WHERE folder=? ORDER BY uri", folder) { it.getText(0) }

    /** The files that weren't recognised, by their address: the [PAGE] after [after]. */
    fun leftOut(folder: String, after: String = ""): List<String> = query("SELECT uri FROM files WHERE folder=? AND uri>? AND tmdb IS NULL ORDER BY uri LIMIT $PAGE", folder, after) { it.getText(0) }

    private fun keep(t: FoundTitle) = run(
        "INSERT OR REPLACE INTO titles VALUES(?,?,?,?,?,?,?,?,?,?,?)", t.type.db, t.id, t.title, t.original, " " + wordsOf(t.title + " " + t.original).joinToString(" "),
        t.date, t.poster, t.backdrop, t.rating, t.popularity, t.overview,
    )

    /** TMDB's answer about a name, for [ANSWER_MS], also when it found nothing (F140). */
    fun answer(name: String, ask: () -> FoundTitle?): FoundTitle? {
        val type = MediaType.of(name.substringBefore('#').substringBefore('|'))
        query("SELECT at, tmdb FROM answers WHERE name=?", name) { it.getLong(0) to it.getLong(1) }.firstOrNull()?.let { (at, id) ->
            if (clock() - at in 0 until ANSWER_MS) { if (id == 0L) return null; title(type, id)?.let { return it } }
        }
        val found = ask()
        together {
            found?.let(::keep)
            run("INSERT OR REPLACE INTO answers VALUES(?,?,?)", name, clock(), found?.id ?: 0)
        }
        return found
    }

    fun title(type: MediaType, id: Long): FoundTitle? =
        query("SELECT title, original, date, poster, backdrop, rating, popularity, overview FROM titles WHERE kind=? AND tmdb=?", type.db, id) { st ->
            FoundTitle(type, id, st.getText(0), st.getText(1), st.text(2), st.text(3), st.text(4), if (st.isNull(5)) null else st.getDouble(5), st.getDouble(6), st.getText(7))
        }.firstOrNull()

    // The provider (B916)

    /** It has something to show, and is switched on. */
    val shows: Boolean get() = on() && query("SELECT 1 FROM files JOIN titles USING(kind,tmdb) LIMIT 1") { }.isNotEmpty()

    /** What the file at [uri] is of, also with the provider switched off: it is the same file wherever it is opened from (B917). */
    fun of(uri: String): FileTitle? =
        query("SELECT f.season, f.episode, $CARD FROM files f JOIN titles t USING(kind,tmdb) WHERE f.uri=? GROUP BY f.uri", uri) { st -> FileTitle(card(st, 2), st.int(0), st.int(1)) }.firstOrNull()

    /** The file at [uri], played as a file, is of [title]: its card looks like it (B909). */
    fun putPlayed(uri: String, title: FoundTitle, season: Int?, episode: Int?) {
        together {
            keep(title)
            run("INSERT OR REPLACE INTO played VALUES(?,?,?,?,?)", uri, title.type.db, title.id, season, episode)
        }
        revision.intValue++
    }

    /** What each file that was [putPlayed] is of, by address. */
    fun played(): Map<String, FileTitle> =
        query("SELECT f.uri, f.season, f.episode, t.kind, t.tmdb, t.title, t.date, t.poster, t.backdrop, t.rating, 0, 0 FROM played f JOIN titles t USING(kind,tmdb)") { st ->
            st.getText(0) to FileTitle(card(st, 3), st.int(1), st.int(2))
        }.toMap()

    /** Those of a server that isn't there any more go (B910). */
    fun keepPlayed(servers: Collection<String>) =
        query("SELECT uri FROM played") { it.getText(0) }.filter { uri -> servers.none { uri.startsWith(NetworkAddress.prefix(it)) } }.forEach { run("DELETE FROM played WHERE uri=?", it) }

    /** The same of each file that is right in [folder], by address. */
    fun inFolder(server: String, folder: List<FileName>): Map<String, FileTitle> {
        val at = if (folder.isEmpty()) NetworkAddress.prefix(server) else "${NetworkAddress(server, folder)}/"
        // The next character after the slash: everything below, without the accents or signs of a name counting as a pattern.
        val sql = "SELECT f.uri, f.season, f.episode, $CARD FROM files f JOIN titles t USING(kind,tmdb) WHERE f.uri>=? AND f.uri<? AND instr(substr(f.uri, length(?)+1), '/')=0 GROUP BY f.uri"
        return query(sql, at, at.dropLast(1) + "0", at) { st -> st.getText(0) to FileTitle(card(st, 3), st.int(1), st.int(2)) }.toMap()
    }

    fun card(type: MediaType, tmdbId: Long): TitleCard? = cards(type, " AND t.tmdb=?", listOf(tmdbId), "1", 1).firstOrNull()

    fun row(kind: RowKind, type: MediaType, limit: Int): List<TitleCard> = when (kind) {
        RowKind.POPULAR -> cards(type, "", emptyList(), POPULAR, limit)
        RowKind.RECENTLY_ADDED -> cards(type, "", emptyList(), ADDED, limit)
        // Of a series only its first day is known.
        RowKind.NEW_RELEASES -> cards(type, " AND t.date BETWEEN date('now', '-12 months') AND date('now')", emptyList(), POPULAR, limit)
        RowKind.TOP_RATED -> cards(type, " AND t.rating IS NOT NULL", emptyList(), RATING, limit)
    }

    /** Every title, by TMDB's id. */
    fun ids(): Map<MediaType, Set<Long>> = if (!on()) emptyMap() else
        query("SELECT DISTINCT kind, tmdb FROM files JOIN titles USING(kind,tmdb)") { MediaType.of(it.getText(0)) to it.getLong(1) }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

    /** In the order of [f], the first [limit]. [among]: those of its genre, which isn't known here. A category is only known to Nebula. */
    fun browse(f: BrowseFilter, limit: Int, among: Map<MediaType, Set<Long>>? = null): List<TitleCard> {
        if (f.genre != null && among == null || f.category != null) return emptyList()
        val order = when (f.sort) {
            Sort.POPULAR -> POPULAR
            Sort.RATING -> RATING
            Sort.NEWEST -> "t.date DESC, $POPULAR"
            Sort.RECENTLY_ADDED -> ADDED
            Sort.TITLE -> "t.title COLLATE NOCASE, t.tmdb"
        }
        val (where, args) = filtered(f.minYear, f.maxYear, f.uhdOnly, f.hdrOnly, f.sound, among)
        return cards(f.type, where, args, order, limit)
    }

    /** Titles with every word of [query] at the beginning of one of theirs, the first [limit] in the order of B352. */
    internal fun search(query: String, f: SearchFilter, limit: Int, among: Map<MediaType, Set<Long>>? = null): List<Found> {
        val words = wordsOf(query).take(8)
        if (words.isEmpty() || f.genre != null && among == null || !on()) return emptyList()
        val (where, args) = filtered(f.minYear, f.maxYear, f.uhdOnly, f.hdrOnly, f.sound, among)
        // Whether one begins with it is only known here: all that match are looked at, by their names alone.
        val all = query("SELECT $CARD, t.original, t.popularity FROM titles t JOIN files f USING(kind,tmdb) WHERE 1${words.joinToString("") { " AND t.words LIKE ?" }}$where GROUP BY t.kind, t.tmdb",
            *(words.map { "% $it%" } + args).toTypedArray()) { Found(card(it, 0), it.getText(9), it.getDouble(10)) }
        val typed = wordsOf(query).joinToString(" ")
        return all.sortedWith(compareByDescending<Found> { it.begins(typed) }.thenByDescending { it.popularity }.thenByDescending { it.card.tmdbId }).take(limit)
    }

    private fun filtered(minYear: Int?, maxYear: Int?, uhd: Boolean, hdr: Boolean, sound: SoundChoice?, among: Map<MediaType, Set<Long>>?): Pair<String, List<Any>> {
        val args = ArrayList<Any>()
        val where = buildString {
            minYear?.let { append(" AND CAST(substr(t.date,1,4) AS INTEGER) >= ?"); args += it }
            maxYear?.let { append(" AND CAST(substr(t.date,1,4) AS INTEGER) BETWEEN 1 AND ?"); args += it }
            if (uhd) append(" AND EXISTS (SELECT 1 FROM files x WHERE x.kind=t.kind AND x.tmdb=t.tmdb AND x.quality=${Quality.UHD.rank})")
            if (hdr) append(" AND EXISTS (SELECT 1 FROM files x WHERE x.kind=t.kind AND x.tmdb=t.tmdb AND x.hdr=1)")
            sound?.let { append(" AND EXISTS (SELECT 1 FROM files x WHERE x.kind=t.kind AND x.tmdb=t.tmdb AND x.sound & ? != 0)"); args += it.mask }
            among?.let { append(MediaType.entries.joinToString(" OR ", " AND (", ")") { type -> "t.kind='${type.db}' AND t.tmdb IN (${it[type].orEmpty().joinToString(",")})" }) }
        }
        return where to args
    }

    private fun cards(type: MediaType?, where: String, args: List<Any>, order: String, limit: Int): List<TitleCard> {
        if (!on()) return emptyList()
        val all = listOfNotNull(type?.db) + args + limit
        return query("SELECT $CARD FROM titles t JOIN files f USING(kind,tmdb) WHERE ${if (type == null) "1" else "t.kind=?"}$where GROUP BY t.kind, t.tmdb ORDER BY $order LIMIT ?", *all.toTypedArray()) { card(it, 0) }
    }

    private fun card(st: SQLiteStatement, i: Int): TitleCard {
        val type = MediaType.of(st.getText(i))
        val id = st.getLong(i + 1)
        return TitleCard(
            titleIdOf(type, id), id, type, st.getText(i + 2), st.text(i + 3)?.take(4)?.toIntOrNull(), st.text(i + 4), st.text(i + 5),
            if (st.isNull(i + 6)) null else st.getDouble(i + 6), Quality.ofRank(st.getLong(i + 7).toInt()), st.getLong(i + 8) != 0L,
        )
    }

    /** The files of a title. One that is in two folders of the catalog is one. */
    fun sources(type: MediaType, tmdbId: Long): List<Source> {
        if (!on()) return emptyList()
        return query("SELECT MIN(rowid), uri, size, season, episode FROM files WHERE kind=? AND tmdb=? GROUP BY uri ORDER BY season, episode, uri", type.db, tmdbId) { st ->
            named(st.getText(1)).copy(linkId = LINKS - st.getLong(0), sizeBytes = if (st.isNull(2)) 0 else st.getLong(2), season = st.int(3), episode = st.int(4))
        }
    }

    companion object {
        /** The app's own; none in a test that doesn't put one. */
        var shared: NetworkTitles? = null

        const val ANSWER_MS = 30L * 24 * 60 * 60 * 1000
        /** How many files are in memory at a time, and how many names the phone page is given (F28). */
        const val PAGE = 500
        private const val FILE = "uri TEXT, size INTEGER, kind TEXT, tmdb INTEGER, season INTEGER, episode INTEGER, added INTEGER, quality INTEGER, hdr INTEGER, changed INTEGER, sound INTEGER"
        private const val COLUMNS = "uri, size, kind, tmdb, season, episode, added, quality, hdr, changed, sound"
        /** Below any of Origin's. */
        private const val LINKS = -1_000_000L
        private const val CARD = "t.kind, t.tmdb, t.title, t.date, t.poster, t.backdrop, t.rating, MAX(f.quality), MAX(f.hdr)"
        private const val POPULAR = "t.popularity DESC, t.tmdb DESC"
        private const val RATING = "t.rating DESC, $POPULAR"
        private const val ADDED = "MAX(f.added) DESC, $POPULAR"

    }
}
