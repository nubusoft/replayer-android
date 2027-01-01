// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

enum class OpKind {
    /** Marked watched by hand, or a play whose moment has passed: added to the history with its date. */
    WATCH,
    /** Just finished in the player: a scrobble, or [WATCH] when it could not be sent in time. */
    SCROBBLE,
    UNWATCH, LIST, UNLIST,
    /** Where playback stopped. */
    PROGRESS,
    /** Takes off Trakt the place where something had been left until then: a film's or episode's, or those of a whole series (`s:<id>`). */
    DROP,
}

/** One change to send. [target] is a library key (`m:1`, `s:1:2:3`) or a [TraktApi.listKey]. */
data class Op(
    val kind: OpKind, val target: String, val at: Instant,
    val percent: Double = 0.0, val title: String? = null, val year: Int? = null,
    val id: Long = 0,
    /** Sent once without a clear answer: it may already be on Trakt. */
    val tried: Boolean = false,
    /** [OpKind.LIST] only: when there was no room for it on Trakt. It waits for another day. */
    val fullAt: Instant? = null,
) {
    /** For [OpKind.DROP]: whether it is about the film or episode [key]. */
    fun covers(key: String) = covers(target, key)
}

private fun covers(target: String, key: String) = key == target || key.startsWith("$target:")

/** What the user last decided about something, and when. */
data class Intent(val on: Boolean, val at: Instant)

/** How far the link's first sync got. */
enum class TraktSetup {
    /** Linked, but the user has not said what to do with this device's history: nothing is sent or read. */
    CHOOSE,
    MERGE, DISCARD, DONE,
}

/**
 * What still has to be sent to Trakt, in order, on disk ([persist]) so it survives offline use and restarts, plus
 * the link's [setup]. Later changes replace earlier ones about the same thing, so only the outcome is sent.
 * Thread-safe; it never calls out while holding its lock.
 */
class TraktQueue(json: String?, private val persist: (String) -> Unit, private val now: () -> Instant = Instant::now) {
    private val ops = ArrayList<Op>()
    /** Sent changes and when they went, for [REMEMBER]. */
    private val recent = HashMap<String, Pair<Intent, Instant>>()
    private var nextId = 1L
    /** Targets that may be in [ops], so queuing thousands of new ones doesn't search the queue for each. */
    private val targets = HashSet<String>()
    var setup = TraktSetup.CHOOSE
        private set
    /** When the user chose how to start. */
    var chosenAt: Instant = Instant.EPOCH
        private set
    /** When the last whole sync of this link ended: Trakt read and everything sent (standard B996). */
    var syncedAt: Instant? = null
        private set

    init {
        runCatching { decode(JSONObject(json ?: "{}")) }
    }

    @Synchronized fun reset() { ops.clear(); recent.clear(); targets.clear(); setup = TraktSetup.CHOOSE; syncedAt = null; save() }
    @Synchronized fun choose(how: TraktSetup) { setup = how; chosenAt = now(); save() }
    @Synchronized fun setupDone() { setup = TraktSetup.DONE; save() }
    @Synchronized fun synced() { syncedAt = now(); save() }

    @Synchronized fun all(): List<Op> = ops.toList()
    @Synchronized fun add(vararg new: Op) = addAll(new.toList())

    @Synchronized
    fun addAll(new: List<Op>) {
        if (new.isEmpty()) return
        new.forEach(::put)
        save()
    }

    private fun put(op: Op) {
        // A series' covers the places of its episodes, which have targets of their own.
        if (op.kind == OpKind.DROP) ops.removeAll { it.kind == OpKind.PROGRESS && op.covers(it.target) }
        if (targets.add(op.target)) { ops += op.copy(id = nextId++); return }
        fun drop(vararg kinds: OpKind) = ops.removeAll { it.target == op.target && it.kind in kinds }
        when (op.kind) {
            // Removing wipes whatever was there, so nothing before it matters.
            OpKind.UNWATCH -> drop(OpKind.WATCH, OpKind.SCROBBLE, OpKind.UNWATCH)
            // A mark is one play however often it is made; a removal still waiting has to go first, so it stays.
            OpKind.WATCH -> {
                drop(OpKind.PROGRESS)
                val last = ops.lastOrNull { it.target == op.target && it.kind in WATCHED }
                if (last != null && last.kind != OpKind.UNWATCH) return
            }
            // Each finished playback is a play of its own.
            OpKind.SCROBBLE -> drop(OpKind.PROGRESS)
            OpKind.LIST, OpKind.UNLIST -> drop(OpKind.LIST, OpKind.UNLIST)
            OpKind.PROGRESS -> drop(OpKind.PROGRESS)
            OpKind.DROP -> ops.removeAll { it.kind == OpKind.DROP && it.target == op.target }
        }
        ops += op.copy(id = nextId++)
    }

    @Synchronized fun tried(sent: List<Op>, tried: Boolean) {
        val ids = sent.map { it.id }.toSet()
        ops.replaceAll { if (it.id in ids) it.copy(tried = tried) else it }
        save()
    }

