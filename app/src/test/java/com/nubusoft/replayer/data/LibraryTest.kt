// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.player.PlayRequest
import com.nubusoft.replayer.player.startSpeed
import com.nubusoft.replayer.network.FileTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class LibraryTest {
    private var stored: String? = null
    private fun lib(json: String? = stored) = Library(json) { stored = it }

    private fun card(tmdb: Long, type: MediaType = MediaType.MOVIE) =
        TitleCard(0, tmdb, type, "T$tmdb", 2020, "/p.jpg", null, 7.5, Quality.UHD, true)

    @Test
    fun resumeThenWatched() {
        val l = lib()
        l.notePlaying(movieKey(card(1)), Playing(card(1), "nebula://a"))
        l.savePosition(movieKey(card(1)), 10_000, 100_000)
        assertNull("too early to resume", l.resumePoint(movieKey(card(1))))
        l.savePosition(movieKey(card(1)), 40_000, 100_000)
        assertEquals(0.4f, l.resumePoint(movieKey(card(1)))!!.fraction)
        assertEquals("nebula://a", l.watching().single().playing.uri)
        l.savePosition(movieKey(card(1)), 95_000, 100_000)
        assertTrue(l.isWatched(movieKey(card(1))))
        assertTrue(l.watching().isEmpty())
    }

    /** B681: where it ended is its length. */
    @Test
    fun aFileWithoutALengthIsWatchedWhenItEnds() {
        val l = lib()
        val key = movieKey(card(1))
        l.notePlaying(key, Playing(card(1), "nebula://a"))
        assertFalse(l.savePosition(key, 5_000_000, 0))
        assertFalse("still playing", l.isWatched(key))
        assertTrue(l.savePosition(key, 5_400_000, 0, ended = true))
        assertTrue(l.isWatched(key))
        assertNull(l.resumePoint(key))
        assertTrue(l.watching().isEmpty())
    }

    @Test
    fun aSeriesShowsOnlyItsLatestEpisode() {
        val l = lib()
        val show = card(7, MediaType.SERIES)
        for (ep in 1..2) {
            l.notePlaying(episodeKey(card(7, MediaType.SERIES), 1, ep), Playing(show, "nebula://e$ep", 1, ep))
            l.savePosition(episodeKey(card(7, MediaType.SERIES), 1, ep), 60_000, 0)
            Thread.sleep(2)
        }
        assertEquals(2, l.watching().single().playing.episode)
        l.setWatched(episodeKey(card(7, MediaType.SERIES), 1, 1), true)
        assertEquals(setOf(1 to 1), l.watchedEpisodes(card(7, MediaType.SERIES)))
    }

    @Test
    fun everythingSurvivesARestart() {
        val l = lib()
        l.notePlaying(episodeKey(card(7, MediaType.SERIES), 2, 3), Playing(card(7, MediaType.SERIES), "nebula://x", 2, 3))
        l.savePosition(episodeKey(card(7, MediaType.SERIES), 2, 3), 60_000, 600_000)
        l.setInMyList(card(1), true)
        l.saveTracks("nebula://x", audio = "2")
        l.saveTracks("nebula://x", subtitle = "off")
        l.saveTracks("nebula://x", subtitleDelayMs = -300)

        val again = lib()
        val w = again.watching().single()
        assertEquals(Playing(card(7, MediaType.SERIES), "nebula://x", 2, 3), w.playing)
        assertEquals(ResumePoint(60_000, 600_000), w.point)
        assertEquals(listOf(card(1)), again.myList())
        assertTrue(again.inMyList(card(1)))
        assertFalse(again.inMyList(card(1, MediaType.SERIES)))
        assertEquals(TrackPick("2", "off", -300), again.tracksFor("nebula://x"))
    }

    /** F65: the ids of earlier versions were the file's own, kept as texts. */
    @Test
    fun oldTrackIdsAreKnownUntilTheyAreConverted() {
        fun old(ids: String) = """{"tracks": {"a": {$ids, "updated": "2026-12-01T10:00:00Z"}}}"""
        lib(old(""""audio": "2", "subtitle": "off", "subtitleDelayMs": 50"""))
        val l = lib(old(""""audio": "2", "subtitle": "off", "subtitleDelayMs": 50"""))
        assertEquals(TrackPick("2", "off", 50, old = true), l.tracksFor("a"))
        // A delay changes nothing of that, in a restart either.
        l.saveTracks("a", subtitleDelayMs = 100)
        assertEquals(TrackPick("2", "off", 100, old = true), lib().tracksFor("a"))
        l.convertTracks("a", TrackPick("1", "off", 100))
        assertEquals(TrackPick("1", "off", 100), lib().tracksFor("a"))
        // Picked by hand first: the other one isn't taken for a new id.
        lib(old(""""audio": "2", "subtitle": "3"""")).saveTracks("a", audio = "1")
        assertEquals(TrackPick("1", null), lib().tracksFor("a"))
        for (same in listOf("off", "beside0")) assertEquals(TrackPick(null, same), lib(old(""""subtitle": "$same"""")).tracksFor("a"))
        // Nothing left of it.
        lib(old(""""audio": "2"""")).convertTracks("a", TrackPick(null, null))
        assertNull(lib().tracksFor("a"))
    }

    @Test
    fun aFinishedEpisodeLeavesTheNextOneInContinueWatching() {
        val l = lib()
        val show = card(7, MediaType.SERIES)
        l.notePlaying(episodeKey(card(7, MediaType.SERIES), 1, 1), Playing(show, "nebula://e1", 1, 1))
        l.savePosition(episodeKey(card(7, MediaType.SERIES), 1, 1), 95_000, 100_000)
        l.upNext(episodeKey(card(7, MediaType.SERIES), 1, 2), Playing(show, "nebula://e2", 1, 2))
        assertEquals(2, l.watching().single().playing.episode)
        assertNull("starts from the beginning", l.resumePoint(episodeKey(card(7, MediaType.SERIES), 1, 2)))
        assertEquals(2, lib().watching().single().playing.episode)
        // A real resume point is never replaced.
        l.savePosition(episodeKey(card(7, MediaType.SERIES), 1, 2), 60_000, 100_000)
        l.upNext(episodeKey(card(7, MediaType.SERIES), 1, 2), Playing(show, "nebula://e2", 1, 2))
        assertEquals(60_000L, l.resumePoint(episodeKey(card(7, MediaType.SERIES), 1, 2))!!.positionMs)
    }

    @Test
    fun aWholeSeriesIsMarkedWatchedAndBack() {
        val l = lib()
        val show = card(7, MediaType.SERIES)
        val all = listOf(1 to 1, 1 to 2, 2 to 1)
        l.notePlaying(episodeKey(card(7, MediaType.SERIES), 1, 2), Playing(show, "nebula://e2", 1, 2))
        l.savePosition(episodeKey(card(7, MediaType.SERIES), 1, 2), 60_000, 100_000)
        assertFalse(l.isSeriesWatched(card(7, MediaType.SERIES), all))
        l.setSeriesWatched(card(7, MediaType.SERIES), all, true)
        assertTrue(l.isSeriesWatched(card(7, MediaType.SERIES), all))
        assertTrue("out of Continue watching", l.watching().isEmpty())
        l.setSeriesWatched(card(7, MediaType.SERIES), all, false)
        assertTrue(l.watchedEpisodes(card(7, MediaType.SERIES)).isEmpty())
        assertFalse(l.isSeriesWatched(card(7, MediaType.SERIES), emptyList()))
    }

    @Test
    fun badDataStartsEmpty() {
        assertTrue(lib("not json").myList().isEmpty())
        assertTrue(lib("""{"myList":[{"card":{"tmdbId":-1}}],"resume":{"m:1":{"updated":"x"}}}""").watching().isEmpty())
    }

    @Test
    fun removedFromContinueWatchingKeepsWatchedMarks() {
        val l = lib()
        val show = card(7, MediaType.SERIES)
        l.setWatched(episodeKey(card(7, MediaType.SERIES), 1, 1), true)
        for (ep in 2..3) {
            l.notePlaying(episodeKey(card(7, MediaType.SERIES), 1, ep), Playing(show, "nebula://e$ep", 1, ep))
            l.savePosition(episodeKey(card(7, MediaType.SERIES), 1, ep), 60_000, 600_000)
        }
        l.notePlaying(movieKey(card(7)), Playing(card(7), "nebula://film"))
        l.savePosition(movieKey(card(7)), 60_000, 600_000)
        l.removeFromWatching(show)
        assertEquals("the film with the same id stays", "nebula://film", lib().watching().single().playing.uri)
        assertTrue(l.isWatched(episodeKey(card(7, MediaType.SERIES), 1, 1)))
        l.removeFromWatching(card(7))
        assertTrue(lib().watching().isEmpty())
    }

    @Test
    fun aSeriesRemembersItsTracks() {
        val l = lib()
        l.saveSeriesTracks(card(7, MediaType.SERIES)) { it.copy(audio = TrackTraits("ja", null)) }
        l.saveSeriesTracks(card(7, MediaType.SERIES)) { it.copy(subtitle = TrackTraits("es", "Completos")) }
        assertEquals(SeriesTracks(TrackTraits("ja", null), TrackTraits("es", "Completos")), lib().seriesTracksFor(card(7, MediaType.SERIES)))
        l.saveSeriesTracks(card(7, MediaType.SERIES)) { it.copy(subtitle = null, subtitleOff = true) }
        assertEquals(SeriesTracks(TrackTraits("ja", null), null, true), lib().seriesTracksFor(card(7, MediaType.SERIES)))
        assertNull(l.seriesTracksFor(card(8, MediaType.SERIES)))
    }

    /** B651 */
    @Test
    fun aSeriesRemembersItsSpeedAndAFilmDoesNot() {
        val show = card(7, MediaType.SERIES)
        fun start(card: TitleCard, season: Int?) = startSpeed(lib(), PlayRequest(card, "nebula://a", season, season))
        assertEquals(1f, start(show, 1))
        lib().saveSeriesTracks(show) { it.copy(audio = TrackTraits("ja", null)) }
        lib().saveSeriesTracks(show) { it.copy(speed = 1.5f) }
        assertEquals("in any episode", 1.5f, start(show, 2))
        assertEquals("with the tracks picked", SeriesTracks(TrackTraits("ja", null), speed = 1.5f), lib().seriesTracksFor(show))
        assertEquals("another series", 1f, start(card(8, MediaType.SERIES), 1))
        assertEquals("a film", 1f, start(card(7), null))
        for (wrong in listOf("0", "-1", "99", "\"x\"")) assertEquals(wrong, 1f, startSpeed(lib(stored!!.replace("1.5", wrong)), PlayRequest(show, "nebula://a", 1, 1)))
        lib().saveSeriesTracks(show) { it.copy(speed = 1f) }
        assertEquals("1 again by hand", 1f, start(show, 1))
    }

    @Test
    fun softwareAudioIsPerTitle() {
        val film = card(7); val series = card(7, MediaType.SERIES)
        lib().saveSoftwareAudio(film, "nebula://a", true)
        assertEquals(true, lib().softwareAudioFor(film, "nebula://b"))
        assertNull("same TMDB number, another title", lib().softwareAudioFor(series, "nebula://a"))
        lib().saveSoftwareAudio(film, "nebula://a", null)
        assertNull(lib().softwareAudioFor(film, "nebula://b"))
    }

    /** F61, F133 */
    @Test fun `a file with no title keeps who decodes its sound by its address`() {
        var saved: String? = null
        val library = Library(null) { saved = it }
        // Of the same name, in two servers.
        val loose = TitleCard(0, 0, MediaType.MOVIE, "Holiday", null, null, null, null, Quality.UNKNOWN, false)
        library.saveSoftwareAudio(loose, "net:a/Holiday.mkv", true)
        val after = Library(saved) {}
        assertEquals(true, after.softwareAudioFor(loose, "net:a/Holiday.mkv"))
        assertNull(after.softwareAudioFor(loose, "net:b/Holiday.mkv"))
        after.savePosition("net:a/Holiday.mkv", 60_000, 6_000_000)
        after.adopt { FileTitle(card(7), null, null) }
        assertNull("not carried over to its title", after.softwareAudioFor(card(7), "net:a/Holiday.mkv"))
        after.forgetServer("a")
        assertNull("goes with its server", after.softwareAudioFor(loose, "net:a/Holiday.mkv"))
    }

    @Test
    fun tracksMatchAcrossEpisodes() {
        val forced = TrackTraits("es", "Forzados", true)
        val full = TrackTraits("es", "Completos")
        val sdh = TrackTraits("es", "SDH")
        val tracks = listOf(forced, full, sdh, TrackTraits("en", "Full"), TrackTraits(null, "Fansub"))
        assertEquals("label first", 2, matchTrack(sdh, tracks))
        assertEquals("else the language", 1, matchTrack(TrackTraits("es", "Otro"), tracks))
        assertEquals("forced stays forced", 0, matchTrack(TrackTraits("es", null, true), tracks))
        assertNull("never full for forced", matchTrack(TrackTraits("en", null, true), tracks))
        assertNull("no such language", matchTrack(TrackTraits("fr", "Full"), tracks))
        assertEquals("no language: by label", 4, matchTrack(TrackTraits(null, "Fansub"), tracks))
        assertNull(matchTrack(TrackTraits(null, "Other"), tracks))
    }

    /** B636 */
    @Test
    fun aLanguageIsTheSameHoweverItIsWritten() {
        for (tag in listOf("spa", "es", "es-ES")) for (other in listOf("spa", "es", "es-ES")) assertEquals("$tag $other", 1, matchTrack(TrackTraits(tag, null), listOf(TrackTraits("en", null), TrackTraits(other, null))))
        assertNull("a variant is another", matchTrack(TrackTraits("spa", null), listOf(TrackTraits("es-419", null))))
        val talked = TrackTraits("eng", "Director's commentary")
        val marked = TrackTraits("eng", null, markedCommentary = true)
        assertNull("never a commentary", matchTrack(TrackTraits("en", null), listOf(talked, marked)))
        assertEquals(2, matchTrack(TrackTraits("en", null), listOf(talked, marked, TrackTraits("en", "Stereo"))))
        assertEquals("unless one was picked", 1, matchTrack(marked, listOf(TrackTraits("en", null), talked)))
        var stored = ""
        val series = card(77)
        Library(null) { stored = it }.saveSeriesTracks(series) { it.copy(audio = marked) }
        assertEquals("a pick is remembered as one", marked, Library(stored) {}.seriesTracksFor(series)?.audio)
    }

    @Test
    fun titlesWithoutATmdbIdAreToldApartByNameAndYear() {
        fun unknown(title: String, year: Int?, type: MediaType = MediaType.MOVIE) = card(0, type).copy(title = title, year = year)
        val a = unknown("Ruta: 100%", 1999)
        val b = unknown("Otra", 1999)
        assertEquals("m:~1999~Ruta%3A 100%25", movieKey(a))
        assertEquals("m:~0~Otra", movieKey(unknown(" Otra ", null)))
        assertEquals("s:~2001~A%2FB:1:2", episodeKey(unknown("A/B", 2001, MediaType.SERIES), 1, 2))
        val l = lib()
        l.setInMyList(a, true)
        l.setWatched(movieKey(a), true)
        val show = unknown("Serie: una", 2001, MediaType.SERIES)
        l.setWatched(episodeKey(show, 1, 2), true)
        l.saveSeriesTracks(show) { it.copy(audio = TrackTraits("ja", null)) }
        val again = lib()
        assertTrue(again.inMyList(a))
        assertFalse(again.inMyList(b))
        assertFalse("another year", again.inMyList(a.copy(year = 2000)))
        assertFalse(again.isWatched(movieKey(b)))
        assertEquals(setOf(1 to 2), again.watchedEpisodes(show))
        assertEquals("ja", again.seriesTracksFor(show)?.audio?.language)
        assertEquals("Ruta: 100%", again.myList().single().title)
    }

    /** F62 */
    @Test
    fun theNextEpisodeAlsoTakesTheOldestOnesPlace() {
        val now = Instant.now()
        val full = (1..500).joinToString(prefix = """{"resume": {""", postfix = "}}") { """"m:$it": {"position": 60000, "duration": 600000, "updated": "${now.minusSeconds(1000L - it)}"}""" }
        val l = lib(full)
        val show = card(7, MediaType.SERIES)
        l.upNext(episodeKey(show, 1, 2), Playing(show, "nebula://e2", 1, 2))
        assertNull(l.resumePoint("m:1"))
        assertEquals(60_000L, l.resumePoint("m:2")!!.positionMs)
        assertEquals(2, l.watching().single().playing.episode)
    }

    /** F63 */
    @Test
    fun aRatingOutOfRangeIsNoRating() {
        fun rating(r: String) = lib("""{"myList": [{"added": "${Instant.now()}", "card": {"tmdbId": 1, "type": "movie", "title": "A", "rating": $r}}]}""").myList().single().rating
        assertEquals(listOf(0.0, 7.5, 10.0), listOf("0", "7.5", "10").map(::rating))
        for (bad in listOf("-1", "10.1", "null", "\"x\"")) assertNull(bad, rating(bad))
    }

    private fun release(name: String) = TitleCard(0, 0, MediaType.MOVIE, name, null, null, null, null, Quality.UHD, false)

    /** F61 */
    @Test
    fun aReleaseOfNoTitleGoesByItsUri() {
        val pack = release("A pack")
        val requests = listOf("origin:1", "origin:2").map { com.nubusoft.replayer.player.PlayRequest(pack, it) }
        assertEquals(listOf("origin:1", "origin:2"), requests.map { it.key })
        val l = lib()
        for (r in requests) {
            l.notePlaying(r.key, Playing(pack, r.uri))
            l.savePosition(r.key, 60_000, 600_000)
        }
        assertEquals("both, though the name is the same", 2, l.watching().size)
        l.removeFromWatching(pack, "origin:1")
        assertEquals("origin:2", lib().watching().single().key)
        assertEquals("a title without a TMDB id isn't one", "m:~0~A pack", com.nubusoft.replayer.player.PlayRequest(pack, "nebula://1").key)
    }

    /** F61: each file of a release has its place, and the release is one in Continue watching. */
    @Test
    fun theFilesOfAReleaseAreOneInContinueWatching() {
        val pack = release("A pack")
        val show = card(7, MediaType.SERIES)
        val l = lib()
        fun leave(card: TitleCard, uri: String, season: Int?) {
            val r = com.nubusoft.replayer.player.PlayRequest(card, uri, season)
            assertEquals(uri, r.key)
            l.notePlaying(r.key, Playing(card, uri, season))
            l.savePosition(r.key, 60_000, 600_000)
        }
        for (part in listOf("aa", "bb")) { leave(pack, "origin:1#$part", null); leave(show, "origin:2#$part", 1) }
        // Its videos share the audio and the subtitles.
        l.saveTracks("origin:1#aa", audio = "2")
        l.saveSoftwareAudio(pack, "origin:1#aa", true)
        for (uri in listOf("origin:1", "origin:1#bb")) assertEquals("2" to true, l.tracksFor(uri)!!.audio to l.softwareAudioFor(pack, uri))
        l.saveTracks("net:a/x#1.mkv", audio = "3")
        assertNull("a # in a server's file is its name's", l.tracksFor("net:a/x"))
        assertEquals(2, l.watching().size)
        l.removeFromWatching(pack, "origin:1#bb")
        assertEquals(listOf("origin:2#bb"), l.watching().map { it.key })
        l.removeFromWatching(show)
        assertTrue(lib().watching().isEmpty())
    }

    /** F61: what older versions left keeps its place. */
    @Test
    fun aReleaseKeptByItsNameMovesToItsUri() {
        val at = Instant.now().toString()
        fun place(uri: String, title: String, position: Int = 60_000) =
            """{"position": $position, "duration": 600000, "updated": "$at", "uri": "$uri", "card": {"tmdbId": 0, "type": "movie", "title": "$title"}}"""
        val old = """{"resume": {"m:~0~A pack": ${place("origin:1", "A pack")}, "m:~0~Twins": ${place("nebula://1", "Twins")}},
            "watched": {"m:~0~A pack": "$at", "m:~0~Other": "$at"}, "tracks": {"origin:1": {"audio": "2", "updated": "$at"}}}"""
        val l = lib(old)
        assertEquals(60_000L, l.resumePoint("origin:1")!!.positionMs)
        assertNull(l.resumePoint("m:~0~A pack"))
        assertEquals("another title's place stays", 60_000L, l.resumePoint("m:~0~Twins")!!.positionMs)
        assertEquals(listOf(true, false, true), listOf("origin:1", "m:~0~A pack", "m:~0~Other").map(l::isWatched))
        assertEquals("2", l.tracksFor("origin:1")!!.audio)
        assertEquals(setOf("origin:1", "m:~0~Twins"), lib(l.encode()).watching().map { it.key }.toSet())
        // One already under its uri wins.
        val both = lib("""{"resume": {"m:~0~A pack": ${place("origin:1", "A pack")}, "origin:1": ${place("origin:1", "A pack", 90_000)}}}""")
        assertEquals(90_000L, both.resumePoint("origin:1")!!.positionMs)
    }

    /** F133, B909, B910 */
    @Test fun `a file of a server goes by its address, and goes with its server`() {
        var saved = ""
        val library = Library(null) { saved = it }
        val card = TitleCard(0, 0, MediaType.MOVIE, "Holiday", null, null, null, null, Quality.UNKNOWN, false)
        for (uri in listOf("net:a/Films/Holiday.mkv", "net:b/Holiday.mkv")) {
            assertTrue(isLoose(card, uri))
            library.notePlaying(uri, Playing(card, uri))
            library.savePosition(uri, 60_000, 600_000)
            library.saveTracks(uri, subtitle = "beside0")
        }
        library.setWatched("net:a/Seen.mkv", true)
        // Of the same name, and each with its card.
        assertEquals(2, library.watching().size)
        library.forgetServer("a")
        val after = Library(saved) {}
        assertEquals(listOf("net:b/Holiday.mkv"), after.watching().map { it.key })
        assertFalse(after.isWatched("net:a/Seen.mkv"))
        assertNull(after.tracksFor("net:a/Films/Holiday.mkv"))
        assertEquals("beside0", after.tracksFor("net:b/Holiday.mkv")?.subtitle)
    }

    /** F120 */
    @Test fun `a file that was replaced is forgotten where it was left`() {
        var saved: String? = null
        val library = Library(null) { saved = it }
        val card = TitleCard(0, 5, MediaType.SERIES, "S", 2000, null, null, null, Quality.FHD, false)
        val loose = TitleCard(0, 0, MediaType.MOVIE, "x", null, null, null, null, Quality.UNKNOWN, false)
        fun left(key: String, p: Playing) { library.notePlaying(key, p); library.savePosition(key, 60_000, 6_000_000) }
        left("net:a/x.mkv", Playing(loose, "net:a/x.mkv"))
        left(episodeKey(card, 1, 1), Playing(card, "net:a/1.mkv", 1, 1))
        left(episodeKey(card, 1, 2), Playing(card, "nebula://2", 1, 2))
        library.setWatched("net:a/x.mkv.old", true)
        library.upNext(episodeKey(card, 1, 3), Playing(card, "net:a/3.mkv", 1, 3))
        for (uri in listOf("net:a/x.mkv", "net:a/1.mkv", "net:a/3.mkv")) library.forgetPoint(uri)
        val after = Library(saved) {}
        assertEquals(listOf(null, null, 60_000L), listOf("net:a/x.mkv", episodeKey(card, 1, 1), episodeKey(card, 1, 2)).map { after.resumePoint(it)?.positionMs })
        assertTrue("the next episode stays", after.watching().any { it.playing.uri == "net:a/3.mkv" })
        assertTrue(after.isWatched("net:a/x.mkv.old"))
    }

    /** B910, B917 */
    @Test fun `a file that turns out to be of a title goes under it`() {
        var saved: String? = null
        val library = Library(null) { saved = it }
        fun loose(name: String) = TitleCard(0, 0, MediaType.MOVIE, name, null, null, null, null, Quality.UNKNOWN, false)
        fun title(id: Long, type: MediaType) = TitleCard(0, id, type, "T$id", 2000, "/p.jpg", null, null, Quality.FHD, false)
        for (n in 1..3) { library.notePlaying("net:a/$n.mkv", Playing(loose("$n"), "net:a/$n.mkv")); library.savePosition("net:a/$n.mkv", n * 60_000L, 6_000_000) }
        library.setWatched("net:a/4.mkv", true)
        // Already seen further on from another file, and later.
        library.notePlaying("m:3", Playing(title(3, MediaType.MOVIE), "nebula://x"))
        library.savePosition("m:3", 999_000, 6_000_000)
        library.adopt { uri -> when (uri) {
            "net:a/1.mkv" -> FileTitle(title(1, MediaType.MOVIE), null, null)
            "net:a/2.mkv" -> FileTitle(title(2, MediaType.SERIES), 1, 5)
            "net:a/3.mkv" -> FileTitle(title(3, MediaType.MOVIE), null, null)
            "net:a/4.mkv" -> FileTitle(title(4, MediaType.MOVIE), null, null)
            else -> null
        } }
        val after = Library(saved) {}
        assertEquals(mapOf("m:1" to 60_000L, "s:2:1:5" to 120_000L, "m:3" to 999_000L), after.watching().associate { it.key to it.point.positionMs })
        assertEquals(listOf("T1", "/p.jpg", "net:a/1.mkv"), after.watching().first { it.key == "m:1" }.playing.let { listOf(it.card.title, it.card.posterPath, it.uri) })
        assertTrue(after.isWatched("m:4") && !after.isWatched("net:a/4.mkv"))
        // Its card goes with the server; another provider's of the same kind stays.
        after.forgetServer("a")
        assertEquals(listOf("m:3"), after.watching().map { it.key })
    }
}
