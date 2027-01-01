// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import androidx.compose.runtime.mutableIntStateOf
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.SourceInfo
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.network.FileTitle
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.player.commentary
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * What tells a title apart from the rest of its type, across syncs (the catalog's row ids change): its TMDB id, or
 * without one its name and year. Saved: Replayer for LG writes the same.
 */
private val TitleCard.identity: String get() {
    if (tmdbId > 0) return tmdbId.toString()
    val name = title.trim().replace("%", "%25").replace(":", "%3A").replace("/", "%2F")
    return "~${year ?: 0}~$name"
}

/** A Usenet release found by its name, or a file of one of the user's servers: of no title. It goes by its [uri] (standard F61, F133). */
fun isLoose(card: TitleCard, uri: String) = card.tmdbId == 0L && (uri.startsWith("origin:") || NetworkAddress.isOne(uri))

/**
 * The release that a file of Origin's is in. A release's only file goes by the release's address; one of several has its path in it after,
 * `origin:<release>#<path>` ([com.nubusoft.replayer.player.fileUri]).
 */
fun releaseOf(uri: String) = if (uri.startsWith("origin:")) uri.substringBefore('#') else uri

/** What a resume point or watched mark belongs to: several files of the same film or episode share one. */
fun movieKey(card: TitleCard) = "m:${card.identity}"
fun episodeKey(series: TitleCard, season: Int, episode: Int) = "${seriesPrefix(series)}$season:$episode"
private fun seriesPrefix(series: TitleCard) = "s:${series.identity}:"

/** The title itself: two cards with the same key are the same one. */
fun titleKey(card: TitleCard) = "${card.type.name}:${card.identity}"

/** Where playback stopped, in milliseconds. */
data class ResumePoint(val positionMs: Long, val durationMs: Long) {
    val fraction: Float? get() = if (durationMs > 0) positionMs.toFloat() / durationMs else null
}

/**
 * What was playing: the title as its card showed it, and the file (`nebula://…`), so it can be replayed as is. An empty [uri]: a place that
 * came from Trakt for which no catalog has a file, which is looked for when it is opened (standard F189).
 */
data class Playing(val card: TitleCard, val uri: String, val season: Int? = null, val episode: Int? = null)

/** An unfinished film or episode. */
data class Watching(val key: String, val playing: Playing, val point: ResumePoint, val at: Instant)

/** What the person changed by hand, for [Library.onChange]. [at] is when. */
sealed interface LibraryChange {
    val at: Instant
    /** [places]: those of them that had been left halfway. */
    data class Watched(val keys: List<String>, override val at: Instant, val places: List<String> = emptyList()) : LibraryChange
    data class Unwatched(val keys: List<String>, override val at: Instant) : LibraryChange
    data class Listed(val card: TitleCard, override val at: Instant) : LibraryChange
    data class Unlisted(val card: TitleCard, override val at: Instant) : LibraryChange
    /** Out of Continue watching: a film's key, or a series' without its episodes (`s:<id>`). */
    data class Left(val title: String, override val at: Instant) : LibraryChange
}

/** Whether [key] is of a film or episode with a TMDB id, the only ones that Trakt hears of (standard B998). */
fun isShared(key: String) = SHARED.matches(key)
private val SHARED = Regex("m:[1-9]\\d{0,17}|s:[1-9]\\d{0,17}:\\d{1,6}:\\d{1,6}")

/**
 * A file's audio and subtitle choice: track ids (standard F65), subtitle "off" for none; [subtitleDelayMs] > 0 shows them later. [old]: the ids
 * are those of the file, as earlier versions kept them, until its tracks are read.
 */
data class TrackPick(val audio: String?, val subtitle: String?, val subtitleDelayMs: Int = 0, val old: Boolean = false)

/** How the id of a subtitle in a file of its own, beside the video, begins: it has no place in the video's. */
const val BESIDE = "beside"

/** What makes a track the same one in another file, where its id differs. Label and language as the file gives them. */
data class TrackTraits(
    val language: String?, val label: String?, val forced: Boolean = false,
    /** The file's own marks (standard B639): of a commentary or a described picture, and for the hard of hearing. Of these only the first is stored. */
    val markedCommentary: Boolean = false, val markedHearing: Boolean = false,
)

/** A series' last audio and subtitle choice, for the episodes without their own [TrackPick], and its last [speed] (standard B651), for all. */
data class SeriesTracks(val audio: TrackTraits? = null, val subtitle: TrackTraits? = null, val subtitleOff: Boolean = false, val speed: Float = 1f)

/**
 * The track of another episode that is the one [wanted] (standard B636): the same language, however each file writes it, forced or not and a
 * commentary or not as that one, the same label first, else the first. A track without a language only matches by label. Null: nothing
 * like it, keep the defaults.
 */
fun matchTrack(wanted: TrackTraits, tracks: List<TrackTraits>): Int? {
    val language = wanted.spoken()
    val alike = tracks.indices.filter { i -> tracks[i].let { it.spoken() == language && it.forced == wanted.forced && it.commentary() == wanted.commentary() } }
    return alike.firstOrNull { wanted.label != null && tracks[it].label == wanted.label }
        ?: alike.firstOrNull().takeIf { language != null }
}

private fun TrackTraits.spoken() = SourceInfo.trackLanguage(language, label)

/**
 * Resume points, watched marks, My List and track picks, on this device: what the screens read, with Trakt or without. Adapted from Replayer for LG's Library.
 * [persist] stores the JSON (SharedPreferences in the app, nothing in tests). Thread-safe; [revision] is
 * Compose state, so lists redraw on any change. Unreadable data just starts empty: it is convenience data.
 */
class Library(json: String?, private val persist: (String) -> Unit) {
    private val tracks = HashMap<String, Pair<TrackPick, Instant>>() // by file uri; a release's videos share its own
    private val seriesTracks = HashMap<String, Pair<SeriesTracks, Instant>>() // by [identity]
    private val softwareAudio = HashMap<String, Pair<Boolean, Instant>>() // by [softwareKey]
    private val resume = LinkedHashMap<String, Pair<ResumePoint, Instant>>()
    private val playing = HashMap<String, Playing>()
    private val watched = HashMap<String, Instant>()
    private val myList = HashMap<String, Pair<TitleCard, Instant>>() // by [titleKey]
    val revision = mutableIntStateOf(0)

    /** The watched marks as JSON, kept until one changes: Trakt may bring thousands, and every save writes them. */
    private var watchedJson: String? = null

    /** Told of what is changed by hand, never of what [sync] writes, under this object's lock. The player tells what plays by itself (trakt/TraktPlayback.kt). */
    var onChange: ((LibraryChange) -> Unit)? = null

    /** Whether somebody can be asked for the files of a place that has none ([Playing.uri]): only then is it in Continue watching (standard B1003). */
    var canAsk: (MediaType) -> Boolean = { false }

    init {
        runCatching { decode(JSONObject(json ?: "{}")) }
    }

    /** Called when playback starts, so a later resume point can be listed and replayed. */
    @Synchronized fun notePlaying(key: String, p: Playing) { playing[key] = p }

    /** Unfinished films and episodes, most recent first; one per title (a series shows its latest episode). */
    @Synchronized fun watching(): List<Watching> = resume.entries
        .mapNotNull { (k, v) -> playing[k]?.takeIf { it.uri.isNotEmpty() || canAsk(it.card.type) }?.let { Watching(k, it, v.first, v.second) to v.second } }
        .sortedByDescending { it.second }.map { it.first }
        .distinctBy { looseId(it.playing) ?: titleKey(it.playing.card) }

    /** What of no title is one in Continue watching: a server's file, or a release whichever of its files. */
    private fun looseId(p: Playing) = p.uri.takeIf { isLoose(p.card, it) }?.let(::releaseOf)

    /** Null for an "up next" entry (position 0): it starts from the beginning, no resume question. */
    @Synchronized fun resumePoint(key: String): ResumePoint? = resume[key]?.first?.takeIf { it.positionMs > 0 }
    @Synchronized fun isWatched(key: String) = key in watched

    /** Titles in My List, watched marks and resume points. */
    @Synchronized fun counts() = Triple(myList.size, watched.size, resume.size)

    /** Watched episodes of one series, for the season view. */
    @Synchronized fun watchedEpisodes(series: TitleCard): Set<Pair<Int, Int>> = watched.keys
        .filter { it.startsWith(seriesPrefix(series)) }
        .mapNotNull { k -> k.split(':').let { p -> p.getOrNull(2)?.toIntOrNull()?.let { s -> p.getOrNull(3)?.toIntOrNull()?.let { s to it } } } }
        .toSet()

    /**
     * While playing and on leaving the player. Past [WATCHED_AT] it marks watched and forgets the resume point. A file that
     * doesn't say its length ([durationMs] 0) is as long as the place where it [ended]. True when it is finished.
     */
    @Synchronized
    fun savePosition(key: String, positionMs: Long, durationMs: Long, ended: Boolean = false): Boolean {
        val length = if (durationMs <= 0 && ended) positionMs else durationMs
        val finished = length > 0 && positionMs >= length * WATCHED_AT
        when {
            finished -> {
                resume.remove(key)
                putWatched(key, Instant.now())
            }
            positionMs >= RESUME_FROM_MS -> {
                resume[key] = ResumePoint(positionMs, durationMs) to Instant.now()
                forgetOldest()
            }
            else -> return false
        }
        save()
        return finished
    }

    /**
     * After an episode is finished: [next] stays in Continue watching at its start, so the series does not drop out
     * of it until the next one has played for [RESUME_FROM_MS]. Never replaces a real resume point or a watched mark.
     */
    @Synchronized
    fun upNext(key: String, next: Playing) {
        if (key in resume || key in watched) return
        playing[key] = next
        resume[key] = ResumePoint(0, 0) to Instant.now()
        forgetOldest()
        save()
    }

    private fun forgetOldest() {
        if (resume.size > MAX_RESUME_POINTS) resume.remove(resume.minBy { it.value.second }.key)
    }

    /** Every episode of a series watched (and out of Continue watching), or none. [episodes]: (season, episode). */
    @Synchronized
    fun setSeriesWatched(series: TitleCard, episodes: Collection<Pair<Int, Int>>, value: Boolean) {
        val prefix = seriesPrefix(series)
        if (value) {
            val now = Instant.now()
            // Those already watched keep their date: marking the series isn't seeing them again.
            val fresh = episodes.map { (s, e) -> episodeKey(series, s, e) }.filter { it !in watched }
            fresh.forEach { putWatched(it, now) }
            val places = resume.filter { (k, v) -> k.startsWith(prefix) && v.first.positionMs > 0 }.keys.toList()
            resume.keys.removeAll { it.startsWith(prefix) }
            if (fresh.isNotEmpty() || places.isNotEmpty()) onChange?.invoke(LibraryChange.Watched(fresh, now, places))
        } else {
            val gone = watched.keys.filter { it.startsWith(prefix) }
            gone.forEach(::dropWatched)
            if (gone.isNotEmpty()) onChange?.invoke(LibraryChange.Unwatched(gone, Instant.now()))
        }
        save()
    }

    /** True when every one of [episodes] is watched (and there is at least one). */
    @Synchronized
    fun isSeriesWatched(series: TitleCard, episodes: Collection<Pair<Int, Int>>) =
        episodes.isNotEmpty() && episodes.all { (s, e) -> episodeKey(series, s, e) in watched }

    @Synchronized
    fun setWatched(key: String, value: Boolean) {
        val now = Instant.now()
        if (value) {
            putWatched(key, now)
            val place = resume.remove(key)
            onChange?.invoke(LibraryChange.Watched(listOf(key), now, listOfNotNull(key.takeIf { place != null })))
        } else {
            dropWatched(key)
            onChange?.invoke(LibraryChange.Unwatched(listOf(key), now))
        }
        save()
    }

    /** Out of Continue watching without marking anything watched; a series forgets every episode's resume point. [film]: a film's key. */
    @Synchronized
    fun removeFromWatching(card: TitleCard, film: String = movieKey(card)) {
        val loose = playing[film]?.let(::looseId)
        if (loose != null) resume.keys.removeAll { key -> playing[key]?.let(::looseId) == loose }
        else if (card.type == MediaType.MOVIE) resume.remove(film)
        // A whole season's file isn't kept under the series.
        else resume.keys.removeAll { it.startsWith(seriesPrefix(card)) || playing[it]?.card?.let(::titleKey) == titleKey(card) }
        if (loose == null) onChange?.invoke(LibraryChange.Left(if (card.type == MediaType.MOVIE) film else seriesPrefix(card).dropLast(1), Instant.now()))
        save()
    }

    /** The file at [uri] is another one now: the place where it was left was in the one before (standard F120). */
    @Synchronized
    fun forgetPoint(uri: String) {
        // One at its start is the episode that comes next, whatever its file.
        if (resume.entries.removeAll { (key, v) -> v.first.positionMs > 0 && (playing[key]?.uri ?: key) == uri }) save()
    }

    /** Everything of the files of a server that was removed (standard B910). */
    @Synchronized
    fun forgetServer(id: String) {
        val prefix = NetworkAddress.prefix(id)
        // The cards of its files go too when they are of a title: they say to play what isn't there.
        val cards = playing.filterValues { it.uri.startsWith(prefix) }.keys.toSet()
        resume.keys.removeAll(cards)
        playing.keys.removeAll(cards)
        for (keys in listOf(resume.keys, playing.keys, watched.keys, tracks.keys, softwareAudio.keys)) keys.removeAll { it.startsWith(prefix) }
        watchedJson = null
        save()
    }

    /**
     * What is kept by the address of a file that turns out to be of a title goes under the title (standard B917); of two places, the
     * later stays. [of]: the title of a file. Blocking.
     */
    fun adopt(of: (uri: String) -> FileTitle?) {
        val files = synchronized(this) { (resume.keys + watched.keys).filter(NetworkAddress::isOne) }
        // One of no episode goes by its address (standard F61).
        val found = files.mapNotNull { uri -> of(uri)?.takeIf { it.card.type == MediaType.MOVIE || it.season != null && it.episode != null }?.let { uri to it } }
        if (found.isEmpty()) return
        synchronized(this) {
            for ((uri, t) in found) {
                val key = if (t.season == null || t.episode == null) movieKey(t.card) else episodeKey(t.card, t.season, t.episode)
                val point = resume.remove(uri)
                playing.remove(uri)
                val seen = watched.remove(uri)
                watchedJson = null
                if (point != null && resume[key]?.let { it.second >= point.second } != true) { resume[key] = point; playing[key] = Playing(t.card, uri, t.season, t.episode) }
                if (seen != null && watched.putIfAbsent(key, seen) == null) onChange?.invoke(LibraryChange.Watched(listOf(key), seen))
            }
            save()
        }
    }

    @Synchronized fun inMyList(card: TitleCard) = titleKey(card) in myList

    /** Newest first. */
    @Synchronized fun myList(): List<TitleCard> = myList.values.sortedByDescending { it.second }.map { it.first }

    @Synchronized
    fun setInMyList(card: TitleCard, value: Boolean) {
        val k = titleKey(card)
        val now = Instant.now()
        if (value) myList[k] = card to now else myList.remove(k)
        onChange?.invoke(if (value) LibraryChange.Listed(card, now) else LibraryChange.Unlisted(card, now))
        save()
    }

    @Synchronized fun tracksFor(uri: String): TrackPick? = tracks[releaseOf(uri)]?.first

    /** Keeps what was picked; a null field keeps the saved one. */
    @Synchronized
    fun saveTracks(uri: String, audio: String? = null, subtitle: String? = null, subtitleDelayMs: Int? = null) {
        val key = releaseOf(uri)
        val old = tracks[key]?.first
        val picked = audio != null || subtitle != null
        // Never one id of each kind.
        val kept = old?.takeUnless { it.old && picked }
        tracks[key] = TrackPick(audio ?: kept?.audio, subtitle ?: kept?.subtitle, subtitleDelayMs ?: old?.subtitleDelayMs ?: 0, kept?.old == true) to Instant.now()
        if (tracks.size > MAX_TRACK_PICKS) tracks.remove(tracks.minBy { it.value.second }.key)
        save()
    }

    /** [pick] is what was kept of that file, with today's ids. */
    @Synchronized
    fun convertTracks(uri: String, pick: TrackPick) {
        val key = releaseOf(uri)
        val at = tracks[key]?.second ?: return
        if (pick.audio == null && pick.subtitle == null && pick.subtitleDelayMs == 0) tracks.remove(key) else tracks[key] = pick to at
        save()
    }

    @Synchronized fun seriesTracksFor(series: TitleCard): SeriesTracks? = seriesTracks[series.identity]?.first

    @Synchronized
    fun saveSeriesTracks(series: TitleCard, change: (SeriesTracks) -> SeriesTracks) {
        seriesTracks[series.identity] = change(seriesTracks[series.identity]?.first ?: SeriesTracks()) to Instant.now()
        if (seriesTracks.size > MAX_TRACK_PICKS) seriesTracks.remove(seriesTracks.minBy { it.value.second }.key)
        save()
    }

    /** A file of no title goes by its address; its choice stays there if it's later found to be of one (standard F61). */
    private fun softwareKey(card: TitleCard, uri: String) = if (isLoose(card, uri)) releaseOf(uri) else titleKey(card)

    /** Whether this title's audio, or this file's if it has none, is decoded in the app, chosen in its player; null follows the setting. */
    @Synchronized fun softwareAudioFor(card: TitleCard, uri: String): Boolean? = softwareAudio[softwareKey(card, uri)]?.first

    @Synchronized
    fun saveSoftwareAudio(card: TitleCard, uri: String, value: Boolean?) {
        val key = softwareKey(card, uri)
        if (value == null) softwareAudio.remove(key) else softwareAudio[key] = value to Instant.now()
        if (softwareAudio.size > MAX_TRACK_PICKS) softwareAudio.remove(softwareAudio.minBy { it.value.second }.key)
        save()
    }

    private fun putWatched(key: String, at: Instant) { watched[key] = at; watchedJson = null }
    private fun dropWatched(key: String) { if (watched.remove(key) != null) watchedJson = null }

    /** What a sync decided, as one change with one save and without telling [onChange]. [block] runs under this object's lock: nothing slow in it. */
    @Synchronized
    fun <T> sync(block: SyncEdit.() -> T): T {
        val edit = SyncEdit()
        return edit.block().also { if (edit.changed) save() }
    }

    /** The library as a sync reads and writes it: with the dates, which decide who wins. */
    inner class SyncEdit internal constructor() {
        internal var changed = false
            private set

        val watchedDates: Map<String, Instant> get() = watched
        /** My List's titles with a TMDB id, by `movie:<id>` or `series:<id>`. */
        val listed: Map<String, Pair<TitleCard, Instant>> get() = myList.values.filter { it.first.tmdbId > 0 }.associateBy { "${it.first.type.db}:${it.first.tmdbId}" }
        /** Where films and episodes with a TMDB id were left. */
        val places: Map<String, Pair<ResumePoint, Instant>> get() = resume.filter { isShared(it.key) && it.value.first.positionMs > 0 }
        fun resumeAt(key: String): Pair<ResumePoint, Instant>? = resume[key]
        fun playing(key: String): Playing? = playing[key]

        fun watch(key: String, at: Instant) { if (watched[key] != at) { putWatched(key, at); changed = true } }
        fun unwatch(key: String) { if (key in watched) { dropWatched(key); changed = true } }
        fun list(card: TitleCard, at: Instant) { myList[titleKey(card)] = card to at; changed = true }
        fun unlist(type: MediaType, tmdbId: Long) { if (myList.remove("${type.name}:$tmdbId") != null) changed = true }

        /** Only the newest are kept: an older one than all of a full list has no place in it. */
        fun putResume(key: String, p: Playing, point: ResumePoint, at: Instant) {
            if (key !in resume && resume.size >= MAX_RESUME_POINTS && resume.values.minOf { it.second } >= at) return
            playing[key] = p
            resume[key] = point to at
            forgetOldest()
            changed = true
        }
        fun dropResume(key: String) { if (resume.remove(key) != null) changed = true }
        /** The same place, now with a file. */
        fun found(key: String, p: Playing) { if (key in resume && playing[key]?.uri.isNullOrEmpty()) { playing[key] = p; changed = true } }

        /** What is known by now of a title that was kept with no more than Trakt's word. */
        fun complete(card: TitleCard) {
            val k = titleKey(card)
            myList[k]?.let { myList[k] = card to it.second; changed = true }
            for ((key, p) in playing.entries.filter { titleKey(it.value.card) == k }.map { it.key to it.value }) { playing[key] = p.copy(card = card); changed = true }
        }

        /** Forgets what is older than [at] of the titles with a TMDB id (standard B995). The tracks picked are this device's and stay. */
        fun clearBefore(at: Instant) {
            watched.filter { isShared(it.key) && it.value < at }.keys.toList().forEach(::dropWatched)
            myList.values.removeAll { it.first.tmdbId > 0 && it.second < at }
            resume.entries.removeAll { isShared(it.key) && it.value.second < at }
            changed = true
        }
    }

    @Synchronized
    fun encode(): String {
        val marks = watchedJson ?: JSONObject().apply { watched.forEach { (k, v) -> put(k, v.toString()) } }.toString().also { watchedJson = it }
        return encodeRest().toString().dropLast(1) + ",\"watched\":" + marks + "}"
    }

    private fun encodeRest(): JSONObject = JSONObject()
        .put("resume", JSONObject().apply {
            resume.forEach { (k, v) ->
                val o = JSONObject().put("position", v.first.positionMs).put("duration", v.first.durationMs).put("updated", v.second.toString())
                playing[k]?.let { p ->
                    o.put("card", cardToJson(p.card))
                    if (p.uri.isNotEmpty()) o.put("uri", p.uri)
                    p.season?.let { o.put("season", it) }
                    p.episode?.let { o.put("episode", it) }
                }
                put(k, o)
            }
        })
        .put("tracks", JSONObject().apply {
            tracks.forEach { (k, v) ->
                put(k, JSONObject().apply {
                    // A place is a number; the ids of earlier versions were texts, which is how they are told apart.
                    fun id(id: String): Any = id.takeUnless { v.first.old }?.toIntOrNull() ?: id
                    v.first.audio?.let { put("audio", id(it)) }
                    v.first.subtitle?.let { put("subtitle", id(it)) }
                    if (v.first.subtitleDelayMs != 0) put("subtitleDelayMs", v.first.subtitleDelayMs)
                    put("updated", v.second.toString())
                })
            }
        })
        .put("seriesTracks", JSONObject().apply {
            seriesTracks.forEach { (k, v) ->
                put(k, JSONObject().apply {
                    v.first.audio?.let { put("audio", traitsToJson(it)) }
                    v.first.subtitle?.let { put("subtitle", traitsToJson(it)) }
                    if (v.first.subtitleOff) put("subtitleOff", true)
                    if (v.first.speed != 1f) put("speed", v.first.speed.toDouble())
                    put("updated", v.second.toString())
                })
            }
        })
        .put("softwareAudio", JSONObject().apply {
            softwareAudio.forEach { (k, v) -> put(k, JSONObject().put("on", v.first).put("updated", v.second.toString())) }
        })
        .put("myList", JSONArray().apply {
            myList.values.forEach { (card, at) -> put(JSONObject().put("card", cardToJson(card)).put("added", at.toString())) }
        })

    private fun decode(o: JSONObject) {
        o.optJSONObject("resume")?.let { r ->
            for (k in r.keys()) {
                val v = r.optJSONObject(k) ?: continue
                val at = instant(v.optString("updated")) ?: continue
                resume[k] = ResumePoint(v.optLong("position"), v.optLong("duration")) to at
                val card = cardFromJson(v.optJSONObject("card")) ?: continue
                playing[k] = Playing(card, v.optString("uri").trim(), v.optInt("season", -1).takeIf { it >= 0 }, v.optInt("episode", -1).takeIf { it >= 0 })
            }
        }
        o.optJSONObject("tracks")?.let { t ->
            for (k in t.keys()) {
                val v = t.optJSONObject(k) ?: continue
                val at = instant(v.optString("updated")) ?: continue
                val audio = v.optString("audio").ifEmpty { null }
                val subtitle = v.optString("subtitle").ifEmpty { null }
                val delay = v.optInt("subtitleDelayMs", 0)
                val old = listOf(v.opt("audio"), v.opt("subtitle")).any { it is String && it != "off" && !it.startsWith(BESIDE) }
                if (audio != null || subtitle != null || delay != 0) tracks[k] = TrackPick(audio, subtitle, delay, old) to at
            }
        }
        o.optJSONObject("seriesTracks")?.let { t ->
            for (k in t.keys()) {
                val v = t.optJSONObject(k) ?: continue
                val at = instant(v.optString("updated")) ?: continue
                val speed = v.optDouble("speed").takeIf { it in 0.25..4.0 }?.toFloat() ?: 1f
                seriesTracks[k] = SeriesTracks(traitsFromJson(v.optJSONObject("audio")), traitsFromJson(v.optJSONObject("subtitle")), v.optBoolean("subtitleOff"), speed) to at
            }
        }
        o.optJSONObject("softwareAudio")?.let { t ->
            for (k in t.keys()) {
                val v = t.optJSONObject(k) ?: continue
                softwareAudio[k] = v.optBoolean("on") to (instant(v.optString("updated")) ?: continue)
            }
        }
        o.optJSONObject("watched")?.let { w -> for (k in w.keys()) instant(w.optString(k))?.let { watched[k] = it } }
        // Versions up to 0.7.2 kept a loose release under its name, as if it were a title.
        for ((k, p) in playing.toMap()) if (isLoose(p.card, p.uri) && k != p.uri && p.uri !in resume) {
            resume[p.uri] = resume.remove(k)!!
            playing[p.uri] = playing.remove(k)!!
            watched.remove(k)?.let { watched[p.uri] = it }
        }
        o.optJSONArray("myList")?.let { f ->
            for (i in 0 until f.length()) {
                val e = f.optJSONObject(i) ?: continue
                val card = cardFromJson(e.optJSONObject("card")) ?: continue
                val at = instant(e.optString("added")) ?: continue
                myList[titleKey(card)] = card to at
            }
        }
    }

    private fun save() {
        persist(encode())
        revision.intValue++
    }

    companion object {
        /** Past this share of the runtime a title counts as watched (credits). */
        const val WATCHED_AT = 0.9

        /** Resume only past this point; earlier just starts over. */
        const val RESUME_FROM_MS = 30_000L
        const val MAX_RESUME_POINTS = 500
        const val MAX_TRACK_PICKS = 500

        private fun instant(s: String) = runCatching { Instant.parse(s) }.getOrNull()
    }
}

private fun traitsToJson(t: TrackTraits) = JSONObject().apply {
    t.language?.let { put("language", it) }
    t.label?.let { put("label", it) }
    if (t.forced) put("forced", true)
    if (t.markedCommentary) put("commentary", true)
}

private fun traitsFromJson(o: JSONObject?): TrackTraits? =
    o?.let { TrackTraits(it.optString("language").ifEmpty { null }, it.optString("label").ifEmpty { null }, it.optBoolean("forced"), it.optBoolean("commentary")) }

/**
 * The card as it was when saved, so My List and Continue watching show without the catalog. The catalog row id
 * is not kept (a sync can renumber it): screens look the title up again (CatalogRepository.find).
 */
private fun cardToJson(c: TitleCard) = JSONObject()
    .put("tmdbId", c.tmdbId).put("type", c.type.db).put("title", c.title)
    .put("year", c.year ?: JSONObject.NULL).put("poster", c.posterPath ?: JSONObject.NULL)
    .put("backdrop", c.backdropPath ?: JSONObject.NULL).put("rating", c.rating ?: JSONObject.NULL)
    .put("best", c.best.rank).put("hdr", c.hasHdr)

private fun cardFromJson(o: JSONObject?): TitleCard? {
    o ?: return null
    val id = o.optLong("tmdbId", -1).takeIf { it >= 0 } ?: return null
    val title = o.optString("title").ifBlank { return null }
    val type = MediaType.entries.firstOrNull { it.db == o.optString("type") } ?: return null
    fun str(k: String) = if (o.isNull(k)) null else o.optString(k).ifBlank { null }
    return TitleCard(
        titleId = 0, tmdbId = id, type = type, title = title,
        year = if (o.isNull("year")) null else o.optInt("year"),
        posterPath = str("poster"), backdropPath = str("backdrop"),
        rating = o.optDouble("rating").takeIf { it in 0.0..10.0 },
        best = Quality.ofRank(o.optInt("best")), hasHdr = o.optBoolean("hdr"),
    )
}
