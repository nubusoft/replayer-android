// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

/** The kinds of sound people look for, by the names that files are given here: "TrueHD Atmos", "DTS:X 7.1". In the order they are shown. */
enum class Sound(val label: String) {
    TRUEHD_ATMOS("TrueHD Atmos"),
    DDP_ATMOS("DD+ Atmos"),
    /** Nobody says what carries it. */
    ATMOS("Atmos"),
    DTS_X("DTS:X"),
    TRUEHD("TrueHD"),
    DTS_HD("DTS-HD"),
    DTS("DTS"),
    DDP("DD+"),
    DD("DD");

    /** With objects: these are worth a tag of their own. */
    val spatial get() = this <= DTS_X

    /** Whether an audio with this name is of this kind. TrueHD and DD+ are so with Atmos too, and DTS is any of its family. */
    fun names(audio: String): Boolean = when (this) {
        TRUEHD_ATMOS, DDP_ATMOS -> audio.startsWith(label)
        ATMOS -> "Atmos" in audio && !TRUEHD_ATMOS.names(audio) && !DDP_ATMOS.names(audio)
        DTS -> audio.startsWith(label)
        else -> audio.substringBefore(' ') == label
    }

    fun isIn(codecs: List<String>, atmos: Boolean): Boolean =
        codecs.any(::names) || this == ATMOS && atmos && codecs.none { "Atmos" in it }

    companion object {
        /** All of a file's kinds in one number, as the catalog's sound table keeps them. */
        fun mask(codecs: List<String>, atmos: Boolean): Int = mask(entries.filter { it.isIn(codecs, atmos) })
        fun mask(sounds: List<Sound>): Int = sounds.fold(0) { m, s -> m or (1 shl s.ordinal) }

        /** The kinds with objects that [files] have, each once. */
        fun spatial(files: List<Source>): List<Sound> = entries.filter { s -> s.spatial && files.any { s.isIn(it.audioCodecs, it.atmos) } }
    }
}

/** The choices of the sound menu in Movies, Series and Search. */
enum class SoundChoice(vararg sounds: Sound) {
    TRUEHD_ATMOS(Sound.TRUEHD_ATMOS),
    DDP_ATMOS(Sound.DDP_ATMOS),
    ANY_ATMOS(Sound.TRUEHD_ATMOS, Sound.DDP_ATMOS, Sound.ATMOS),
    DTS_X(Sound.DTS_X),
    TRUEHD(Sound.TRUEHD),
    DTS_HD(Sound.DTS_HD);

    /** Null: it needs a translated name. */
    val label = sounds.singleOrNull()?.label
    val mask = Sound.mask(sounds.toList())
}
