// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.LibraryChange
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.data.ResumePoint
import com.nubusoft.replayer.data.isShared
import com.nubusoft.replayer.net.HttpReply
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.random.Random

/** What a sync needs from the catalog: a card to show and a file to play. Null = it has none. */
interface TraktCatalog {
    fun card(type: MediaType, tmdbId: Long): TitleCard?
    /** What TMDB says of a title that isn't in the catalog, if there is a key. */
    fun told(type: MediaType, tmdbId: Long): TitleCard?
    /** The title's (or episode's) best file. */
    fun playing(type: MediaType, tmdbId: Long, season: Int?, episode: Int?): Playing?
    fun runtimeMs(type: MediaType, tmdbId: Long): Long?
    /** The first later episode that is not [watched] and has files, or can be asked for. */
    fun next(after: Playing, watched: (Int, Int) -> Boolean): Playing?
}

/** Trakt as last read in full: what tells "removed there" from "never was there". */
data class TraktSnapshot(
    val watched: Map<String, Instant>, val list: Map<String, RemoteListed>, val playback: Map<String, RemotePoint>,
    val activities: Map<String, String>, val fullAt: Instant,
) {
    fun toJson(): String = JSONObject()
        .put("watched", JSONObject(watched.mapValues { it.value.toString() }))
        .put("list", JSONObject(list.mapValues { (_, l) -> named(l.title).put("at", l.at.toString()) }))
        .put("playback", JSONObject(playback.mapValues { (_, p) ->
            named(p.title).put("percent", p.percent).put("at", p.at.toString()).put("id", p.id).put("runtime", p.runtimeMin)
        }))
        .put("activities", JSONObject(activities)).put("fullAt", fullAt.toString()).toString()

    private fun named(t: RemoteTitle) = JSONObject().put("title", t.title).put("year", t.year)

    companion object {
        private fun title(o: JSONObject) = RemoteTitle(o.optString("title"), o.optInt("year").takeIf { it > 0 })

        /** Null when unreadable: the next sync then reads everything again. */
        fun fromJson(json: String?): TraktSnapshot? = runCatching {
            val o = JSONObject(json!!)
            fun dates(k: String) = o.getJSONObject(k).let { m -> m.keys().asSequence().associateWith { Instant.parse(m.getString(it)) } }
            TraktSnapshot(
                dates("watched"),
                o.getJSONObject("list").let { m -> m.keys().asSequence().associateWith { k -> m.getJSONObject(k).let { RemoteListed(Instant.parse(it.getString("at")), title(it)) } } },
                o.getJSONObject("playback").let { m -> m.keys().asSequence().associateWith { k ->
                    m.getJSONObject(k).let { RemotePoint(it.getDouble("percent"), Instant.parse(it.getString("at")), it.getLong("id"), it.optInt("runtime").takeIf { r -> r > 0 }, title(it)) }
                } },
                o.getJSONObject("activities").let { m -> m.keys().asSequence().associateWith { m.getString(it) } },
                Instant.parse(o.getString("fullAt")),
            )
        }.getOrNull()
    }
}

/**
 * Keeps the [library] and a Trakt account in step. The library stays what the UI reads; this reads Trakt into it and
 * sends what the user does ([queue]). Blocking, one [run] at a time, always off the main thread. Rules: docs/trakt.md.
 */
