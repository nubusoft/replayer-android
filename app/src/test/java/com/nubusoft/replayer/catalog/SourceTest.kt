// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceTest {
    @Test
    fun languagesAreNormalised() {
        assertEquals(listOf("es"), SourceInfo.languages("esp"))
        assertEquals(listOf("es", "en"), SourceInfo.languages("spa, eng"))
        assertEquals(listOf("es"), SourceInfo.languages("spa AAC"))
        assertEquals(emptyList<String>(), SourceInfo.languages("mp2"))
        val probe = """{"audio":[{"lang":"eng","codec":"eac3","channels":6},{"lang":"spa"}],"video":{"codec":"HEVC"}}"""
        assertEquals("mediainfo wins over the audio text", listOf("en", "es"), SourceInfo.languages("spa", probe))
        assertEquals(6, SourceInfo.probe(probe)!!.channels)
        assertEquals("hevc", SourceInfo.probe(probe)!!.videoCodec)
        assertNull(SourceInfo.probe(probe)!!.fps)
        assertEquals(23.976, SourceInfo.probe("""{"video":{"fps":23.976}}""")!!.fps!!, 0.0)
        assertNull(SourceInfo.probe("""{"video":{"fps":"?"}}"""))
        assertNull(SourceInfo.probe("{}")?.channels)
        assertNull(SourceInfo.probe("not json"))
    }

    @Test
    fun codecsArePrettified() {
        assertEquals(listOf("DTS-HD MA", "DD"), codecs("DTSHD-MA,AC3"))
        assertEquals(listOf("TrueHD Atmos"), codecs("TrueHD Atmos"))
        assertEquals(listOf("AAC", "MP3", "FLAC", "Opus"), codecs("aac,mp3,flac,opus"))
        assertEquals(emptyList<String>(), codecs(""))
    }

    private fun codecs(info: String, vararg tracks: Pair<String, String>) = SourceInfo.audio(
        info, tracks.joinToString(",", """{"audio":[""", "]}") { (codec, title) -> """{"codec":"$codec","title":"$title"}""" }).codecs

    @Test
    fun aFilesOwnTracksSayMoreThanItsLabels() {
        assertEquals(listOf("TrueHD Atmos", "DD"), codecs("", "truehd" to "Inglés TrueHD Atmos 7.1", "ac3" to "Castellano DD 5.1"))
        assertEquals(listOf("DTS-HD MA", "DTS:X", "DTS-HD HRA", "DTS"), codecs("", "dts" to "DTS-HD MA 5.1", "dts" to "DTS-X 7.1", "dts" to "DTS-HD HRA", "dts" to "DTS 5.1"))
        assertEquals("the labels say which DTS", listOf("DD", "DTS-HD MA"), codecs("DTSHD-MA", "ac3" to "", "dts" to ""))
        assertEquals("the tracks win", listOf("DD"), codecs("EAC3", "ac3" to ""))
        assertEquals(listOf("PCM", "FLAC"), codecs("", "pcm_s24le" to "", "flac" to ""))
        assertEquals("unreadable: the labels", listOf("DD"), SourceInfo.audio("AC3", "{broken").codecs)
    }

    @Test
    fun atmosOnItsOwnBelongsToWhatCanCarryIt() {
        assertEquals(listOf("DD+ Atmos"), codecs("Atmos,EAC3"))
        assertEquals(listOf("TrueHD Atmos", "DD"), codecs("Atmos,TrueHD,AC3"))
        assertEquals(listOf("TrueHD Atmos", "DD"), codecs("Atmos", "truehd" to "", "ac3" to ""))
        // Both or neither: it has Atmos and nobody says of which kind.
        for (info in listOf("Atmos,TrueHD,EAC3", "Atmos,AC3", "Atmos", "DTSHD-MA,Atmos")) {
            val audio = SourceInfo.audio(info)
            assertTrue(info, audio.atmos && audio.codecs.none { "Atmos" in it })
            assertTrue(info, Sound.ATMOS.isIn(audio.codecs, audio.atmos))
        }
        assertEquals("a label names it", listOf("DD+ Atmos", "TrueHD"), codecs("EAC3 Atmos", "eac3" to "", "truehd" to ""))
    }

    @Test
    fun soundsByTheirNames() {
        fun of(vararg codecs: String, atmos: Boolean = false) = Sound.entries.filter { it.isIn(codecs.toList(), atmos) }
        assertEquals(listOf(Sound.TRUEHD_ATMOS, Sound.TRUEHD), of("TrueHD Atmos 7.1", atmos = true))
        assertEquals(listOf(Sound.DDP_ATMOS, Sound.DDP, Sound.DD), of("DD+ Atmos", "DD 5.1", atmos = true))
        assertEquals(listOf(Sound.DTS_X, Sound.DTS), of("DTS:X 7.1"))
        assertEquals(listOf(Sound.DTS_HD, Sound.DTS), of("DTS-HD MA"))
        assertEquals(listOf(Sound.DTS), of("DTS 5.1"))
        assertEquals("any Atmos", 0b111, SoundChoice.ANY_ATMOS.mask)
    }

    @Test
    fun qualityParsing() {
        assertEquals(Quality.UHD, Quality.of("4K"))
        assertEquals(Quality.HD, Quality.of("HD"))
        assertEquals(Quality.UNKNOWN, Quality.of(""))
        assertEquals(Quality.FHD, Quality.of("1080p WEB-DL"))
        assertEquals(Quality.UHD, Quality.of("2160p HDR"))
        assertEquals(Quality.UHD, Quality.of("UHD"))
        assertEquals(Quality.FHD, Quality.of("FullHD"))
        assertEquals(Quality.HD, Quality.of("720p"))
        assertEquals(Quality.SD, Quality.of("DVDRip 480p"))
        assertEquals(Quality.UNKNOWN, Quality.of("WEB-DL"))
    }

    private fun src(id: Long, q: Quality, langs: List<String> = listOf("es"), hdr: Boolean = false, atmos: Boolean = false,
                    remux: Boolean = false, size: Long = 1) =
        Source(id, "nebula://$id", q, hdr, remux, langs, emptyList(), atmos, size)

    private fun best(vararg s: Source, prefs: PlaybackPrefs = PlaybackPrefs(), caps: DeviceCaps = DeviceCaps()) =
        SourcePicker.best(s.toList(), prefs, caps)!!.linkId

    @Test
    fun aFileThatCantBePlayedHereIsNeverTheBest() {
        // Standard B328 and B329: not even when it is the only one, as in an episode with a single file.
        val threeD = src(1, Quality.UHD).copy(playable = false, threeD = true)
        assertEquals(null, SourcePicker.best(listOf(threeD), PlaybackPrefs(), DeviceCaps()))
        assertEquals(null, SourcePicker.best(listOf(threeD, src(2, Quality.SD).copy(playable = false)), PlaybackPrefs(), DeviceCaps()))
        assertEquals(3L, best(threeD, src(3, Quality.SD, listOf("fr"))))
        assertEquals("the list still has it", 1, SourcePicker.rank(listOf(threeD), PlaybackPrefs(), DeviceCaps()).size)
    }

    /** B328 */
    @Test
    fun aFileIn3dIsTheBestOnlyWithNothingElse() {
        val threeD = src(1, Quality.UHD).copy(threeD = true, stereo = com.nubusoft.replayer.player.Stereo(com.nubusoft.replayer.player.StereoLayout.SIDE_BY_SIDE))
        assertEquals(1L, best(threeD))
        assertEquals(1L, best(threeD, src(2, Quality.SD).copy(playable = false)))
        assertEquals("whatever the other is", 3L, best(threeD, src(3, Quality.SD, listOf("fr")).copy(cut = true)))
        assertEquals("one that can't be opened is no other", 1L, best(threeD, src(4, Quality.HD).copy(secure = false)))
        val untold = threeD.copy(stereo = null)
        assertEquals("nobody knows how it is stored", null, SourcePicker.best(listOf(untold), PlaybackPrefs(), DeviceCaps()))
        assertEquals("in the list: with the setting, without it", listOf(true to true, false to true), listOf(threeD, untold).map { it.plays(true) to it.plays(false) })
        val off = PlaybackPrefs(stereo2d = false)
        for (only in listOf(threeD, untold)) assertEquals("the setting is off: the screen shows them all", 1L, best(only, prefs = off))
        assertEquals("nor then before another", 3L, best(threeD, src(3, Quality.SD), prefs = off))
    }

    @Test
    fun languageComesFirst() {
        assertEquals(2L, best(src(1, Quality.UHD, listOf("en")), src(2, Quality.HD)))
        assertEquals("unknown beats a known other language", 2L, best(src(1, Quality.UHD, listOf("en")), src(2, Quality.HD, emptyList())))
    }

    @Test
    fun anUnlabelledFileCountsAsSpanish() {
        assertEquals("4K without a language beats a labelled 1080p", 1L, best(src(1, Quality.UHD, emptyList()), src(2, Quality.FHD)))
        assertEquals("the labelled one wins at the same resolution", 2L, best(src(1, Quality.UHD, emptyList()), src(2, Quality.UHD)))
        val english = PlaybackPrefs(combos = listOf(TrackCombo("en"), TrackCombo("es")))
        assertEquals(2L, best(src(1, Quality.UHD, emptyList()), src(2, Quality.FHD, listOf("en")), prefs = english))
    }

    @Test
    fun aJapaneseTitlePicksItsJapaneseFileButADubDoesNot() {
        val anime = PlaybackPrefs(combos = listOf(TrackCombo("ja", onlyOriginal = true, subtitles = "es"), TrackCombo("es")), original = "ja")
        val dual = src(1, Quality.FHD, listOf("ja", "es"))
        val dubbed = src(2, Quality.UHD)
        assertEquals(1L, best(dubbed, dual, prefs = anime))
        assertEquals("made in English", 2L, best(dubbed, dual, prefs = anime.copy(original = "en")))
        assertEquals("nobody knows", 2L, best(dubbed, dual, prefs = anime.copy(original = null)))
        val read = dual.copy(subtitles = listOf("en"))
        assertEquals("read, and without the subtitles", 2L, best(dubbed, read, prefs = anime))
        assertEquals("with none at all it still meets it (standard B311)", 1L, best(dubbed, dual.copy(subtitles = emptyList()), prefs = anime))
    }

    @Test
    fun qualityIsCappedByDeviceAndUser() {
        assertEquals(1L, best(src(1, Quality.UHD), src(2, Quality.FHD)))
        assertEquals(2L, best(src(1, Quality.UHD), src(2, Quality.FHD), caps = DeviceCaps(maxQuality = Quality.FHD)))
        assertEquals(2L, best(src(1, Quality.UHD), src(2, Quality.FHD), prefs = PlaybackPrefs(maxQuality = Quality.FHD)))
        assertEquals("over cap still plays when it is all there is", 1L, best(src(1, Quality.UHD), caps = DeviceCaps(maxQuality = Quality.HD)))
    }

    @Test
    fun hdrFollowsTheScreenThenAtmosRemuxSize() {
        assertEquals(2L, best(src(1, Quality.UHD, hdr = true), src(2, Quality.UHD)))
        assertEquals(1L, best(src(1, Quality.UHD, hdr = true), src(2, Quality.UHD), caps = DeviceCaps(hdr = true)))
        assertEquals(2L, best(src(1, Quality.UHD), src(2, Quality.UHD, atmos = true)))
        assertEquals(2L, best(src(1, Quality.UHD, size = 9), src(2, Quality.UHD, remux = true)))
        assertEquals(1L, best(src(1, Quality.UHD, size = 9), src(2, Quality.UHD, size = 3)))
    }

    /** B311: a file cut short plays only when it's the only one. */
    @Test
    fun aFileCutShortGoesAfterTheOthers() {
        val cut = src(1, Quality.UHD).copy(cut = true)
        val other = src(2, Quality.SD)
        assertEquals(other, SourcePicker.best(listOf(cut, other), PlaybackPrefs(), DeviceCaps()))
        assertEquals(cut, SourcePicker.best(listOf(cut, other.copy(playable = false)), PlaybackPrefs(), DeviceCaps()))
    }
}
