// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.media3.common.C
import androidx.media3.common.Format
import org.junit.Assert.assertEquals
import org.junit.Test

/** Standard B633: a track's own name isn't written again when the label already has that exact text. */
class TrackLabelTest {
    private fun audio(name: String?) = audioLabel(Format.Builder().setId("1").setLabel(name).setChannelCount(6).setSampleMimeType("audio/eac3").build()) { "Spanish" }
    private fun subtitle(name: String?, forced: Boolean = false, language: String? = "Spanish") = subtitleLabel(
        Format.Builder().setId("1").setLabel(name).setSelectionFlags(if (forced) C.SELECTION_FLAG_FORCED else 0).build(), "Forced",
    ) { language }

    @Test fun `a name is written once`() {
        assertEquals("Spanish · 5.1 · DD+", audio("Spanish"))
        assertEquals("Spanish · 5.1 · DD+", audio("5.1"))
        assertEquals("Spanish · 5.1 · DD+ · Spanish 5.1", audio("Spanish 5.1"))
        assertEquals("Spanish", subtitle("Spanish"))
        assertEquals("Spanish · Forced", subtitle("Forced", forced = true))
        assertEquals("Spanish · Signs · Forced", subtitle("Signs", forced = true))
        assertEquals("Signs", subtitle("Signs", language = null))
        assertEquals("#1", subtitle(" ", language = null))
        assertEquals("only its name says it", "Spanish · Forzados (signs) · Forced", subtitle("Forzados (signs)"))
    }

    /** F113 */
    @Test fun `a format is called by its name, not by its container's tag`() {
        val of = mapOf(
            ("audio/ac3" to null) to "DD", ("audio/eac3-joc" to null) to "DD+ Atmos", ("audio/eac3" to null) to "DD+", ("audio/eac3" to "DD+ Atmos") to "DD+ Atmos",
            ("audio/true-hd" to "Dolby TrueHD + Dolby Atmos") to "TrueHD Atmos",
            ("audio/true-hd" to null) to "TrueHD", ("audio/vnd.dts" to null) to "DTS", ("audio/vnd.dts.hd" to null) to "DTS-HD",
            ("audio/vnd.dts.hd" to "DTS-HD MA") to "DTS-HD MA", ("audio/vnd.dts.hd" to "DTS-HD MA + DTS:X") to "DTS:X",
            ("audio/mp4a-latm" to "mp4a.40.2") to "AAC", ("audio/flac" to null) to "FLAC", ("audio/x-wmav2" to null) to "WMAV2", (null to null) to null,
        )
        for ((said, name) in of) assertEquals(name, audioCodecName(said.first, said.second))
    }
}
