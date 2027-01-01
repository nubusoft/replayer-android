// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.OptIn
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.catalog.AudioTrack
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.catalog.SourceInfo
import com.nubusoft.replayer.data.Kept
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.hashOf
import com.nubusoft.replayer.data.releaseOf
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.network.FailureReason
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.origin.Origin
import com.nubusoft.replayer.origin.matchingVideos
import com.nubusoft.replayer.usenet.NzbFile
import com.nubusoft.replayer.usenet.UsenetStream
import com.nubusoft.replayer.usenet.usenetBudget
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** What a file's own header says, where the catalogs say little or nothing. */
data class FileFacts(
    val quality: Quality,
    /** "HDR10", "HLG", "DV 8"; null for SDR. */
    val hdr: String?,
    /** Codec and channels, in file order: "DTS 5.1", "TrueHD 7.1". */
    val audio: List<String>,
    val languages: List<String>,
    val subtitles: List<String>,
    val playable: Boolean,
    /** Null in facts stored before 0.3.0, which didn't say which language each format was in: read once more. */
    val tracks: List<AudioTrack>?,
    /** Its picture is stereoscopic (standard F124). Null in facts stored before the header was asked: read once more. */
    val threeD: Boolean?,
    /** How it keeps the two eyes, if it says. */
    val stereo: Stereo? = null,
    /** Its header puts a part of it past its end (standard F125). Null: read before anybody looked. */
    val cut: Boolean? = null,
    /** The names of its sound are whole: also whether a TrueHD or a DD+ has Atmos was read from the file (standard B633). */
    val named: Boolean = false,
    /** Of an addon's: what was read had the length of the file (standard F168). */
    val measured: Boolean = false,
    // Only for details on this page. Never use a filename or catalog label as a header.
    val containerMime: String? = null,
    val videoMime: String? = null,
) {
    /** [s] with the header's word over the catalog's; what the header leaves unsaid stays. */
    fun applyTo(s: Source) = s.copy(
        quality = quality.takeIf { it != Quality.UNKNOWN } ?: s.quality, hdr = hdr != null, hdrFormat = hdr,
        // Until its sound has been read, the catalog's word on the Atmos stays.
        audioCodecs = if (audio.isEmpty()) s.audioCodecs
            else if (named) audio else SourceInfo.withAtmos(audio, s.atmos, s.audioCodecs), languages = languages.ifEmpty { s.languages },
        atmos = (s.atmos && (!named || audio.isEmpty())) || audio.any { "Atmos" in it }, subtitles = subtitles, threeD = s.threeD || threeD == true, stereo = stereo ?: s.stereo,
        playable = playable, cut = cut == true, audioTracks = tracks.orEmpty(),
    )

    /** With what playing it told of its sound: each track, and whether its name is whole. */
    internal fun heard(now: List<Pair<AudioTrack, Boolean>>): FileFacts {
        val whole = now.all { it.second }
        val before = tracks.orEmpty()
        if (now.isEmpty() || (!whole && before.size != now.size)) return this
        val all = now.mapIndexed { i, (track, told) -> if (told) track else before[i] }
        return copy(audio = all.map { it.name }.distinct(), tracks = all, named = named || whole)
    }

    internal fun toJson() = JSONObject().put("quality", quality.name).putOpt("hdr", hdr).put("audio", JSONArray(audio))
        .put("languages", JSONArray(languages)).put("subtitles", JSONArray(subtitles)).put("playable", playable)
        .putOpt("tracks", tracks?.let { list -> JSONArray(list.map { JSONObject().putOpt("language", it.language).put("name", it.name) }) })
        .putOpt("3d", threeD).putOpt("layout", stereo?.takeIf { threeD == true }?.let { LAYOUTS[it.layout] + if (it.rightFirst) "-r" else "" }).putOpt("cut", cut).put("named", named).put("measured", measured)

    companion object {
        /** As versions up to 0.7.2 wrote them, and as the standard does (F113). */
        private val RENAMED = mapOf("OPUS" to "Opus", "VORBIS" to "Vorbis", "MPEG" to "MP3", "MPEG-L2" to "MP2")
        private fun named(audio: String) = audio.substringBefore(' ').let { RENAMED[it]?.plus(audio.removePrefix(it)) ?: audio }

        /** As the standard writes them (F120). */
        private val LAYOUTS = mapOf(StereoLayout.SIDE_BY_SIDE to "sbs", StereoLayout.OVER_UNDER to "ou")

        internal fun parse(o: JSONObject): FileFacts {
            fun list(key: String) = o.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
            val layout = o.optString("layout")
            // In 3D, and stored before it was asked how, when that alone made it not playable: read once more.
            val howUnread = o.optBoolean("3d") && layout.isEmpty()
            return FileFacts(
                Quality.valueOf(o.getString("quality")), o.optString("hdr").ifEmpty { null },
                list("audio").map(::named), list("languages"), list("subtitles"), o.getBoolean("playable") || howUnread,
                o.optJSONArray("tracks")?.let { a ->
                    List(a.length()) { i -> a.getJSONObject(i).let { AudioTrack(it.optString("language").ifEmpty { null }, named(it.getString("name"))) } }
                },
                if (o.has("3d") && !howUnread) o.getBoolean("3d") else null,
                LAYOUTS.entries.firstOrNull { it.value == layout.removeSuffix("-r") }?.let { Stereo(it.key, layout.endsWith("-r")) },
                if (o.has("cut")) o.getBoolean("cut") else null,
                o.optBoolean("named"),
                o.optBoolean("measured"),
            )
        }
    }
}

