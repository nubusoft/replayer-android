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
        assertEquals("Spanish · 5.1 · DD+", audio("Spanish 5.1"))
        assertEquals("Spanish", subtitle("Spanish"))
        assertEquals("Spanish · Forced", subtitle("Forced", forced = true))
        assertEquals("Spanish · Signs · Forced", subtitle("Signs", forced = true))
        assertEquals("Signs", subtitle("Signs", language = null))
        assertEquals("#1", subtitle(" ", language = null))
        assertEquals("only its name says it", "Spanish · Forzados (signs) · Forced", subtitle("Forzados (signs)"))
    }

    /** B628 */
    @Test fun `of the file's own name only what adds something is shown`() {
        fun label(name: String, language: String = "es", channels: Int = 8, mime: String = "audio/true-hd", kind: String? = "Dolby TrueHD + Dolby Atmos", shown: String = "Español (España)") =
            audioLabel(Format.Builder().setId("1").setLabel(name).setLanguage(language).setChannelCount(channels).setSampleMimeType(mime).setCodecs(kind).build()) { shown }
        val said = "Español (España) · 7.1 · TrueHD Atmos"
        assertEquals("$said · DCP Remasterizado", label("Castellano TrueHD Atmos 7.1 (DCP 7.1 Remasterizado)"))
        for (name in listOf("Castellano", "ESPAÑOL", "Spanish", "es", "spa", "Español - TrueHD Atmos [7.1]", "Spanish / Dolby TrueHD 7.1 (Dolby Atmos)")) assertEquals(name, said, label(name))
        assertEquals("$said · Comentarios del director", label("Comentarios del director"))
        assertEquals("$said · Comentarios (Director)", label("Español 7.1 - Comentarios (Director)"))
        assertEquals("$said · Comentarios por Juan", label("Comentarios por Juan"))
        assertEquals("$said · Doblaje 1982 · Redoblaje", label("Doblaje 1982 · Castellano · Redoblaje"))
        fun english(name: String, channels: Int, mime: String, kind: String? = null) = label(name, "en", channels, mime, kind, "Inglés")
        assertEquals("Inglés · 5.1 · DTS-HD MA", english("English DTS-HD Master Audio 5.1", 6, "audio/vnd.dts.hd", "DTS-HD MA"))
        assertEquals("Inglés · 5.1 · DD+", english("DDP5.1", 6, "audio/eac3"))
        assertEquals("Inglés · 5.1 · DD+", english("E-AC3 5.1 Inglés", 6, "audio/eac3"))
        assertEquals("Inglés · Stereo · DD · Commentary", english("Commentary (Dolby Digital 2.0 Stereo)", 2, "audio/ac3"))
        assertEquals("another format than what is shown adds something", "Inglés · 5.1 · DTS · DTS-HD", english("DTS-HD 5.1", 6, "audio/vnd.dts"))
        assertEquals("as many channels as it says", "Inglés · 5.1 · DD · 7.1", english("7.1", 6, "audio/ac3"))
        assertEquals("an everyday word isn't a code", "Inglés · 5.1 · DD · Comentarios en directo", english("Comentarios en directo", 6, "audio/ac3"))
        assertEquals("Spanish · Forzados", subtitle("Español - Forzados").removeSuffix(" · Forced"))
        assertEquals("Spanish · Forced", subtitle("Spanish [Forced]", forced = true))
        assertEquals("Spanish · SDH", subtitle("Spanish (SDH)"))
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
