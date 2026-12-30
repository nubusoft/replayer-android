// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.data

import android.content.SharedPreferences
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.edit
import com.replayer.app.catalog.PlaybackPrefs
import com.replayer.app.catalog.Quality
import com.replayer.app.catalog.SourceInfo
import com.replayer.app.catalog.TrackCombo
import com.replayer.app.nebula.Boot
import com.replayer.app.network.LibraryFolder
import com.replayer.app.network.NetworkAddress
import com.replayer.app.network.folderOf
import com.replayer.app.network.toJson
import org.json.JSONArray
import org.json.JSONObject

/** The lists that something was left out of, each logged once: they are read at every redraw. */
private val incomplete = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

/**
 * The entries of a stored list, without those that can't be read or come twice, by their [key] (standard F41b). [read]: of a list with
 * one entry alone; null, or a failure, if it isn't valid.
 */
internal fun <T : Any> JSONArray.readable(name: String, key: (T) -> Any, read: (JSONArray) -> T?): List<T> {
    val good = (0 until length()).mapNotNull { i -> runCatching { read(JSONArray().put(get(i))) }.getOrNull() }.distinctBy(key)
    if (good.size < length() && incomplete.add(name)) android.util.Log.w("replayer.settings", "$name: ${length() - good.size} of ${length()} left out")
    return good
}

/**
 * The user's Settings choices, on this device only (not secret: plain app-private preferences, like [Library]).
 * [revision] is Compose state, so screens that read a value redraw when it changes.
 */
class UserPrefs(private val sp: SharedPreferences, private val language: () -> String = { "es" }) {
    val revision = mutableIntStateOf(0)

    /** Names of versions up to 0.7.2 that changed (standard F41, F42). One that is there again was written by an older version since: it is the last word. */
    init {
        val all = sp.all
        val old = RENAMED.filterKeys { it in all }
        if (old.isNotEmpty()) sp.edit {
            for ((from, to) in old) {
                when (val v = all[from]) { is String -> putString(to, v); is Boolean -> putBoolean(to, v); is Long -> putLong(to, v); is Int -> putInt(to, v) }
                remove(from)
            }
        }
    }

    /** Most wanted first: they pick the file, its audio and its subtitles. Until set: the audio language of versions up to 0.5.0, else the app's. */
    var trackCombos: List<TrackCombo>
        get() = text("track_combos")?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?.let { all -> all.readable("track_combos", { it }) { TrackCombo.parse(it)?.single() }.takeIf { it.isNotEmpty() || all.length() == 0 } }
            ?: TrackCombo.defaults(text("x_audio_language")?.takeIf { it in SourceInfo.CHOICES } ?: language())
        set(v) = put { putString("track_combos", JSONArray(v.map { it.toJson() }).toString()) }

    /** A combination without subtitles still gets the audio's forced ones (what is said in other languages). */
    var forcedSubtitles: Boolean
        get() = yes("forced_subtitles", true)
        set(v) = put { putBoolean("forced_subtitles", v) }

    /** Never pick a file above this; null = whatever the device supports. */
    var maxQuality: Quality?
        get() = text("max_quality")?.let { n -> listOf(Quality.FHD, Quality.UHD).firstOrNull { it.name == n } }
        set(v) = put { if (v == null) remove("max_quality") else putString("max_quality", v.name) }

    var preferAtmos: Boolean
        get() = yes("prefer_atmos", true)
        set(v) = put { putBoolean("prefer_atmos", v) }

    var preferRemux: Boolean
        get() = yes("prefer_remux", true)
        set(v) = put { putBoolean("prefer_remux", v) }

    /** Volume boost in percent, one of [com.replayer.app.player.BOOST_LEVELS]; 100 = off. Set in Settings or the player. */
    var volumeBoost: Int
        get() = number("volume_boost", 100).takeIf { it in com.replayer.app.player.BOOST_LEVELS } ?: 100
        set(v) = put { putInt("volume_boost", v) }