/**
 * Every file read so far, kept on the device for good: a file never changes, so none is read twice. Except those of the user's own
 * servers, which go with their size and date of change (standard F120).
 */
object FileFactsStore {
    private lateinit var prefs: SharedPreferences
    private lateinit var stamps: SharedPreferences
    /** A file is another one under the same address: whoever keeps something else of it forgets it. Any thread. */
    @Volatile var onReplaced: (uri: String) -> Unit = {}
    /** A header has just been read: whoever keeps what the file's name said corrects it (standard F121). Any thread. */
    @Volatile var onRead: (uri: String, facts: FileFacts) -> Unit = { _, _ -> }
    private val known = mutableStateMapOf<String, FileFacts>()
    /** Another one with each header read. Compose state. */
    val revision = mutableIntStateOf(0)

    fun init(context: Context) {
        prefs = context.getSharedPreferences("file_facts", Context.MODE_PRIVATE)
        stamps = context.getSharedPreferences("file_stamps", Context.MODE_PRIVATE)
        // Up to 0.7.2 the key was the address itself: what was read stays under its hash, and no address is left on the disk.
        val old = prefs.all.filterKeys { !HASH.matches(it) }
        if (old.isNotEmpty()) prefs.edit { for ((uri, json) in old) { remove(uri); (json as? String)?.let { putString(hash(uri), it) } } }
        // Only what is on this disk: in a test, what another one left would say what plays.
        known.clear()
        for ((key, json) in prefs.all) runCatching { known[key] = FileFacts.parse(JSONObject(json as String)) }
    }

    private fun hash(uri: String) = hashOf(uri)
    private val HASH = Regex("[0-9a-f]{32}")

    fun has(s: Source) = has(s.uri)
    fun has(uri: String) = of(uri)?.let { it.tracks != null && it.threeD != null } == true
    /** What its header said, if it was read. Of an addon's file only if it was the file: before that was looked at, a notice may have been. */
    fun of(uri: String): FileFacts? = known[hash(uri)]?.takeIf { it.measured || !Addons.isOne(uri) }

    /** The file as the catalog describes it, corrected by its own header if it was read. Observable from Compose. */
    fun apply(s: Source): Source = of(s.uri)?.applyTo(s) ?: s

    /** [read] is of the file, not of what a link opened in its place. */
    internal fun put(uri: String, read: FileFacts) {
        val key = hash(uri)
        val facts = if (Addons.isOne(uri)) read.copy(measured = true) else read
        prefs.edit { putString(key, facts.toJson().toString()) }
        known[key] = facts
        revision.intValue++
        onRead(uri, facts)
    }

    /** Playing it told that it is cut short: what was read of it before nobody looked. Main thread. */
    fun putCut(uri: String) { of(uri)?.takeIf { it.cut != true }?.let { put(uri, it.copy(cut = true)) } }