class TraktSync(
    private val api: TraktApi,
    private val library: Library,
    private val queue: TraktQueue,
    /** Read on the first run, not at start: it can be large. */
    private val readSnapshot: () -> String?,
    private val persistSnapshot: (String?) -> Unit,
    /** Null until the catalog is open. */
    private val catalog: () -> TraktCatalog?,
    private val now: () -> Instant = Instant::now,
    /** Something new to send: a [run] is due. */
    private val due: () -> Unit = {},
    /** Trakt's own ids of episodes, kept as JSON: each is looked up once (standard F185). */
    episodeIds: String? = null,
    private val persistEpisodeIds: (String?) -> Unit = {},
    private val random: () -> Double = Random::nextDouble,
) : PlaybackSink {
    @Volatile private var snapshot: TraktSnapshot? = null
    private var snapshotRead = false
    /** Guards applying a sync against [stop]: nothing of an account is written after it was unlinked. */
    private val applyLock = Any()
    @Volatile private var generation = 0
    private val runLock = Any()
    @Volatile private var notBefore: Instant = Instant.EPOCH

    /** The last thing that went wrong, until a run goes well. */
    @Volatile var problem: TraktProblem? = if (queue.isFull()) TraktProblem.FULL else null
        private set
    /** Trakt refused the app or the account: nothing is asked until the app is opened again (standard F188). */
    @Volatile private var refused = false
    /** How many tries in a row had no answer, or one that asked to wait. */
    private var failures = 0
    /** Somebody has just asked for a sync: what didn't fit is tried now and not tomorrow. */
    @Volatile private var byHand = false
    /** Something of Trakt's wasn't applied as it was playing. */
    @Volatile private var skipped = false

    /** What this run took from Trakt and told it, for the log: how many, never which. */
    private var received = 0
    private var sent = 0

    private val active: Boolean get() = api.auth.linked && queue.setup != TraktSetup.CHOOSE

    /** Seconds Trakt asked to wait, if any. */
    val waitSec: Long get() = Duration.between(now(), notBefore).seconds.coerceAtLeast(0)

    init {
        library.onChange = ::changed
    }

    /** Runs under the library's lock, on the UI's thread: only queues. Of a title without a TMDB id nothing is said (standard B998). */
    private fun changed(c: LibraryChange) {
        if (!active) return
        val there = snapshot?.playback.orEmpty()
        // Trakt's clock may be ahead of this one: what is known to be there goes all the same.
        fun drop(target: String) = Op(OpKind.DROP, target, c.at).let { op -> op.copy(at = there.filterKeys(op::covers).values.maxOfOrNull { it.at }?.let { maxOf(it, c.at) } ?: c.at) }
        fun listed(kind: OpKind, card: TitleCard) = if (card.tmdbId > 0) listOf(Op(kind, TraktApi.listKey(card.type.db, card.tmdbId), c.at)) else emptyList()
        val ops = when (c) {
            is LibraryChange.Watched -> c.keys.filter(::isShared).map { Op(OpKind.WATCH, it, c.at) } +
                (c.places + c.keys.filter { it in there }).distinct().filter(::isShared).map(::drop)
            is LibraryChange.Unwatched -> c.keys.filter(::isShared).map { Op(OpKind.UNWATCH, it, c.at) }
            is LibraryChange.Listed -> listed(OpKind.LIST, c.card)
            is LibraryChange.Unlisted -> listed(OpKind.UNLIST, c.card)
            is LibraryChange.Left -> if (isShared(c.title) || SERIES.matches(c.title)) listOf(drop(c.title)) else emptyList()
        }
        if (ops.isEmpty()) return
        queue.addAll(ops)
        due()
    }

    /** The app came to the front: what was given up until then is tried again. What Trakt asked to wait is waited all the same. */
    fun opened() {
        refused = false
        if (problem == TraktProblem.NETWORK) notBefore = Instant.EPOCH
    }

    fun byHand() {
        opened()
        byHand = true
    }

    /** Forgets the account: a new link, an unlink or a lost one. The library is not touched. */
    fun stop() = synchronized(applyLock) {
        generation++
        snapshot = null
        snapshotRead = true
        live = null
        problem = null
        refused = false
        failures = 0
        skipped = false
        notBefore = Instant.EPOCH
        ids.clear()
        nowhere.clear()
        persistEpisodeIds(null)
        queue.reset()
        persistSnapshot(null)
    }

    private fun load() = synchronized(applyLock) {
        if (!snapshotRead) { snapshot = TraktSnapshot.fromJson(readSnapshot()); snapshotRead = true }
    }

    /**
     * One round: finish the first sync, or read what changed ([read], or when something has waited long enough for
     * Trakt to have moved on), then send the queue, then what is playing. False when something is left to retry.
     */
    fun run(read: Boolean): Boolean = synchronized(runLock) {
        if (!active || refused) return true
        if (now() < notBefore) return false
        load()
        val generation = generation
        received = 0
        sent = 0
        val whole = queue.setup != TraktSetup.DONE || read || sendable().any { Duration.between(it.at, now()) > READ_FIRST_AFTER }
        android.util.Log.i("replayer.trakt", "sync started: ${if (whole) "whole" else "only sending"}, ${queue.all().size} waiting")
        try {
            if (whole) pull(generation)
            if (skipped) snapshot?.let { skipped = false; apply(generation, it, it) }
            push(generation)
            sendLive()
            if (whole) synchronized(applyLock) { if (generation == this.generation) queue.synced() }
            android.util.Log.i("replayer.trakt", "sync ended: $received received, $sent sent, ${notPlayable()} not playable here, ${queue.all().size} waiting")
            problem = if (queue.isFull()) TraktProblem.FULL else null
            failures = 0
            byHand = false
            true
        } catch (e: TraktException) {
            if (generation != this.generation) return true
            problem = e.problem
            android.util.Log.i("replayer.trakt", "sync stopped: ${e.problem.id} ${e.status} ${e.error ?: "no error name"}, $received received, $sent sent")
            when (e.problem) {
                TraktProblem.REFUSED -> { refused = true; return true }
                TraktProblem.RATE, TraktProblem.NETWORK -> notBefore = now().plusSeconds(e.retryAfterSec ?: backoff())
                else -> Unit
            }
            false
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) { // the Keystore, or a bug: never worth taking the app down for
            android.util.Log.w("replayer.trakt", "sync failed: ${e.javaClass.simpleName}")
            problem = TraktProblem.RESPONSE
            false
        }
    }

    /** Places of Trakt's kept out of Continue watching, as nothing here has a file for them (standard B1003). */
    private fun notPlayable(): Int = snapshot?.playback.orEmpty().keys.let { there ->
        library.sync { there.count { resumeAt(it) != null && playing(it)?.uri.isNullOrEmpty() && !library.canAsk(Key.of(it).type) } }
    }

    /** One that the sync goes on after. */
    private fun logRefusal(reply: HttpReply) {
        if (reply.status !in 200..299) android.util.Log.i("replayer.trakt", "refused: ${reply.status} ${errorName(reply) ?: "no error name"}")
    }

    /** A minute, twice as long each time up to an hour, and up to a tenth more so that not everybody comes back at once. */
    private fun backoff(): Long = ((FIRST_WAIT_SEC shl failures++.coerceAtMost(6)).coerceAtMost(3600) * (1 + random() / 10)).toLong()

    // --- Trakt to this device

    private fun pull(generation: Int) {
        repeat(READ_TRIES) {
            val before = api.activities()
            val old = snapshot
            // Once a day everything is read, in case some removal does not move the activity dates.
            val full = old == null || queue.setup != TraktSetup.DONE || Duration.between(old.fullAt, now()) > FULL_EVERY
            fun changed(vararg names: String) = full || names.any { before[it] != old.activities[it] }
            if (!changed(*before.keys.toTypedArray())) return
            val movies = if (changed(TraktApi.MOVIES_WATCHED)) api.watchedMovies() else old!!.watched.filterKeys { it.startsWith("m:") }
            val episodes = if (changed(TraktApi.EPISODES_WATCHED)) api.watchedEpisodes() else old!!.watched.filterKeys { it.startsWith("s:") }
            val list = if (changed(TraktApi.WATCHLIST)) api.watchlist() else old!!.list
            val playback = if (changed(TraktApi.MOVIES_PAUSED, TraktApi.EPISODES_PAUSED, TraktApi.MOVIES_WATCHED, TraktApi.EPISODES_WATCHED)) api.playback() else old!!.playback
            // Pages read while the account was changing may miss an item, which would look removed: read again.
            if (api.activities() != before) return@repeat
            apply(generation, old, TraktSnapshot(movies + episodes, list, playback, before, if (full) now() else old.fullAt))
            return
        }
        throw TraktException(TraktProblem.NETWORK)
    }

    /** The catalog is open or changed: titles Trakt listed that were not in it may be now. */
    fun catalogChanged() = synchronized(runLock) {
        if (active) load()
        val s = snapshot
        if (active && s != null && queue.setup == TraktSetup.DONE) apply(generation, s, s)
    }

    private fun apply(generation: Int, old: TraktSnapshot?, new: TraktSnapshot) {
        // Catalog lookups first, outside the library's lock: the UI reads the library.
        val catalog = catalog()
        val cards = HashMap<String, TitleCard>()
        val completed = ArrayList<TitleCard>()
        val files = HashMap<String, Playing>()
        val runtimes = HashMap<String, Long>()
        val following = HashMap<String, Playing>()
        if (catalog != null) {
            val asked = HashMap<String, TitleCard?>()
            fun known(k: String) = asked.getOrPut(k) { parseListKey(k).let { (type, id) -> catalog.card(type, id) ?: if (asked.size < ASK_TMDB) catalog.told(type, id) else null } }
            val here = library.sync { listed.mapValues { it.value.first } }
            for (k in new.list.keys) here[k].let { card -> if (card == null || card.isBare) known(k)?.let { cards[k] = it } }
            here.forEach { (k, card) -> if (card.isBare) known(k)?.takeIf { !it.isBare }?.let(completed::add) }
            val mine = library.sync { (new.playback.keys + places.keys).mapNotNull { k -> playing(k)?.let { k to it } }.toMap() }
            for (k in new.playback.keys + mine.keys) Key.of(k).let { key ->
                val card = mine[k]?.card
                if (mine[k]?.uri.isNullOrEmpty()) catalog.playing(key.type, key.tmdbId, key.season, key.episode)?.let { files[k] = it }
                if (k !in files && (card == null || card.isBare)) known(key.title)?.let { c -> if (card == null) cards[key.title] = c else if (!c.isBare) completed += c }
                if (new.playback[k]?.let { it.runtimeMin == null } == true) catalog.runtimeMs(key.type, key.tmdbId)?.let { runtimes[k] = it }
            }
            for ((k, p) in mine) if (p.season != null && k in new.watched) {
                val show = Key.of(k)
                catalog.next(p) { s, e -> show.copy(season = s, episode = e).toString().let { it in new.watched || library.isWatched(it) } }?.let { following[k] = it }
            }
        }
        synchronized(applyLock) {
            if (generation != this.generation) return
            var undone = emptySet<String>()
            var unlisted = emptySet<String>()
            library.sync {
                completed.distinct().forEach(::complete)
                // The cards that the cleared list had are as good as the catalog's.
                val before = listed
                if (queue.setup == TraktSetup.DISCARD) clearBefore(queue.chosenAt)
                undone = applyWatched(old, new, following)
                unlisted = applyList(old, new, before.mapValues { it.value.first } + cards)
                applyPlayback(old, new, files, cards, runtimes)
                if (queue.setup == TraktSetup.MERGE) queue.addAll(onlyHere(new))
            }
            if (new === old) return
            fun <T> news(of: (TraktSnapshot) -> Map<String, T>) = old?.let(of).orEmpty().let { had -> of(new).count { (k, v) -> had[k] != v } }
            received += news { it.watched } + news { it.list } + news { it.playback }
            // Without what the user took off here since: kept, it would come back once the queue forgets about it.
            val kept = new.copy(watched = new.watched - undone, list = new.list - unlisted)
            snapshot = kept
            // The snapshot goes last: interrupted before this, the same sync is simply done again.
            persistSnapshot(kept.toJson())
            if (queue.setup != TraktSetup.DONE) queue.setupDone()
        }
    }

    /** Returns the marks on Trakt that the user has since removed here. */
    private fun Library.SyncEdit.applyWatched(old: TraktSnapshot?, new: TraktSnapshot, following: Map<String, Playing>): Set<String> {
        val undone = HashSet<String>()
        val intents = queue.watchIntents()
        for ((key, at) in new.watched) {
            val mine = intents[key]
            if (mine != null && !mine.on) {
                if (at <= mine.at) { undone += key; continue }
                queue.cancel(key, OpKind.UNWATCH)
            }
            if (watchedDates[key].let { it == null || it < at }) watch(key, at)
            val stopped = resumeAt(key)?.second ?: continue
            if (stopped > at) continue // being watched again
            if (key in playing) { skipped = true; continue }
            dropResume(key)
            // Watched on another device: the series stays in Continue watching, at the next episode, as here.
            val next = following[key] ?: continue
            val nextKey = Key.of(key).copy(season = next.season, episode = next.episode).toString()
            if (nextKey !in watchedDates && resumeAt(nextKey) == null) putResume(nextKey, next, ResumePoint(0, 0), at)
        }
        (old?.watched.orEmpty().keys - new.watched.keys - queue.adding()).filter(::isShared).forEach(::unwatch)
        return undone
    }

    /** Returns the titles in Trakt's watchlist that the user has since removed here. */
    private fun Library.SyncEdit.applyList(old: TraktSnapshot?, new: TraktSnapshot, cards: Map<String, TitleCard>): Set<String> {
        val unlisted = HashSet<String>()
        val intents = queue.listIntents()
        val here = listed.keys
        for ((key, there) in new.list) {
            val at = there.at
            val mine = intents[key]
            if (mine != null && !mine.on) {
                if (at <= mine.at) { unlisted += key; continue }
                queue.cancel(key, OpKind.UNLIST)
            }
            if (key !in here) parseListKey(key).let { (type, id) -> list(cards[key] ?: bare(type, id, there.title), at) }
        }
        for (key in old?.list.orEmpty().keys - new.list.keys - queue.adding()) parseListKey(key).let { (type, id) -> unlist(type, id) }
        return unlisted
    }

    private fun Library.SyncEdit.applyPlayback(old: TraktSnapshot?, new: TraktSnapshot, files: Map<String, Playing>, cards: Map<String, TitleCard>, runtimes: Map<String, Long>) {
        for ((key, file) in files) if (key !in playing) found(key, file)
        for ((key, there) in new.playback) {
            if (there.percent < FROM_PERCENT || queue.isDropped(key, there.at)) continue
            if (key in playing) { skipped = true; continue }
            if (watchedDates[key].let { it != null && it >= there.at }) continue
            val here = resumeAt(key)
            // This device's own position comes back rounded to a percentage: the exact one stays.
            if (here != null && here.first.positionMs > 0 && (here.second >= there.at || samePlace(here.first, there.percent))) continue
            val waiting = queue.progress(key)
            if (waiting != null && waiting.at >= there.at) continue
            val file = files[key] ?: playing(key) ?: Key.of(key).let { k -> Playing(cards[k.title] ?: bare(k.type, k.tmdbId, there.title), "", k.season, k.episode) }
            val duration = here?.first?.durationMs?.takeIf { it > 0 } ?: there.runtimeMin?.let { it * 60_000L } ?: runtimes[key] ?: continue
            if (waiting != null) queue.cancel(key, OpKind.PROGRESS)
            putResume(key, file, ResumePoint((duration * there.percent / 100).toLong(), duration), there.at)
        }
        for ((key, was) in old?.playback.orEmpty()) {
            if (key in new.playback || key in playing || queue.progress(key) != null) continue
            if (resumeAt(key).let { it != null && it.second <= was.at }) dropResume(key)
        }
    }

    /** What this device has and Trakt does not, for the first sync's merge; oldest first, so Trakt keeps the order. */
    private fun Library.SyncEdit.onlyHere(new: TraktSnapshot): List<Op> =
        watchedDates.filter { (k, at) -> isShared(k) && new.watched[k].let { it == null || it < at.minus(SAME_PLAY) } }.map { Op(OpKind.WATCH, it.key, it.value) }.sortedBy { it.at } +
            listed.filterKeys { it !in new.list }.map { Op(OpKind.LIST, it.key, it.value.second) }.sortedBy { it.at } +
            places.entries.sortedBy { it.value.second }.mapNotNull { (key, place) ->
                val (point, at) = place
                val percent = percentOf(point.positionMs, point.durationMs)?.takeIf { it >= FROM_PERCENT } ?: return@mapNotNull null
                val there = new.playback[key]
                if (there != null && (there.at >= at || samePlace(point, there.percent))) return@mapNotNull null
                // A film's place may have outlived what was known of it: then Trakt has only its id to go by, which is enough.
                val card = playing(key)?.card?.takeIf { it.type == MediaType.MOVIE }
                Op(OpKind.PROGRESS, key, at, percent, card?.title, card?.year)
            }

    private fun samePlace(here: ResumePoint, percent: Double) =
        percentOf(here.positionMs, here.durationMs)?.let { abs(it.coerceAtMost(MAX_PROGRESS) - percent) < 1 } == true

    // --- This device to Trakt

    /** Everything but the position of what is playing right now, which goes when it stops. */
    private fun sendable() = queue.all().filter { (it.kind != OpKind.PROGRESS || it.target !in playing) && it.fullAt == null }

    /** A play that may have arrived is only looked for and sent as [OpKind.WATCH]: told again as it ends, it would be another. */
    private fun kindNow(op: Op) = if (op.kind == OpKind.SCROBBLE && op.tried || op.kind == OpKind.SCROBBLE && Duration.between(op.at, now()) > SCROBBLE_WITHIN) OpKind.WATCH else op.kind

    private fun push(generation: Int) {
        val waiting = queue.all().filter { it.fullAt != null }
        if (waiting.isNotEmpty() && (byHand || waiting.any { Duration.between(it.fullAt, now()) >= FULL_AGAIN })) fit(waiting)
        while (true) {
            if (generation != this.generation) return
            val waiting = sendable()
            val kind = kindNow(waiting.firstOrNull() ?: return)
            send(kind, if (kind in BATCHED) waiting.takeWhile { kindNow(it) == kind }.take(BATCH) else waiting.take(1))
        }
    }

    /** As many of these titles as the watchlist has room for, those added last first; the others wait here (standard B1002). */
    private fun fit(titles: List<Op>) {
        val newest = titles.sortedByDescending { it.at }
        val room = api.watchlistRoom()
        queue.full(newest.drop(room))
        for (ops in newest.take(room).chunked(BATCH)) {
            val reply = api.post("/sync/watchlist", TraktBody.listed(ops))
            when (reply.status) {
                in 200..299 -> { queue.done(ops); sent += ops.size }
                420 -> return logRefusal(reply).also { queue.full(newest.take(room).filter { op -> queue.all().any { it.id == op.id } }) }
                else -> throw TraktException.of(reply)
            }
        }
    }

    /** Trakt's own id of an episode (standard F185), or null: it doesn't have it. */
    private fun episodeId(key: String): Long? {
        ids[key]?.let { return it }
        if (key in nowhere) return null
        val k = Key.of(key)
        val show = ids[k.title] ?: api.showId(k.tmdbId)?.also { ids[k.title] = it }
        val id = show?.let { api.episodeId(it, k.season!!, k.episode!!) }
        if (id == null) nowhere += key else ids[key] = id
        while (ids.size > MAX_IDS) ids.remove(ids.keys.first())
        persistEpisodeIds(JSONObject(ids.toMap()).toString())
        return id
    }

    /** What `/scrobble` is told of, or null: Trakt doesn't have it. */
    private fun scrobble(key: String, title: String?, year: Int?, percent: Double): JSONObject? {
        if (Key.of(key).type == MediaType.MOVIE) return TraktBody.film(key, title, year, percent)
        return episodeId(key)?.let { TraktBody.episode(it, percent) }
    }

    /** Takes off Trakt the places that were there when the user took them away here; a later one is of another device. */
    private fun dropPlaces(op: Op) {
        val gone = api.playback().filter { (key, p) -> op.covers(key) && p.at <= op.at }
        for (p in gone.values) api.delete("/sync/playback/${p.id}").let { if (it.status !in 200..299 && it.status != 404) throw TraktException.of(it) }
        sent(OpKind.DROP, listOf(op))
    }

    private fun send(kind: OpKind, all: List<Op>) {
        if (kind == OpKind.DROP) return dropPlaces(all.single())
        val plays = kind == OpKind.WATCH || kind == OpKind.SCROBBLE
        var ops = all
        // Trakt adds a play every time it is told: one that may have arrived is looked up before it is sent again.
        if (kind == OpKind.WATCH && ops.any { it.tried }) {
            val there = HashMap<String, Instant>()
            if (ops.any { it.tried && it.target.startsWith("m:") }) there += api.watchedMovies()
            if (ops.any { it.tried && it.target.startsWith("s:") }) there += api.watchedEpisodes()
            val arrived = ops.filter { it.tried && there[it.target]?.let { at -> at >= it.at.minus(SAME_PLAY) } == true }
            queue.done(arrived)
            ops = ops - arrived.toSet()
            if (ops.isEmpty()) return
        }
        val told = if (kind == OpKind.SCROBBLE || kind == OpKind.PROGRESS) ops[0].let { o ->
            scrobble(o.target, o.title, o.year, if (kind == OpKind.SCROBBLE) o.percent else o.percent.coerceIn(FROM_PERCENT, MAX_PROGRESS))
                // Trakt may still know it by its series and numbers, and take it in the history.
                ?: return if (kind == OpKind.SCROBBLE) send(OpKind.WATCH, ops) else queue.done(ops)
        } else null
        if (plays) queue.tried(ops, true)
        val reply = when (kind) {
            OpKind.WATCH -> api.post("/sync/history", TraktBody.titles(ops.map { it.target to it.at }))
            OpKind.UNWATCH -> api.post("/sync/history/remove", TraktBody.titles(ops.map { it.target to null }))
            OpKind.LIST -> api.post("/sync/watchlist", TraktBody.listed(ops))
            OpKind.UNLIST -> api.post("/sync/watchlist/remove", TraktBody.listed(ops))
            else -> api.post("/scrobble/stop", told!!)
        }
        if (reply.status !in THROWN && reply.status !in 500..599) logRefusal(reply)
        when (reply.status) {
            // 409: this very title was just scrobbled. 404: Trakt does not have it.
            in 200..299, 409, 404 -> sent(kind, ops)
            420 -> if (kind == OpKind.LIST) fit(queue.all().filter { it.kind == OpKind.LIST }) else queue.done(ops)
            in THROWN -> { if (plays) queue.tried(ops, false); throw TraktException.of(reply) }
            in 500..599 -> throw TraktException.of(reply)
            // Refused as invalid, so never accepted: find the one to blame and drop only that.
            else -> if (ops.size == 1) queue.done(ops) else {
                if (plays) queue.tried(ops, false)
                ops.chunked((ops.size + 1) / 2).forEach { half -> send(kind, half.map { it.copy(tried = false) }) }
            }
        }
    }

    private fun sent(kind: OpKind, ops: List<Op>): Unit = synchronized(applyLock) {
        val keys = ops.map { it.target }.toSet()
        queue.done(ops)
        sent += ops.size
        if (kind == OpKind.PROGRESS || kind == OpKind.SCROBBLE) lastLive = null
        val s = snapshot ?: return
        val updated = when (kind) {
            OpKind.UNWATCH -> s.copy(watched = s.watched - keys)
            OpKind.UNLIST -> s.copy(list = s.list - keys)
            OpKind.DROP -> s.copy(playback = s.playback.filter { (key, p) -> ops.none { it.covers(key) && p.at <= it.at } })
            else -> return
        }
        snapshot = updated
        persistSnapshot(updated.toJson())
    }

    // --- What is playing (trakt/TraktPlayback.kt)

    private data class Live(val key: String, val title: String?, val year: Int?, val playing: Boolean, val percent: Double)

    private val playing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The state to tell Trakt; only the latest matters, so quick pauses are not all sent. */
    @Volatile private var live: Live? = null
    private var lastLive: Live? = null

    private val ids = LinkedHashMap<String, Long>().apply {
        runCatching { JSONObject(episodeIds!!).let { o -> o.keys().forEach { put(it, o.getLong(it)) } } }
    }
    /** What Trakt said it doesn't have, asked once while the app is open. */
    private val nowhere = HashSet<String>()

    override fun opened(key: String) { playing += key }

    override fun position(key: String, title: String?, year: Int?, percent: Double) {
        if (!active) return
        queue.add(Op(OpKind.PROGRESS, key, now(), percent, title, year))
    }

    override fun state(key: String, title: String?, year: Int?, playing: Boolean, percent: Double) {
        if (!active) return
        live = Live(key, title, year, playing, percent)
        due()
    }

    override fun finished(key: String, title: String?, year: Int?, percent: Double) {
        if (live?.key == key) live = null
        if (!active) return
        queue.add(Op(OpKind.SCROBBLE, key, now(), percent, title, year))
        due()
    }

    override fun closed(key: String) {
        playing -= key
        if (live?.key == key) live = null
        if (active) due()
    }

    /** "Watching now" on Trakt: sent once if it can be, never queued, as it is only true at the moment. */
    private fun sendLive() {
        val l = live ?: run { lastLive = null; return }
        val last = lastLive
        if (last != null && last.key == l.key && last.playing == l.playing) return
        lastLive = l
        val body = scrobble(l.key, l.title, l.year, if (l.playing) l.percent else l.percent.coerceAtMost(MAX_PROGRESS)) ?: return
        val reply = api.post(if (l.playing) "/scrobble/start" else "/scrobble/pause", body)
        if (reply.status == 429 || reply.status in 500..599) throw TraktException.of(reply)
        logRefusal(reply)
    }

    companion object {
        /** Trakt ignores a stop before 1 %, so nothing is said until then. */
        const val FROM_PERCENT = 1.0

        /**
         * Trakt counts a stop from 80 % as watched; Replayer counts from [Library.WATCHED_AT]. Replayer's rule holds on both:
         * a stop between the two is sent as this, the most Trakt still keeps as a position.
         */
        const val MAX_PROGRESS = 79.0

        private const val BATCH = 200
        /** Answers to a write that end the sync, which then says so itself. */
        private val THROWN = setOf(429, 401, 403, 423)
        private val BATCHED = setOf(OpKind.WATCH, OpKind.UNWATCH, OpKind.LIST, OpKind.UNLIST)
        private const val READ_TRIES = 3
        private const val FIRST_WAIT_SEC = 60L
        private val FULL_AGAIN: Duration = Duration.ofHours(24)
        private const val MAX_IDS = 2000
        /** How many titles TMDB is asked about in one sync, for a list of thousands; the others follow in the next ones. */
        private const val ASK_TMDB = 200
        private val SERIES = Regex("s:[1-9]\\d{0,17}")

        /** A card with no more than Trakt's word, until something here knows the title. */
        private fun bare(type: MediaType, tmdbId: Long, t: RemoteTitle) = TitleCard(0, tmdbId, type, t.title, t.year, null, null, null, Quality.UNKNOWN, false)
        private val TitleCard.isBare get() = titleId == 0L && posterPath == null
        private val READ_FIRST_AFTER: Duration = Duration.ofMinutes(1)
        private val FULL_EVERY: Duration = Duration.ofHours(24)

        /** A scrobble is dated when it arrives; later than this a finished film is sent with its own date instead. */
        private val SCROBBLE_WITHIN: Duration = Duration.ofMinutes(5)
        private val SAME_PLAY: Duration = Duration.ofMinutes(1)

        fun percentOf(positionMs: Long, durationMs: Long): Double? = if (durationMs > 0) (positionMs * 100.0 / durationMs).coerceIn(0.0, 100.0) else null

        private fun parseListKey(key: String): Pair<MediaType, Long> = key.split(':').let { (type, id) -> MediaType.of(type) to id.toLong() }
    }
}

