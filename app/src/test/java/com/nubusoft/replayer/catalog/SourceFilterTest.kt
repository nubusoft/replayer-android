// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceFilterTest {
    private fun file(id: Long, quality: Quality, hdr: Boolean = false, languages: List<String> = listOf("es")) =
        Source(id, "nebula://$id", quality, hdr, false, languages, emptyList(), false, 0)
    private val files = listOf(file(1, Quality.UHD, hdr = true), file(2, Quality.UHD), file(3, Quality.FHD))

    @Test fun offersOnlyWhatSplitsTheList() {
        assertEquals(listOf(SourceFilter.UHD, SourceFilter.FHD, SourceFilter.HDR), SourceFilter.useful(files))
        assertEquals(emptyList<SourceFilter>(), SourceFilter.useful(files.take(1)))
    }

    @Test fun soundsReplaceEachOtherAndSayNothingTwice() {
        fun sound(id: Long, vararg codecs: String) = file(id, Quality.UHD).copy(audioCodecs = codecs.toList(), atmos = codecs.any { "Atmos" in it })
        val some = listOf(sound(1, "TrueHD Atmos", "DD"), sound(2, "DTS-HD MA"), sound(3, "DD"))
        // TrueHD would keep the same file as TrueHD Atmos, and DTS the same as DTS-HD.
        assertEquals(listOf(SourceFilter.TRUEHD_ATMOS, SourceFilter.DTS_HD, SourceFilter.DD), SourceFilter.useful(some))
        assertEquals(setOf(SourceFilter.DD), SourceFilter.toggle(setOf(SourceFilter.TRUEHD_ATMOS), SourceFilter.DD))
    }

    @Test fun qualitiesReplaceEachOtherAndTheRestAddUp() {
        var chosen = SourceFilter.toggle(emptySet(), SourceFilter.FHD)
        chosen = SourceFilter.toggle(chosen, SourceFilter.UHD)
        assertEquals(listOf(1L, 2L), files.filteredBy(chosen).map { it.linkId })
        chosen = SourceFilter.toggle(chosen, SourceFilter.HDR)
        assertEquals(listOf(1L), files.filteredBy(chosen).map { it.linkId })
        assertEquals(setOf(SourceFilter.UHD), SourceFilter.toggle(chosen, SourceFilter.HDR))
    }
}