    /** It plays, with [tracks]: the names of its sound are the file's own from here on (standard B633). Main thread. */
    @OptIn(UnstableApi::class)
    internal fun opened(uri: String, tracks: Tracks, engine: EngineKind) {
        val before = of(uri)
        // One of Origin's may have several videos, and MPV doesn't tell all of the picture.
        val now = if (before != null) before.heard(heard(tracks, engine))
            else if (engine == EngineKind.EXO && !uri.startsWith("origin:")) runCatching { facts(tracks) }.getOrNull() ?: return else return
        if (now != before) put(uri, now)
    }

    /**
     * A file of the user's own servers as a listing gives it now. With another size or date than when it was last [opened], what is
     * known of it was of another file. What the server doesn't say tells nothing. Any thread.
     */
    fun listed(uri: String, size: Long?, changed: Long?, opened: Boolean = false) {
        val key = hash(uri)
        val now = listOf(size, changed)
        val before = stamps.getString(key, null)?.split('|')?.map { it.toLongOrNull() }
        val replaced = before != null && before.zip(now).any { (a, b) -> a != null && b != null && a != b }
        if (replaced) {
            prefs.edit { remove(key) }
            known -= key
            onReplaced(uri)
        }
        // What it doesn't say this time is still what it said before.
        if (opened) now.mapIndexed { i, v -> v ?: before?.get(i).takeUnless { replaced } }.joinToString("|") { it?.toString().orEmpty() }.let { if (it != stamps.getString(key, null)) stamps.edit { putString(key, it) } }
        else if (replaced) stamps.edit { remove(key) }
    }

    /** [put] of what was [read] through a link that goes with [given], unless it opened something else in the file's place (standard F168). */
    internal fun keep(uri: String, read: FileFacts, given: AddonLink?) {
        if (given?.isAnother == true) {
            Playback.forget(uri)
            throw IOException("Not the file")
        }
        put(uri, read)
    }

    /** One at a time: each opens the file with every connection it may use. */
    private val turn = Mutex()

    /**
     * Opens the file like the player would, only as far as its track list. Throws when it can't be read. Main thread. [retry]: somebody asked for it
     * again, so with a new link: the one that failed would be given again for a while.
     */
    suspend fun read(context: Context, s: Source, retry: Boolean = false, onLink: () -> Unit = {}) = turn.withLock {
        if (!retry && has(s)) return@withLock
        if (retry) Playback.forget(s.uri)
        withTimeout(READ_TIMEOUT_MS) {
            val asked = runInterruptible(Dispatchers.IO) { askAhead(s.uri, s.season, s.episode) }
            onLink()
            withFile(context, asked, asked.videos.firstOrNull()) {
                keep(s.uri, factsOf(context.applicationContext, it), it.given)
            }
        }
    }

    /** The same while getting the file ready to play: what is read of it is kept. */
    internal suspend fun read(context: Context, uri: String, link: ResolvedLink, keeping: Keeping?) = turn.withLock {
        if (!has(uri)) withTimeout(READ_TIMEOUT_MS) {
            keep(uri, factsOf(context, link, keeping), link.given)
        }
    }

    /** [read] for whoever goes through many: null if this one can't be read, and a [NetworkFailure] when its server doesn't answer. */
    internal suspend fun readOrNull(context: Context, uri: String, link: ResolvedLink): FileFacts? = try {
        read(context.applicationContext, uri, link, null)
        of(uri)
    } catch (_: TimeoutCancellationException) {
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: NetworkFailure) {
        if (e.reason == FailureReason.UNREACHABLE) throw e else null
    } catch (_: Exception) {
        null
    }

    internal const val READ_TIMEOUT_MS = 60_000L
}

internal class NoVideoTrack : IOException()

/** What a file's server said: a [link], or for a release of Origin's its [videos]. */
class Asked(val link: ResolvedLink?, val videos: List<NzbFile> = emptyList())

/** The address of [file], one of the [all] of a release: a place is only ever resumed in the file it was left in (standard F61). */
fun fileUri(release: String, file: NzbFile, all: List<NzbFile>) = if (all.size == 1) release else "$release#" + partOf(file)
private fun partOf(file: NzbFile) = file.filename.replace("%", "%25").replace("#", "%23")

/** The videos of the release at [uri] that may be the one to play: the file itself if the address says which. Blocking. */
internal fun Origin.videosAt(uri: String, season: Int?, episode: Int?): List<NzbFile> {
    val videos = videos(Kept.store, releaseOf(uri).removePrefix("origin:"))
    val part = uri.substringAfter('#', "")
    return if (part.isEmpty()) matchingVideos(videos, season, episode) else videos.filter { partOf(it) == part }
}

