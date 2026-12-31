// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import android.app.Application
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** F140 and F141. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class RecogniseTest {
    private fun of(path: String) = named(path.split('/'), 2026)
    private fun film(title: String, year: Int?, id: Long? = null) = Named(MediaType.MOVIE, title, year, id)
    private fun episode(title: String, season: Int, episode: Int, id: Long? = null) = Named(MediaType.SERIES, title, id = id, season = season, episode = episode)
    private fun all(vararg names: Pair<String, Named?>) = names.forEach { (path, what) -> assertEquals(path, what, of(path)) }

    /** The list that the standard has for every app. Skipped where the standard isn't beside this folder. */
    @Test fun `every name of the standard's list`() {
        val file = java.io.File("../../replayer-standard/tests/recognise.json")
        org.junit.Assume.assumeTrue("no standard at ${file.absolutePath}", file.exists())
        val list = org.json.JSONObject(file.readText())
        val cases = list.getJSONArray("cases").let { a -> List(a.length()) { a.getJSONObject(it) } }
        fun said(o: org.json.JSONObject) = listOf("kind", "season", "episode", "tmdb", "title", "year").map { k -> if (o.isNull(k)) null else o.get(k).toString() }
        val wrong = cases.mapNotNull { c ->
            val path = c.getJSONArray("path").let { p -> List(p.length()) { p.getString(it) } } + c.getString("file")
            // With an id nothing else is asked.
            val n = if (mayBeTitle(path)) named(path, list.getInt("year"))?.let { if (it.id == null) it else it.copy(title = "", year = null) } else null
            val here = n?.let { listOf(if (it.type == MediaType.MOVIE) "film" else "episode", it.season, it.episode, it.id, it.title.ifEmpty { null }, it.year).map { v -> v?.toString() } }
            val there = c.optJSONObject("expect")?.let(::said)
            if (here == there) null else "${path.joinToString("/")}: $here, not $there"
        }
        assertEquals("", wrong.joinToString("\n"))
        assertTrue(cases.size > 100)
    }

    @Test fun `films by their own name`() = all(
        "Movies/Dune (2021).mkv" to film("Dune", 2021),
        "Movies/Dune 2021.mkv" to film("Dune", 2021),
        "Movies/Dune.2021.2160p.HDR.TrueHD.mkv" to film("Dune", 2021),
        "Movies/The_Lord_of_the_Rings_2001_1080p.mp4" to film("The Lord of the Rings", 2001),
        "Movies/Amélie (2001) [1080p].mkv" to film("Amélie", 2001),
        "Movies/El laberinto del fauno (2006) BluRay x264-GRUPO.avi" to film("El laberinto del fauno", 2006),
        "Movies/Mission - Impossible (1996).mkv" to film("Mission - Impossible", 1996),
        // Next year at the latest.
        "Movies/Soon (2027).mkv" to film("Soon", 2027),
        "Movies/Later (2028).mkv" to film("Later (2028)", null),
        "Movies/Old.1899.mkv" to film("Old 1899", null),
    )

    @Test fun `a title may be a year or hold one`() = all(
        "2012 (2009).mkv" to film("2012", 2009),
        "1917.2019.1080p.mkv" to film("1917", 2019),
        "2001 A Space Odyssey (1968).mkv" to film("2001 A Space Odyssey", 1968),
        "Blade.Runner.2049.2017.2160p.WEB-DL.mkv" to film("Blade Runner 2049", 2017),
        "Wonder.Woman.1984.2020.HDR.mkv" to film("Wonder Woman 1984", 2020),
        "360 (2011).mkv" to film("360", 2011),
        // One alone may be either: it is the title, and there is no year.
        "1917.mkv" to film("1917", null),
        "2012.1080p.BluRay.mkv" to film("2012", null),
    )

    @Test fun `of several years the one in brackets, else the last`() = all(
        "Blade Runner (1982) Final Cut 2007.mkv" to film("Blade Runner", 1982),
        "Wonder Woman 1984 (2020) 2160p.mkv" to film("Wonder Woman 1984", 2020),
        "Heat 1995 2019.mkv" to film("Heat 1995", 2019),
        "Heat.1995.1080p.Remaster.2019.mkv" to film("Heat 1995 1080p Remaster", 2019),
        "Dune [2021].mkv" to film("Dune", 2021),
        "Dune [2021] 2049.mkv" to film("Dune", 2021),
        "Heat [1995] Remaster 2019.mkv" to film("Heat", 1995),
    )

    @Test fun `a title ends at its year, and without one at what isn't title`() = all(
        "Unfriended Dark Web (2018).mkv" to film("Unfriended Dark Web", 2018),
        "Charlotte's Web 2006 1080p.mkv" to film("Charlotte's Web", 2006),
        "Heat 1080p (1995).mkv" to film("Heat 1080p", 1995),
        "Dune.1080p.WEB-DL.mkv" to film("Dune", null),
        "Dune - BluRay x264.mkv" to film("Dune", null),
        "Heat.REMUX.mkv" to film("Heat", null),
        "Heat [hevc].mkv" to film("Heat", null),
        // As the rule says, though this is its name.
        "Charlotte's Web.mkv" to film("Charlotte's", null),
        // Only whole words.
        "Webster 1983.mkv" to film("Webster", 1983),
        "The Hdden 1987.mkv" to film("The Hdden", 1987),
    )

    @Test fun `a film without a year has its folder's`() = all(
        "Movies/Big Buck Test (2008)/bbt-1080p.mkv" to film("Big Buck Test", 2008),
        "Movies/Heat.1995.1080p/heat.mkv" to film("Heat", 1995),
        // The folder right above, no other, and its own name when neither has a year.
        "Movies/Heat (1995)/Disc 1/heat.mkv" to film("heat", null),
        "Movies/Dune.mkv" to film("Dune", null),
        "Movies/Dune/part one.mkv" to film("part one", null),
        "Holidays/IMG_0042.mov" to film("IMG 0042", null),
    )

    @Test fun `episodes with their series before`() = all(
        "Series/Test Show/Season 01/Test Show - S01E02.mkv" to episode("Test Show", 1, 2),
        "The.Office.S02E03.720p.WEB.mkv" to episode("The Office", 2, 3),
        "the office s2e3.mkv" to episode("the office", 2, 3),
        "Lost 1x02 Pilot.avi" to episode("Lost", 1, 2),
        "Lost_1X02.avi" to episode("Lost", 1, 2),
        "Lost [1x102].avi" to episode("Lost", 1, 102),
        "One.Piece.S01E1071.mkv" to episode("One Piece", 1, 1071),
        "Doctor Who (2005) S00E01.mkv" to episode("Doctor Who", 0, 1),
        "Friends S01E01E02.mkv" to episode("Friends", 1, 1),
        "Friends S01E03 S01E04.mkv" to episode("Friends", 1, 3),
        "Battlestar Galactica (2004) S01E02.mkv" to episode("Battlestar Galactica", 1, 2),
        "1923 S01E01.mkv" to episode("1923", 1, 1),
    )

    @Test fun `episodes with their series in a folder above`() = all(
        "Series/Test Show/Season 01/S01E10.mkv" to episode("Test Show", 1, 10),
        "Series/Test Show/Temporada 2/2x05 - Name.mkv" to episode("Test Show", 2, 5),
        "Series/Test.Show.1080p/S03/s03e01.mkv" to episode("Test Show", 3, 1),
        "Series/Test Show/Specials/S00E01.mkv" to episode("Test Show", 0, 1),
        "Test Show (2019)/season_4/4x01.mkv" to episode("Test Show", 4, 1),
        "Season 1/S01E01.mkv" to null,
        "S01E01.mkv" to null,
    )

    @Test fun `a size isn't an episode`() = all(
        "Clip 1920x1080.mkv" to film("Clip 1920x1080", null),
        "Old film 720x480 (1950).mkv" to film("Old film 720x480", 1950),
        "Fast 2x4 (2003).mkv" to film("Fast 2x4", 2003),
    )

    @Test fun `an id wins`() = all(
        "Movies/Dune {tmdb-438631}.mkv" to film("Dune", null, 438631),
        "Movies/{tmdb-438631}.mkv" to film("", null, 438631),
        "Movies/Dune (2021) {TMDB-438631}/film.mkv" to film("Dune", 2021, 438631),
        "Movies/Dune (2021) [tmdbid-438631]/Dune 1080p.mkv" to film("Dune", 2021, 438631),
        "Series/Whatever {tmdb-1396}/Season 1/x S01E02.mkv" to episode("x", 1, 2, 1396),
        "Series/[tmdbid-1396]/S01E02.mkv" to episode("", 1, 2, 1396),
        // The nearest one.
        "All {tmdb-1}/Dune {tmdb-2}/a {tmdb-3}.mkv" to film("a", null, 3),
        // Others' ids say nothing, and aren't title.
        "Movies/Dune {imdb-tt1160419} (2021).mkv" to film("Dune", 2021),
        "Series/Dark {tvdb-334824}/S01E01.mkv" to episode("Dark", 1, 1),
        "Movies/Dune [tvdb-12] [Group-x] (2021).mkv" to film("Dune", 2021),
        "Series/Test Show/S2021E105.mkv" to episode("Test Show", 2021, 105),
        "Movies/Dune {tmdb-0} (2021).mkv" to film("Dune", 2021),
        // The series' id isn't a film's.
        "Series/Dark {tmdb-70523}/Season 1/Making of.mkv" to null,
    )

    @Test fun `a folder's id is a series' when an episode is under it`() {
        val files = listOf("Dark {tmdb-1}/S01E01.mkv", "Dark {tmdb-1}/Making of (2017).mkv", "Dune {tmdb-2}/a.mkv", "Fargo {tmdb-3}/In/1x01.mkv", "Fargo {tmdb-3}/Other/b (2014) {tmdb-4}.mkv").map { it.split('/') }
        val series = seriesFolders(files)
        assertEquals(setOf(listOf("Dark {tmdb-1}"), listOf("Fargo {tmdb-3}")), series)
        assertEquals(listOf(1L, null, 2L, 3L, null), files.map { named(it, 2026, series)?.id })
        assertEquals(listOf(true, false, true, true, false), files.map { named(it, 2026, series) != null })
    }

    @Test fun `samples, extras and sounds are never a title`() {
        fun may(path: String) = mayBeTitle(path.split('/'))
        for (path in listOf("Dune (2021).mkv", "Dune (2021)/Resampled.mkv", "Season 1/S01E01.TS", "Extra/Dune (2021).mkv")) assertTrue(path, may(path))
        for (path in listOf(
            "dune.2021.sample.mkv", "Sample.mkv", "Dune (2021)/dune-sample.mkv", "Dune (2021)/Extras/Interview (2021).mkv", "Dune/FEATURETTES/a.mkv",
            "Dune/Behind.The.Scenes/a.mkv", "Dune/Trailers/Deep/a (2021).mkv", "Music/Song 2010.mp3", "Dune (2021).srt",
        )) assertFalse(path, may(path))
    }

    @Test fun `a title is the same whatever its case, accents and punctuation`() {
        for (same in listOf("Amélie" to "AMELIE", "Spider-Man: No Way Home" to "spider man no way home", "WALL·E" to "Wall-E", "¿Qué?" to "que")) assertEquals(folded(same.first), folded(same.second))
        assertFalse(folded("Alien") == folded("Aliens"))
    }

    private fun facts(name: String) = namedFacts(name).let { "${it.quality} ${if (it.hdr) "HDR " else ""}${if (it.remux) "Remux " else ""}${it.audio.joinToString("+")}${if (it.atmos) " (Atmos)" else ""}".trim() }

    /** F141 */
    @Test fun `what the name says of the file`() {
        for ((name, said) in listOf(
            "Dune.2021.2160p.HDR.TrueHD.mkv" to "UHD HDR TrueHD",
            "Dune.2021.4K.DV.HDR10+.TrueHD.7.1.Atmos.REMUX.mkv" to "UHD HDR Remux TrueHD Atmos (Atmos)",
            "Dune 1080p WEB-DL DDP5.1 Atmos.mkv" to "FHD DD+ Atmos (Atmos)",
            "Dune.720p.DTS-HD.MA.5.1.x264.mkv" to "HD DTS-HD MA",
            "Dune DTS x265 AC3.mkv" to "UNKNOWN DTS+DD",
            "Dune DTS-X Dolby Vision.mkv" to "UNKNOWN HDR DTS:X",
            "Dune DTS-HD HRA dd+ AAC2.0.mkv" to "UNKNOWN DTS-HD HRA+DD++AAC",
            "Dune (2021).mkv" to "UNKNOWN",
            "Hdr Advance DVD.mkv" to "UNKNOWN HDR",
        )) assertEquals(name, said, facts(name))
        assertEquals(Quality.SD, namedFacts("a 576p.mkv").quality)
        assertNull(namedFacts("x.mkv").audio.firstOrNull())
    }
}