    /** Subtitle look (Replayer for LG's options and defaults); each field is validated against its presets on read. */
    var subtitleStyle: SubtitleStyle
        get() {
            val d = SubtitleStyle()
            return SubtitleStyle(
                size = number("sub_size", d.size).takeIf { it in SubtitleStyle.SIZES } ?: d.size,
                text = text("sub_text")?.takeIf { it in SubtitleStyle.COLOURS } ?: d.text,
                textOpacity = number("sub_text_opacity", d.textOpacity).takeIf { it in SubtitleStyle.TEXT_OPACITIES } ?: d.textOpacity,
                background = text("sub_bg")?.takeIf { it in SubtitleStyle.COLOURS } ?: d.background,
                backgroundOpacity = number("sub_bg_opacity", d.backgroundOpacity).takeIf { it in SubtitleStyle.BACKGROUND_OPACITIES } ?: d.backgroundOpacity,
                font = text("sub_font")?.takeIf { it in SubtitleStyle.FONTS } ?: d.font,
            )
        }
        set(v) = put {
            putInt("sub_size", v.size).putString("sub_text", v.text).putInt("sub_text_opacity", v.textOpacity)
            putString("sub_bg", v.background).putInt("sub_bg_opacity", v.backgroundOpacity).putString("sub_font", v.font)
        }

    /** TV or touch interface (ui/Device.kt). */
    var interfaceMode: com.replayer.app.ui.InterfaceMode
        get() = com.replayer.app.ui.InterfaceMode.entries.firstOrNull { it.name == text("x_interface_mode") } ?: com.replayer.app.ui.InterfaceMode.AUTO
        set(v) = put { putString("x_interface_mode", v.name) }

    /** Of every text of the app, in % (standard B485b). */
    var textSize: Int
        get() = number("text_size", 100).takeIf { it in com.replayer.app.ui.TEXT_SIZES } ?: 100
        set(v) = put { putInt("text_size", v) }

    /** TVs: what sounds as the app opens. */
    var opening: com.replayer.app.player.Opening
        get() = com.replayer.app.player.Opening.of(text("x_opening"))
        set(v) = put { putString("x_opening", v.id) }

    /** On the app's first start only: which theme it opens with ([light]: a phone or tablet whose system is light, standard B700). */
    fun settleTheme(light: Boolean) {
        if (text("theme") == null) theme = if (light && sp.all.isEmpty()) "light" else com.replayer.app.ui.Graphite.id
    }

    /** The theme's id (ui/Themes.kt). */
    var theme: String
        get() = com.replayer.app.ui.themeOf(text("theme")).id
        set(v) = put { putString("theme", v) }

    /** Which logo a title shows, most wanted first. */
    var logoOrder: List<LogoKind>
        get() = text("logo_order")?.let { LogoKind.parse(it.split(',')) } ?: LogoKind.entries
        set(v) = put { putString("logo_order", v.joinToString(",") { it.name }) }

    /** Which library plays video (ExoPlayer by default); unknown values read as the default. */
    var playerEngine: com.replayer.app.player.EngineKind
        get() = if (!com.replayer.app.player.mpvAvailable) com.replayer.app.player.EngineKind.EXO else text("x_player_engine")?.let { n -> com.replayer.app.player.EngineKind.entries.firstOrNull { it.name == n } }
            ?: com.replayer.app.player.EngineKind.EXO
        set(v) = put { putString("x_player_engine", v.name) }

    /** Who decodes the audio (player/AudioDecoding.kt); a title can differ ([Library.softwareAudioFor]). */
    var audioDecoding: com.replayer.app.player.AudioDecoding
        get() = com.replayer.app.player.AudioDecoding.entries.firstOrNull { it.name == text("audio_decoding") } ?: com.replayer.app.player.AudioDecoding.AUTO
        set(v) = put { putString("audio_decoding", v.name) }

    /**
     * SSA/ASS keep their own styling (drawn by libass) instead of [subtitleStyle]; like mpv's `sub-ass-override=no`.
     * Off: they are drawn as plain text in the user's style. Read when a player opens.
     */
    var assFileStyle: Boolean
        get() = yes("ass_file_style", true)
        set(v) = put { putBoolean("ass_file_style", v) }

    /**
     * Play Dolby Vision profile 7 as 8.1 (enhancement layer dropped, RPU converted) on devices whose decoders lack
     * profile 7 but have 8. Only acts when the hardware says so (docs/dolby-vision.md).
     */
    var dolbyVisionConvert: Boolean
        get() = yes("dv_convert", true)
        set(v) = put { putBoolean("dv_convert", v) }