/** A library key of a title with a TMDB id, taken apart. */
data class Key(val type: MediaType, val tmdbId: Long, val season: Int?, val episode: Int?) {
    override fun toString() = if (type == MediaType.MOVIE) TraktApi.movieKey(tmdbId) else TraktApi.episodeKey(tmdbId, season!!, episode!!)
    /** Its title's, as [TraktApi.listKey] has it. */
    val title get() = TraktApi.listKey(type.db, tmdbId)

    companion object {
        fun of(key: String): Key = key.split(':').let { p ->
            if (p[0] == "m") Key(MediaType.MOVIE, p[1].toLong(), null, null) else Key(MediaType.SERIES, p[1].toLong(), p[2].toInt(), p[3].toInt())
        }
    }
}

/** Request bodies. Titles go by TMDB id; in the history an episode goes by its show and numbers. */
object TraktBody {
    private fun ids(tmdbId: Long) = JSONObject().put("ids", JSONObject().put("tmdb", tmdbId))
    private fun JSONObject.watchedAt(at: Instant?) = apply {
        if (at != null) put("watched_at", if (at == Instant.EPOCH) "unknown" else at.truncatedTo(ChronoUnit.MILLIS).toString())
    }

    /** For the history: [items] are library keys, with the date when adding. */
    fun titles(items: List<Pair<String, Instant?>>): JSONObject {
        val keys = items.map { (k, at) -> Key.of(k) to at }
        val movies = keys.filter { it.first.type == MediaType.MOVIE }.map { (k, at) -> ids(k.tmdbId).watchedAt(at) }
        val shows = keys.filter { it.first.type == MediaType.SERIES }.groupBy { it.first.tmdbId }.map { (show, episodes) ->
            ids(show).put("seasons", JSONArray(episodes.groupBy { it.first.season }.map { (season, es) ->
                JSONObject().put("number", season).put("episodes", JSONArray(es.map { (k, at) -> JSONObject().put("number", k.episode).watchedAt(at) }))
            }))
        }
        return body(movies, shows)
    }

    fun listed(ops: List<Op>): JSONObject {
        fun of(type: MediaType) = ops.filter { it.target.startsWith(type.db + ":") }.map { ids(it.target.substringAfter(':').toLong()) }
        return body(of(MediaType.MOVIE), of(MediaType.SERIES))
    }

    fun film(key: String, title: String?, year: Int?, percent: Double): JSONObject =
        progress(percent).put("movie", ids(Key.of(key).tmdbId).put("title", title).put("year", year))

    /** By Trakt's own id: by its series and numbers, /scrobble may take it for another. */
    fun episode(traktId: Long, percent: Double): JSONObject = progress(percent).put("episode", JSONObject().put("ids", JSONObject().put("trakt", traktId)))

    private fun progress(percent: Double) = JSONObject().put("progress", Math.round(percent * 100) / 100.0)

    private fun body(movies: List<JSONObject>, shows: List<JSONObject>) = JSONObject().apply {
        if (movies.isNotEmpty()) put("movies", JSONArray(movies))
        if (shows.isNotEmpty()) put("shows", JSONArray(shows))
    }
}