/** Blocking. */
fun askFor(uri: String, season: Int?, episode: Int?): Asked {
    if (NetworkAddress.isOne(uri)) return Asked(networkLink(uri, Playback.secrets.networkServers))
    if (!uri.startsWith("origin:")) return Asked(Playback.resolveCached(uri))
    return Asked(null, releaseVideos(uri, season, episode))
}

/** What its addon says no longer lets it be opened before Play: nothing to tell anyone. */
private class NotAhead : CancellationException("Not before Play")

/** [askFor] when nobody pressed Play. Blocking. */
fun askAhead(uri: String, season: Int?, episode: Int?): Asked {
    if (!Addons.mayAheadNow(uri)) throw NotAhead()
    return askFor(uri, season, episode)
}

/** [block] with the link of [asked], or with a Usenet stream of [video], of [budget] bytes, that is closed afterwards. */
internal suspend fun withFile(
    context: Context, asked: Asked, video: NzbFile?, budget: Int = usenetBudget(context), block: suspend (ResolvedLink) -> Unit,
) {
    asked.link?.let { return block(it) }
    val stream = UsenetStream(video ?: return, Playback.secrets.usenetAccounts, budget, Playback.secrets.usenetLimit)
    try {
        runInterruptible(Dispatchers.IO) { stream.start() }
        block(ResolvedLink("usenet:video", video.filename, usenet = stream, keptAs = keptAs(video)))
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { stream.close() }
    }
}

/** How long the file of [req] is, by its header; null if it doesn't say, or can't be read soon. Main thread. */
internal suspend fun fileLengthMs(context: Context, req: PlayRequest): Long? = try {
    withTimeout(LENGTH_TIMEOUT_MS) {
        var length = C.TIME_UNSET
        val asked = runInterruptible(Dispatchers.IO) { askFor(req.uri, req.season, req.episode) }
        // Of a release with several videos, it isn't known yet which one it will be.
        withFile(context, asked, asked.videos.singleOrNull()) { link -> tracks(context.applicationContext, link) { length = it } }
        length.takeIf { it != C.TIME_UNSET }
    }
} catch (_: TimeoutCancellationException) {
    null
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private const val LENGTH_TIMEOUT_MS = 15_000L

@OptIn(UnstableApi::class)
internal suspend fun tracks(context: Context, link: ResolvedLink, keeping: Keeping? = null, onCut: () -> Unit = {}, onLength: (Long) -> Unit = {}): Tracks {
    val source = videoSource(link, videoHttp(parallel = true), keeping)
    val player = ExoPlayer.Builder(context, ReplayerRenderersFactory(context, null)).build()
    try {
        // Nothing is decoded: with every type off, the player still lists the tracks and whether it could play them.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        return suspendCancellableCoroutine { done ->
            player.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: Tracks) {
                    if (!tracks.isEmpty && done.isActive) onLength(player.duration)
                    if (!tracks.isEmpty && done.isActive) done.resumeWith(Result.success(tracks))
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (done.isActive) done.resumeWithException(link.network?.failure ?: link.usenet?.failure ?: link.given?.failure ?: error)
                }
            })
            player.setMediaSource(ProgressiveMediaSource.Factory(source, defaultExtractors(onCut)).createMediaSource(MediaItem.fromUri(link.url)))
            player.prepare()
        }
    } finally {
        player.release()
    }
}

private suspend fun factsOf(context: Context, link: ResolvedLink, keeping: Keeping? = null): FileFacts {
    val cut = AtomicBoolean()
    return facts(tracks(context, link, keeping, onCut = { cut.set(true) })).copy(cut = cut.get())
}