    /** There is no room for these on Trakt now. */
    @Synchronized fun full(left: List<Op>) {
        val ids = left.map { it.id }.toSet()
        ops.replaceAll { if (it.id in ids) it.copy(fullAt = now()) else it }
        save()
    }
    @Synchronized fun isFull() = ops.any { it.fullAt != null }

    /** Sent (or impossible to send). Remembered for a while, as Trakt's lists may lag behind a write. */
    @Synchronized fun done(sent: List<Op>) {
        val ids = sent.map { it.id }.toSet()
        ops.removeAll { it.id in ids }
        targets.clear()
        ops.mapTo(targets) { it.target }
        sent.forEach { op -> group(op.kind)?.let { recent[it + op.target] = op.intent() to now() } }
        recent.values.removeAll { !fresh(it.second) }
        save()
    }

    /** Trakt has something newer about [target]: this device's older change is not sent. */
    @Synchronized fun cancel(target: String, vararg kinds: OpKind) { if (ops.removeAll { it.target == target && it.kind in kinds }) save() }

    /** The user's own last word, by target, on what is watched ([watchIntents]) or listed: on its way, or just sent. */
    fun watchIntents(): Map<String, Intent> = intents(WATCHED, "w ")
    fun listIntents(): Map<String, Intent> = intents(LISTED, "l ")
    /** Whether the user took the place of [key] away here after it was left there [at], now or just before. */
    fun isDropped(key: String, at: Instant): Boolean = dropped().any { (target, moment) -> covers(target, key) && at <= moment }
    @Synchronized private fun dropped() = intents(setOf(OpKind.DROP), DROPPED).map { it.key to it.value.at }

    /** What is still waiting to be put on Trakt. */
    fun adding(): Set<String> = synchronized(this) { ops.filter { it.kind == OpKind.WATCH || it.kind == OpKind.SCROBBLE || it.kind == OpKind.LIST }.map { it.target }.toSet() }
    @Synchronized fun progress(key: String): Op? = ops.lastOrNull { it.target == key && it.kind == OpKind.PROGRESS }

    @Synchronized private fun intents(kinds: Set<OpKind>, group: String): Map<String, Intent> = buildMap {
        recent.forEach { (k, v) -> if (k.startsWith(group) && fresh(v.second)) put(k.removePrefix(group), v.first) }
        ops.forEach { if (it.kind in kinds) put(it.target, it.intent()) }
    }

    private fun Op.intent() = Intent(kind != OpKind.UNWATCH && kind != OpKind.UNLIST, at)
    private fun fresh(sentAt: Instant) = Duration.between(sentAt, now()) <= REMEMBER

    private fun group(k: OpKind) = when (k) { in WATCHED -> "w "; in LISTED -> "l "; OpKind.DROP -> DROPPED; else -> null }

    private fun save() = persist(encode())

    private fun encode(): String = JSONObject()
        .put("setup", setup.name).put("chosenAt", chosenAt.toString()).put("syncedAt", syncedAt?.toString())
        .put("ops", JSONArray(ops.map { o ->
            JSONObject().put("kind", o.kind.name).put("target", o.target).put("at", o.at.toString()).put("percent", o.percent)
                .put("title", o.title).put("year", o.year).put("tried", o.tried).put("fullAt", o.fullAt?.toString())
        }))
        .put("recent", JSONObject().apply { recent.forEach { (k, v) -> put(k, JSONObject().put("on", v.first.on).put("at", v.first.at.toString()).put("sent", v.second.toString())) } })
        .toString()

    private fun decode(o: JSONObject) {
        setup = TraktSetup.entries.firstOrNull { it.name == o.optString("setup") } ?: TraktSetup.CHOOSE
        chosenAt = runCatching { Instant.parse(o.optString("chosenAt")) }.getOrDefault(Instant.EPOCH)
        syncedAt = runCatching { Instant.parse(o.getString("syncedAt")) }.getOrNull()
        o.optJSONArray("ops")?.let { a ->
            for (i in 0 until a.length()) runCatching {
                val e = a.getJSONObject(i)
                ops += Op(
                    OpKind.valueOf(e.getString("kind")), e.getString("target"), Instant.parse(e.getString("at")), e.optDouble("percent", 0.0),
                    if (e.isNull("title")) null else e.getString("title"), if (e.isNull("year")) null else e.getInt("year"),
                    nextId++, e.optBoolean("tried"), if (e.isNull("fullAt")) null else Instant.parse(e.getString("fullAt")),
                )
                targets += e.getString("target")
            }
        }
        o.optJSONObject("recent")?.let { r ->
            for (k in r.keys()) runCatching { r.getJSONObject(k).let { recent[k] = Intent(it.getBoolean("on"), Instant.parse(it.getString("at"))) to Instant.parse(it.getString("sent")) } }
        }
    }

    companion object {
        private val WATCHED = setOf(OpKind.WATCH, OpKind.SCROBBLE, OpKind.UNWATCH)
        private val LISTED = setOf(OpKind.LIST, OpKind.UNLIST)
        private const val DROPPED = "p "
        private val REMEMBER: Duration = Duration.ofMinutes(10)
    }
}
