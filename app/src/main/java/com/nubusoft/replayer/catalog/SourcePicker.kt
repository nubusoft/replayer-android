// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

/** What the screen and decoder can show. Filled from the Android display's modes and HDR capabilities. */
data class DeviceCaps(val maxQuality: Quality = Quality.UHD, val hdr: Boolean = false)

/** The user's choices for "best source" (Settings). */
data class PlaybackPrefs(
    /** Most wanted first. */
    val combos: List<TrackCombo> = TrackCombo.defaults("es"),
    /** The title's original language, ISO 639-1; null when unknown. */
    val original: String? = null,
    /** Never pick above this, even if the device could; null = what the device supports. */
    val maxQuality: Quality? = null,
    val preferAtmos: Boolean = true,
    val preferRemux: Boolean = true,
    /** 3D files are shown in 2D, so they can be picked when there is nothing else (standard B328). */
    val stereo2d: Boolean = true,
)

/**
 * Orders a title's files, best first, for the Play button. Files known not to play here go last, before
 * them those in 3D, which show half of their detail (standard B328), and before these those cut short (standard F125); then, by importance:
 * 1. Audio and subtitles: the first combination beats the second (subtitles only count against a file that was read and
 *    lacks them), and Spanish and English come before the rest; a file that does not say counts as Spanish (the
 *    catalog is), so a 4K file isn't passed over for a labelled 1080p one; other languages last.
 * 2. Resolution: the highest that does not exceed the device (and the user's cap); above-cap files go last.
 * 3. At the same resolution, a file that says it has the language before one that does not say.
 * 4. HDR when the screen supports it, SDR when it does not.
 * 5. Atmos, then remux (if preferred), then the bigger file.
 */
object SourcePicker {
    /** How soon [s] meets one of the user's combinations: 0 is the first of them. */
    fun language(s: Source, prefs: PlaybackPrefs): Int {
        val wanted = prefs.combos.map { it.languages(prefs.original) to it.subtitles } + listOf(listOf("es") to null, listOf("en") to null)
        val spoken = s.languages.ifEmpty { listOf("es") }
        val i = wanted.indexOfFirst { (audio, subtitles) ->
            audio.any { it in spoken } && (subtitles == null || s.subtitles.isEmpty() || subtitles in s.subtitles)
        }
        return if (i >= 0) i else wanted.size
    }

    fun rank(sources: List<Source>, prefs: PlaybackPrefs, caps: DeviceCaps): List<Source> {
        val cap = minOf(caps.maxQuality.rank, prefs.maxQuality?.rank ?: Int.MAX_VALUE)
        return sources.sortedWith(
            compareBy<Source> { !it.plays(prefs.stereo2d) }
                .thenBy { it.threeD }
                .thenBy { it.cut }
                .thenBy { language(it, prefs) }
                .thenBy { if (it.quality.rank > cap) 1 else 0 }
                .thenByDescending { it.quality.rank }
                .thenBy { it.languages.isEmpty() }
                .thenByDescending { it.hdr == caps.hdr }
                .thenByDescending { prefs.preferAtmos && it.atmos }
                .thenByDescending { prefs.preferRemux && it.remux }
                .thenByDescending { it.sizeBytes }
                .thenBy { it.order }
                .thenBy { it.uri.hashCode() },
        )
    }

    /**
     * The file that Play, the next episode and a random one start. Never one that can't be played here (standard
     * B328, B329): those are only picked by hand, and one in 3D only if there is nothing else. One without https only if there is nothing else, to say why it doesn't play (F168).
     */
    fun best(sources: List<Source>, prefs: PlaybackPrefs, caps: DeviceCaps): Source? = 
        rank(sources, prefs, caps).filter { it.plays(prefs.stereo2d) }.let { all -> all.firstOrNull { it.secure } ?: all.firstOrNull() }
}
