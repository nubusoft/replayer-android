// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.trakt.FakeTrakt.Companion.offline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TraktPlaybackTest {
    private val clock = FakeTrakt.Clock(Instant.now().plusSeconds(1))
    private val d = Device(clock).ready()
    private val t = d.trakt
    private val hour = 3_600_000L
    private val key = "s:6:1:1"
    private val p = d.playback(key)

    private fun min(m: Int) = m * 60_000L
    private fun round() = d.again()

    @Test
    fun startPauseSeekAndStop() {
        p.playing(true, 0, hour)
        round()
        assertTrue("nothing before 1 % and 30 s", t.writes().isEmpty())
        p.saved(min(2), hour, false); round()
        p.playing(false, min(3), hour); round()
        p.playing(true, min(3), hour); round()
        p.saved(min(40), hour, false); round() // a seek
        p.playing(false, min(41), hour); round()
        p.saved(min(42), hour, false)
        p.close(); round()
        assertEquals(listOf("/scrobble/start", "/scrobble/pause", "/scrobble/start", "/scrobble/pause", "/scrobble/stop"), t.writes())
        assertEquals(70.0, t.playback.getValue(key).percent, 0.01)
        val body = t.calls.last().body!!
        assertEquals("by its own id and nothing else", setOf("progress", "episode"), body.keys().asSequence().toSet())
        assertEquals("""{"ids":{"trakt":60101}}""", body.getJSONObject("episode").toString())
        assertEquals("looked up once", 1, t.calls.count { it.path.startsWith("/search/") })
        assertEquals(1, t.calls.count { it.path.startsWith("/shows/") })
        assertTrue(t.plays.isEmpty())
    }

    @Test
    fun anEngineHandoverIsNotASecondScrobble() {
        p.playing(true, min(20), hour); round()
        p.saved(min(20), hour, false) // the first engine leaves
        p.playing(true, min(20), hour); round() // the second one is ready
        p.saved(min(56), hour, true); round()
        p.saved(min(57), hour, true); p.playing(false, min(57), hour); p.playing(true, min(57), hour)
        p.saved(min(59), hour, true); p.close(); round()
        assertEquals(listOf("/scrobble/start", "/scrobble/stop"), t.writes())
        assertEquals(1, t.plays.size)
    }

    @Test
    fun betweenTraktsLimitAndOursItIsStillUnwatchedOnBoth() {
        p.playing(true, min(50), hour)
        p.playing(false, min(51), hour); round()
        p.saved(min(51), hour, false)
        p.close(); round()
        assertEquals(79.0, t.playback.getValue(key).percent, 0.01)
        assertTrue(t.plays.isEmpty())
        // And coming back from Trakt it does not move the exact position.
        d.library.notePlaying(key, Playing(Device.card(6, MediaType.SERIES), "nebula://e", 1, 1))
        d.library.savePosition(key, min(51), hour)
        clock.forward(5)
        d.sync.run(true)
        assertEquals(min(51), d.library.resumePoint(key)!!.positionMs)
    }

    @Test
    fun finishedOfflineIsSentLaterWithItsOwnDate() {
        t.before = { offline() }
        val at = clock.now
        p.playing(true, min(50), hour); round()
        p.saved(min(55), hour, true); p.close(); round()
        d.restart()
        clock.forward(3 * 3600)
        t.before = { null }
        assertTrue(round())
        assertEquals(listOf("/sync/history"), t.writes().distinct().filter { "start" !in it && "stop" !in it })
        assertEquals(at.toEpochMilli(), t.plays.single().second.toEpochMilli())
    }

    @Test
    fun aLostAnswerToTheScrobbleIsOnePlay() {
        t.after = { c -> if (c.path == "/scrobble/stop") offline() }
        p.saved(min(55), hour, true); round()
        t.after = {}
        assertTrue("again at once: it is looked for first", round())
        assertEquals(1, t.plays.size)
        // And the same when the retry comes too late for a scrobble.
        val other = d.playback("m:8")
        t.after = { c -> if (c.path == "/scrobble/stop") offline() }
        other.saved(min(55), hour, true); round()
        t.after = {}
        clock.forward(3600)
        assertTrue(round())
        assertEquals(1, t.plays.count { it.first == "m:8" })
    }

    @Test
    fun theLastPositionSurvivesBeingKilled() {
        p.playing(true, min(20), hour); round()
        p.saved(min(30), hour, false); round()
        assertEquals("not while it plays", listOf("/scrobble/start"), t.writes())
        d.restart()
        clock.forward(120)
        assertTrue(round())
        assertEquals(50.0, t.playback.getValue(key).percent, 0.01)
    }

    @Test
    fun aPauseTooShortToSendIsNotSent() {
        p.playing(true, min(20), hour); round()
        p.playing(false, min(21), hour); p.playing(true, min(21), hour); round()
        assertEquals(listOf("/scrobble/start"), t.writes())
    }

    @Test
    fun theNextEpisodeStartsAfterTheFinishedOneIsCounted() {
        p.playing(true, min(20), hour); round()
        val next = d.playback("s:6:1:2")
        p.saved(min(60), hour, true); p.close()
        next.playing(true, min(2), hour); round()
        assertEquals(listOf("/scrobble/start", "/scrobble/stop", "/scrobble/start"), t.writes())
        assertEquals(key, t.plays.single().first)
    }

    @Test
    fun anEpisodeThatTraktLacksGoesToTheHistoryOnceWatched() {
        t.unknown += 6L
        p.playing(true, min(20), hour); round()
        p.saved(min(21), hour, false); round()
        assertTrue(t.writes().isEmpty())
        p.saved(min(55), hour, true); p.close(); assertTrue(round())
        assertEquals(listOf("/sync/history"), t.writes())
        assertEquals("asked once", 1, t.calls.count { it.path.startsWith("/search/") })
    }

    @Test
    fun aFilmGoesWithItsTitleAndYear() {
        d.playback("m:8").run { playing(true, min(20), hour); round() }
        val body = t.calls.last().body!!
        assertEquals(setOf("progress", "movie"), body.keys().asSequence().toSet())
        assertEquals(33.33, body.getDouble("progress"), 0.0)
        body.getJSONObject("movie").let { assertEquals(listOf("T", 2020, 8), listOf(it.getString("title"), it.getInt("year"), it.getJSONObject("ids").getInt("tmdb"))) }
    }
}
