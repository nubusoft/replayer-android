// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

/** One choice above a title's files. Choices in the same [group] exclude each other; the rest add up. */
enum class SourceFilter(val group: Int, val matches: (Source) -> Boolean) {
    UHD(0, { it.quality == Quality.UHD }),
    FHD(0, { it.quality == Quality.FHD }),
    HD(0, { it.quality == Quality.HD }),
    HDR(1, { it.hdr }),
    TRUEHD_ATMOS(2, { it.sounds(Sound.TRUEHD_ATMOS) }),
    DDP_ATMOS(2, { it.sounds(Sound.DDP_ATMOS) }),
    ATMOS(2, { it.sounds(Sound.ATMOS) }),
    DTS_X(2, { it.sounds(Sound.DTS_X) }),
    TRUEHD(2, { it.sounds(Sound.TRUEHD) }),
    DTS_HD(2, { it.sounds(Sound.DTS_HD) }),
    DTS(2, { it.sounds(Sound.DTS) }),
    DDP(2, { it.sounds(Sound.DDP) }),
    DD(2, { it.sounds(Sound.DD) }),
    REMUX(3, { it.remux }),
    SPANISH(4, { "es" in it.languages || SourceInfo.LATIN_AMERICAN in it.languages }),
    ENGLISH(5, { "en" in it.languages }),
    ;

    companion object {
        /** Only the filters that would leave out some of [sources] but not all, and no two sounds for the same files: the others change nothing. */
        fun useful(sources: List<Source>): List<SourceFilter> = entries.map { it to sources.filter(it.matches) }
            .filter { (_, kept) -> kept.size in 1 until sources.size }
            .distinctBy { (f, kept) -> if (f.group == SOUND) kept else f }.map { it.first }

        private const val SOUND = 2

        fun toggle(chosen: Set<SourceFilter>, f: SourceFilter): Set<SourceFilter> =
            if (f in chosen) chosen - f else chosen.filterTo(mutableSetOf(f)) { it.group != f.group }
    }
}

private fun Source.sounds(sound: Sound) = sound.isIn(audioCodecs, atmos)

fun List<Source>.filteredBy(chosen: Set<SourceFilter>): List<Source> = filter { s -> chosen.all { it.matches(s) } }