/** Whether [link]'s file is cut short, for MPV, which doesn't say; false if its header can't be read soon. Main thread. */
internal suspend fun isCut(context: Context, link: ResolvedLink): Boolean {
    val cut = AtomicBoolean()
    return try {
        withTimeout(LENGTH_TIMEOUT_MS) { tracks(context.applicationContext, link, onCut = { cut.set(true) }) }
        cut.get()
    } catch (_: TimeoutCancellationException) {
        false
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}

@OptIn(UnstableApi::class)
private fun facts(tracks: Tracks): FileFacts {
    fun formats(type: Int) = tracks.groups.filter { it.type == type }.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) to g.isTrackSupported(it) } }
    val (video, supported) = formats(C.TRACK_TYPE_VIDEO).firstOrNull() ?: throw NoVideoTrack()
    val audio = formats(C.TRACK_TYPE_AUDIO).map { it.first }
    val heard = heard(tracks, EngineKind.EXO)
    val dolbyVision = DvCodec.parse(video.codecs)
    return FileFacts(
        containerMime = video.containerMimeType,
        videoMime = video.sampleMimeType,
        quality = qualityOf(video.width, video.height),
        hdr = when {
            dolbyVision != null -> "DV ${dolbyVision.profile}"
            video.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
            video.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            else -> null
        },
        audio = heard.map { it.first.name }.distinct(),
        languages = languages(audio),
        subtitles = languages(formats(C.TRACK_TYPE_TEXT).map { it.first }),
        // Whether 3D does is up to Source.plays. Dolby Vision may still play converted or as its HDR10 base, and MPV takes what is small enough for the CPU.
        playable = supported || dolbyVision != null || (mpvAvailable && softwareDecodable(video.width, video.height)),
        tracks = heard.map { it.first },
        threeD = video.threeD,
        stereo = video.stereo,
        named = heard.all { it.second },
    )
}

/** How the picture of [tracks] keeps two eyes, by its header. */
@OptIn(UnstableApi::class)
internal fun stereoOf(tracks: Tracks): Stereo? = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }?.getTrackFormat(0)?.stereo

/** Each track of sound with its name, and whether that is all of it. */
@OptIn(UnstableApi::class)
private fun heard(tracks: Tracks, engine: EngineKind): List<Pair<AudioTrack, Boolean>> =
    tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g -> (0 until g.length).map(g::getTrackFormat) }
        .map { AudioTrack(languages(listOf(it)).firstOrNull(), audioName(it.sampleMimeType, it.channelCount, it.soundKind ?: it.codecs)) to it.nameTold(engine) }

private fun languages(formats: List<Format>) = formats.mapNotNull { SourceInfo.trackLanguage(it.language, it.label) }.distinct()

/** By width first: a 2.40:1 film in 4K is only 1600 lines tall. */
internal fun qualityOf(width: Int, height: Int): Quality = when {
    width <= 0 || height <= 0 -> Quality.UNKNOWN
    width > 2600 || height > 1440 -> Quality.UHD
    width > 1300 || height > 800 -> Quality.FHD
    width > 1000 || height > 600 -> Quality.HD
    else -> Quality.SD
}

/** The names the catalog uses, plus the channels: "DD+ Atmos 5.1". */
internal fun audioName(mime: String?, channels: Int, profile: String? = null): String {
    val layout = when (channels) { 1 -> "1.0"; 2 -> "2.0"; 6 -> "5.1"; 7 -> "6.1"; 8 -> "7.1"; else -> null }
    return listOfNotNull(audioCodecName(mime, profile) ?: "?", layout).joinToString(" ")
}

/** Standard F113. [profile] is FFmpeg's, or [soundKind], where it is known: only it tells the Atmos in a TrueHD or an MKV's DD+, and one DTS-HD from another. */
@OptIn(UnstableApi::class)
internal fun audioCodecName(mime: String?, profile: String? = null): String? {
    val codec = when (mime) {
        MimeTypes.AUDIO_AC3 -> "DD"
        MimeTypes.AUDIO_E_AC3 -> "DD+"
        MimeTypes.AUDIO_E_AC3_JOC -> "DD+ Atmos"
        MimeTypes.AUDIO_TRUEHD -> "TrueHD"
        MimeTypes.AUDIO_DTS -> "DTS"
        MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> listOf("DTS:X", "DTS-HD MA", "DTS-HD HRA").firstOrNull { it in profile.orEmpty() } ?: "DTS-HD"
        MimeTypes.AUDIO_DTS_X -> "DTS:X"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_RAW -> "PCM"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_MPEG_L2 -> "MP2"
        else -> mime?.substringAfter('/')?.removePrefix("x-")?.uppercase()
    }
    return if ((codec == "TrueHD" || codec == "DD+") && "Atmos" in profile.orEmpty()) "$codec Atmos" else codec
}