    /** TVs only: switch the screen to the video's refresh rate while it plays (player/FrameRate.kt). */
    var matchFrameRate: Boolean
        get() = yes("match_frame_rate", false)
        set(v) = put { putBoolean("match_frame_rate", v) }

    /** TVs: videos of 1080p or less go out at 1080p, so the TV upscales them instead of the player. */
    var matchResolution: Boolean
        get() = yes("match_resolution", false)
        set(v) = put { putBoolean("match_resolution", v) }

    /** Get ready, before Play is pressed, the file it will start ([Preparer]). */
    var prepare: Boolean
        get() = yes("prepare", true)
        set(v) = put { putBoolean("prepare", v) }

    /** TVs: what is half watched plays behind Home while the focus rests on it (player/Preview.kt), memory allowing (standard B233). */
    var preview: Boolean
        get() = yes("preview", true)
        set(v) = put { putBoolean("preview", v) }

    /** The two above are also for the files of addons, whose makers see each as played (standard B812). */
    var addonAhead: Boolean
        get() = yes("addon_ahead", true)
        set(v) = put { putBoolean("addon_ahead", v) }

    /** The first setup is over: seen to its end, skipped, or never needed (standard F174). */
    var setupDone: Boolean
        get() = yes(SETUP_DONE, false)
        set(v) = put { putBoolean(SETUP_DONE, v) }

    /** The most that [Kept] takes, in bytes: any from [KeptStore.LEAST_LIMIT], offered or not, or null when it is a [diskPercent]. */
    var diskLimit: Long?
        get() = if (diskPercent != null) null else (storedLimit()?.opt("bytes") as? Number)?.toLong()?.takeIf { it >= KeptStore.LEAST_LIMIT } ?: KeptStore.DEFAULT_LIMIT
        set(v) = put { putString("disk_limit", JSONObject().put("bytes", v).toString()) }

    /** The other way to say it: of what would be free without it. Read only, as Settings has no choice for it. */
    private val diskPercent: Int? get() = (storedLimit()?.opt("percent") as? Int)?.takeIf { it in 1..KeptStore.SHARE_PERCENT }

    private fun storedLimit() = runCatching { JSONObject(text("disk_limit")!!) }.getOrNull()

    /** Either, in bytes. [available]: what would be free without what is kept. */
    fun diskBytes(available: Long): Long = diskPercent?.let { available / 100 * it } ?: diskLimit ?: KeptStore.DEFAULT_LIMIT

    /** Update the catalog about once a day in the background (Wi-Fi, battery not low). */
    var backgroundSync: Boolean
        get() = yes("background_sync", true)
        set(v) = put { putBoolean("background_sync", v) }

    /** Ask the releases page each time the app opens whether there is a newer Replayer ([AppUpdates]). */
    var updateCheck: Boolean
        get() = yes("x_update_check", true)
        set(v) = put { putBoolean("x_update_check", v) }

    /** The repository to look in instead of the app's own (standard B810). */
    var updateSource: String?
        get() = text("update_source")?.let(Releases::address)
        set(v) = put { putString("update_source", v) }

    var updateFound: String?
        get() = text("x_update_found")
        set(v) = put { putString("x_update_found", v) }

    /** The version the user said "Not now" to. */
    var updateDeclined: String?
        get() = text("x_update_declined")
        set(v) = put { putString("x_update_declined", v) }

    /** The version being installed over this one: when it is there, the app opens again by itself ([Reopener]). */
    var updateReopen: String?
        get() = text("x_update_reopen")
        set(v) = put { putString("x_update_reopen", v) }

    /** The user accepted, once, that catalogs are other people's ([com.replayer.app.ui] asks before the first one is added). */
    var catalogNotice: Boolean
        get() = yes("catalog_notice", false)
        set(v) = put { putBoolean("catalog_notice", v) }

    /** Catalog location imported from the provider's addon package; null until one is imported (nothing is built in). */
    var catalogBoot: Boot?
        get() = text("catalog_boot")?.let { runCatching { Boot.parse(JSONObject(it)) }.getOrNull() }
        set(v) = put { if (v == null) remove("catalog_boot") else putString("catalog_boot", v.toJson().toString()); remove("x_catalog_updated"); remove("x_catalog_titles"); remove("x_catalog_failure") }

