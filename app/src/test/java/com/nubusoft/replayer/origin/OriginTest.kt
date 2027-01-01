// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.origin

import com.nubusoft.replayer.catalog.*
import com.nubusoft.replayer.usenet.NzbFile
import org.junit.Assert.*
import org.junit.Test

class OriginTest {
    @Test fun bases() {
        // F52: whatever a server's address can be is taken as written.
        listOf("https://example.org/api", "https://example.org/a%20b/%C3%B1", "https://example.org/a//b", "https://example.org//a",
            "https://example.org/%252e%252e/a", "https://example.org/a..b/...").forEach { assertTrue(it, validBase(it)) }
        listOf("http://example.org", "https://user@example.org", "https://example.org/#token",
            "https://example.org/?key=x", "https://example.org/../a", "https://example.org/a/", "https://example.org/a/.", "https://example.org/%2e%2e/a", "https://example.org/.%2e", "https://example.org/%2E/a",
            "https://example.org/a%2f..%2fb", "https://example.org/a%", "https://example.org/a%2", "https://example.org/a%zz").forEach { assertFalse(it, validBase(it)) }
    }

    @Test fun newznab() {
        val data = """<rss xmlns:n="urn:newznab"><channel><item><guid>abc</guid><title>Fixture</title>
            <n:attr name="category" value="5040"/><n:attr name="metasource" value="tmdb"/>
            <n:attr name="tmdbid" value="42"/><n:attr name="resolution" value="2160p"/>
            <n:attr name="language" value="eng,spa"/><n:attr name="season" value="S03"/>
            <n:attr name="episode" value="E11"/></item><item><guid>../bad</guid></item></channel></rss>"""
        val r = releases(data.toByteArray()).single()
        assertEquals(42L, r.tmdb)
        assertEquals(MediaType.SERIES, r.type)
        val f = r.source(0)
        assertEquals(Quality.UHD, f.quality)
        assertEquals(listOf("en", "es"), f.languages)
        assertEquals(3, f.season)
        assertEquals(11, f.episode)
        assertNull(releases(data.replace("value=\"tmdb\"", "value=\"tvdb\"").toByteArray()).single().tmdb)
    }

    @Test(expected = IllegalArgumentException::class)
    fun noEntities() { releases("<!DOCTYPE x><rss/>".toByteArray()) }

    @Test fun packSelection() {
        val files = listOf("show.s02e03.mkv", "show.2x03.mp4", "show.s02e030.mkv").map { NzbFile(it, emptyList(), 0) }
        assertEquals(files.take(2), matchingVideos(files, 2, 3))
        assertTrue(matchingVideos(files, 3, 3).isEmpty())
        assertEquals(files, matchingVideos(files, null, null))
    }

    @Test fun identityIncludesMediaType() {
        fun card(id: Long, type: MediaType) = TitleCard(id, id, type, "Same", null, null, null, null, Quality.UNKNOWN, false)
        val m = card(1, MediaType.MOVIE)
        val s = card(1, MediaType.SERIES)
        val other = card(2, MediaType.MOVIE)
        assertEquals(listOf(m, s, other), mergeRanks(listOf(m, other), listOf(s, m)))
        // In one position, the larger id first (F117), whichever provider has it.
        assertEquals(listOf(other, m), mergeRanks(listOf(m), listOf(other)))
        assertEquals(listOf(other, m), mergeRanks(listOf(other), listOf(m)))
    }

    @Test fun aReleaseIsIn3dWhenItsNameSaysHow() {
        fun threeD(name: String) = Release("a", name, null, null, emptyMap()).source(0).threeD
        for (name in listOf("Film.2009.3D.HSBS.1080p", "Film.2009.3D.Half-OU.1080p", "Film 3D SBS", "Film.3D.H-SBS.x264")) assertTrue(name, threeD(name))
        for (name in listOf("Step.Up.3D.2010.1080p", "Running.Man.SBS.WEB-DL", "Film.2009.1080p")) assertTrue(name, !threeD(name))
    }

    /** F180 */
    @Test fun whatItLeavesEmptyComesFromTheReleasesName() {
        fun said(name: String, vararg attrs: Pair<String, String>) = Release("a", name, null, null, mapOf(*attrs)).source(0).run { listOf(quality, hdr, remux, audioCodecs, atmos) }
        assertEquals(listOf(Quality.UHD, true, true, listOf("TrueHD Atmos"), true), said("Film.2020.2160p.DV.TrueHD.7.1.Atmos.REMUX"))
        assertEquals("its own first", listOf(Quality.FHD, false, false, listOf("DD"), false), said("Film.2020.2160p.HDRip.DTS-GROUP", "resolution" to "1080p", "audio" to "AC3"))
        assertEquals(listOf(Quality.UHD, false, false, listOf("TrueHD Atmos"), true), said("Film.2160p.Atmos", "audio" to "TrueHD"))
        assertEquals(listOf(Quality.FHD, false, true, listOf("DTS-HD MA"), false), said("Film.2020.BDRemux.1080p.DTS-HD.MA"))
        assertEquals("a name that says nothing", listOf(Quality.UNKNOWN, false, false, emptyList<String>(), false), said("Film"))
    }
}