    /** When the catalog of [catalogBoot] was last brought up to date, whoever asked for it; 0 if never. */
    var catalogUpdated: Long
        get() = read(0L) { getLong("x_catalog_updated", 0) }
        set(v) = put { putLong("x_catalog_updated", v) }

    /** Why the last update of [catalogBoot]'s catalog failed, until one works (standard B157). */
    var catalogFailure: SyncFailure?
        get() = catalogBoot?.let { boot -> text("x_catalog_failure")?.let { runCatching { SyncFailure.parse(boot, JSONObject(it)) }.getOrNull() } }
        set(v) = put { if (v == null) remove("x_catalog_failure") else if (v.boot == catalogBoot) putString("x_catalog_failure", v.toJson().toString()) }

    /** The titles it had then; null if not known. */
    var catalogTitles: Int?
        get() = number("x_catalog_titles", -1).takeIf { it >= 0 }
        set(v) = put { if (v == null) remove("x_catalog_titles") else putInt("x_catalog_titles", v) }

    /** Folders of the user's servers, in the order they were added (standard F139). */
    var networkFavourites: List<NetworkAddress>
        get() = entries("network_favourites", ::folderOf)
        set(v) = put { putString("network_favourites", JSONArray(v.map { it.toJson() }).toString()) }

    /** Folders whose films and series are part of the catalog, in the order they were added (standard F139). */
    var networkLibrary: List<LibraryFolder>
        get() = entries("network_library") { o ->
            val id = o.optString("id").ifEmpty { null }
            val at = folderOf(o)
            if (id == null || at == null) null else LibraryFolder(at, o.optString("mode") == "catalog", o.optBoolean("headers"), id)
        }.distinctBy { it.id }
        set(v) = put {
            putString("network_library", JSONArray(v.map { it.toJson() }).toString())
        }

    /** The titles of [networkLibrary] show with the other providers' (standard B916). */
    var networkTitles: Boolean
        get() = yes("provider_network", true)
        set(v) = put { putBoolean("provider_network", v) }

    /** A server is no longer there, nor are its folders (standard B914, F139). */
    fun forgetServer(id: String) {
        if (networkLibrary.any { it.at.server == id }) networkLibrary = networkLibrary.filter { it.at.server != id }
        if (networkFavourites.any { it.server == id }) networkFavourites = networkFavourites.filter { it.server != id }
    }

    /** Only the folders of [servers] stay (F139). */
    fun keepServers(servers: Set<String>) = ((networkLibrary.map { it.at.server } + networkFavourites.map { it.server }).toSet() - servers).forEach(::forgetServer)

    /** The valid ones of a list kept as JSON. */
    private fun <T : Any> entries(name: String, read: (JSONObject) -> T?): List<T> = runCatching {
        val all = JSONArray(text(name) ?: return emptyList())
        all.readable(name, { it }) { read(it.getJSONObject(0)) }
    }.getOrDefault(emptyList())

    /** [original]: the title's original language, null when unknown. */
    fun playback(original: String? = null) = PlaybackPrefs(
        combos = trackCombos, original = original,
        maxQuality = maxQuality, preferAtmos = preferAtmos, preferRemux = preferRemux,
    )

    /** A value of another kind than the setting's (a file changed by hand) counts as none (standard F42). */
    private fun <T> read(none: T, stored: SharedPreferences.() -> T): T = try { sp.stored() } catch (_: ClassCastException) { none }
    private fun yes(name: String, none: Boolean) = read(none) { getBoolean(name, none) }
    private fun number(name: String, none: Int) = read(none) { getInt(name, none) }
    private fun text(name: String): String? = read(null) { getString(name, null) }

    private fun put(change: SharedPreferences.Editor.() -> Unit) {
        sp.edit(action = change)
        revision.intValue++
    }

    internal companion object {
        const val SETUP_DONE = "setup_done"

        /** What only this app has begins with `x_`. */
        val RENAMED = listOf("interface_mode", "opening", "player_engine", "update_check", "update_found", "update_declined", "catalog_updated", "audio_language")
            .associateWith { "x_$it" } + ("network_titles" to "provider_network")
    }
}
