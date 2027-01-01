// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.trakt.TraktApi.Companion.episodeKey
import com.nubusoft.replayer.trakt.TraktApi.Companion.movieKey
import com.nubusoft.replayer.trakt.FakeTrakt.Companion.offline
import com.nubusoft.replayer.trakt.FakeTrakt.Companion.reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The library stamps changes with the real clock, so these tests start "now" and only move forward. */
class TraktSyncTest {
    private val clock = FakeTrakt.Clock(Instant.now().plusSeconds(1))
    private val d = Device(clock)
    private val t = d.trakt

    private fun stop(key: String, id: Long, percent: Int, season: Int? = null, episode: Int? = null) {
        d.library.notePlaying(key, Playing(Device.card(id, if (season == null) MediaType.MOVIE else MediaType.SERIES), "nebula://$key", season, episode))
        d.library.savePosition(key, percent * 60_000L, 6_000_000)
    }

    /** B996 */
    @Test
    fun theLastWholeSyncIsKeptWithTheLink() {
        assertNull(d.queue.syncedAt)
        d.queue.choose(TraktSetup.MERGE)
        t.before = { offline() }
        assertFalse(d.sync.run(true))
        assertNull("one that was cut short is none", d.queue.syncedAt)
        t.before = { null }
        assertTrue(d.again(read = true))
        val first = clock.now
        assertEquals(first, d.queue.syncedAt)
        clock.now = first.plusSeconds(30)
        assertTrue(d.sync.run(false))
        assertEquals("only sending isn't a whole one", first, d.queue.syncedAt)
        d.restart()
        assertEquals(first, d.queue.syncedAt)
        assertTrue(d.sync.run(true))
        assertEquals("nothing new is a sync too", clock.now, d.queue.syncedAt)
        d.sync.stop()
        d.restart()
        assertNull(d.queue.syncedAt)
    }

    // --- First sync

    @Test
    fun mergingAddsBothWaysAndDeletesNothing() {
        d.library.setWatched(movieKey(1), true)
        d.library.setWatched(movieKey(2), true)
        d.library.setSeriesWatched(Device.card(5, MediaType.SERIES), listOf(1 to 1, 1 to 2), true)
        d.library.setInMyList(Device.card(10), true)
        stop(movieKey(3), 3, 40)
        t.play(movieKey(2)); t.play(movieKey(4))
        t.watchlist["series:11"] = clock.now
        t.pause(episodeKey(6, 1, 1), 50.0)
        d.ready()
        assertEquals("what Trakt had is not sent again", 1, t.plays.count { it.first == "m:2" })
        assertEquals(setOf("m:1", "m:2", "m:4", "s:5:1:1", "s:5:1:2"), t.plays.map { it.first }.toSet())
        assertEquals(setOf("movie:10", "series:11"), t.watchlist.keys)
        assertEquals(40.0, t.playback.getValue("m:3").percent, 0.01)
        assertTrue(d.library.isWatched("m:1") && d.library.isWatched("m:4"))
        assertTrue(d.library.inMyList(Device.card(10, MediaType.MOVIE)) && d.library.inMyList(Device.card(11, MediaType.SERIES)))
        assertEquals(3_000_000L, d.library.resumePoint(episodeKey(6, 1, 1))!!.positionMs)
        assertEquals("the exact position stays", 2_400_000L, d.library.resumePoint("m:3")!!.positionMs)
        // Everything settled: another round reads once and writes nothing.
        val writes = t.writes().size
        repeat(2) { assertTrue(d.sync.run(true)) }
        assertEquals(writes, t.writes().size)
    }

    @Test
    fun discardingReplacesTheDeviceOnlyOnceTraktWasReadInFull() {
        d.library.setWatched(movieKey(1), true)
        d.library.setInMyList(Device.card(10), true)
        d.library.setInMyList(Device.card(11), true)
        stop(movieKey(3), 3, 40)
        d.library.saveTracks("nebula://x", audio = "2")
        t.play(movieKey(4))
        t.watchlist["movie:11"] = clock.now
        d.queue.choose(TraktSetup.DISCARD)
        t.before = { c -> if (c.path.startsWith("/sync/playback")) reply(502) else null }
        assertFalse(d.sync.run(true))
        assertTrue("nothing deleted yet", d.library.isWatched("m:1") && d.library.inMyList(Device.card(10, MediaType.MOVIE)))
        // Watched after choosing: belongs to the new history.
        clock.now = Instant.now().plusSeconds(2)
        Thread.sleep(5)
        d.library.sync { watch("m:7", clock.now) }
        d.queue.add(Op(OpKind.WATCH, "m:7", clock.now))
        d.restart()
        t.before = { null }
        assertTrue(d.sync.run(true))
        assertFalse(d.library.isWatched("m:1"))
        assertEquals(listOf(11L), d.library.myList().map { it.tmdbId })
        assertNull(d.library.resumePoint("m:3"))
        assertTrue(d.library.isWatched("m:4") && d.library.isWatched("m:7"))
        assertEquals("2", d.library.tracksFor("nebula://x")!!.audio)
        assertEquals("the old history was not uploaded", setOf("m:4", "m:7"), t.plays.map { it.first }.toSet())
    }

    // --- Sending

    @Test
    fun offlineChangesAreSentOnceInOrderAfterARestart() {
        d.ready()
        t.before = { offline() }
        d.library.setWatched(movieKey(1), true)
        d.library.setWatched(movieKey(1), false)
        d.library.setWatched(movieKey(2), true)
        d.library.setInMyList(Device.card(3), true)
        d.library.setInMyList(Device.card(3), false)
        d.library.setInMyList(Device.card(4), true)
        assertFalse(d.sync.run(false))
        assertEquals(TraktProblem.NETWORK, d.sync.problem)
        d.restart()
        t.before = { null }
        t.calls.clear()
        assertTrue(d.sync.run(false))
        assertEquals(listOf("m:2"), t.plays.map { it.first })
        assertEquals(setOf("movie:4"), t.watchlist.keys)
        assertEquals(listOf("/sync/history/remove", "/sync/history", "/sync/watchlist/remove", "/sync/watchlist"), t.writes())
        assertTrue(d.queue.all().isEmpty())
        assertNull(d.sync.problem)
    }

    @Test
    fun markUnmarkMarkEndsWithOnePlay() {
        t.play(movieKey(1))
        d.ready()
        d.library.setWatched(movieKey(1), false)
        d.library.setWatched(movieKey(1), true)
        d.library.setWatched(movieKey(1), false)
        d.library.setWatched(movieKey(1), true)
        d.sync.run(false)
        assertEquals("the old play is removed first", listOf("/sync/history/remove", "/sync/history"), t.writes())
        assertEquals(1, t.plays.size)
    }

    @Test
    fun aWholeSeriesIsOneRequestAndSkipsEpisodesAlreadyWatched() {
        t.play(episodeKey(5, 1, 1))
        d.ready()
        d.library.setSeriesWatched(Device.card(5, MediaType.SERIES), (1..3).map { 1 to it }, true)
        d.sync.run(false)
        assertEquals(listOf("/sync/history"), t.writes())
        assertEquals(3, t.plays.size)
        d.library.setSeriesWatched(Device.card(5, MediaType.SERIES), (1..3).map { 1 to it }, false)
        d.sync.run(false)
        assertTrue(t.plays.isEmpty())
    }

    @Test
    fun aLostAnswerDoesNotAddThePlayTwice() {
        d.ready()
        d.library.setWatched(movieKey(1), true)
        d.library.setWatched(movieKey(2), true)
        t.after = { c -> if (c.path == "/sync/history") offline() }
        assertFalse(d.sync.run(false))
        t.after = {}
        d.restart()
        assertTrue(d.sync.run(false))
        assertEquals(listOf("m:1", "m:2"), t.plays.map { it.first }.sorted())
        assertTrue(d.queue.all().isEmpty())
    }

    @Test
    fun aRefusedItemDoesNotBlockTheRest() {
        d.ready()
        (1L..5L).forEach { d.library.setWatched(movieKey(it), true) }
        t.before = { c -> if (c.path == "/sync/history" && "\"tmdb\":3}" in c.body.toString()) reply(422) else null }
        assertTrue(d.sync.run(false))
        assertEquals(setOf("m:1", "m:2", "m:4", "m:5"), t.plays.map { it.first }.toSet())
        assertEquals(4, t.plays.size)
        assertTrue(d.queue.all().isEmpty())
    }

    @Test
    fun whatDoesntFitInTheWatchlistWaitsForAnotherDay() {
        t.watchlist["movie:90"] = clock.now
        t.room = 3
        d.ready()
        (1L..4L).forEach { d.library.setInMyList(Device.card(it), true); Thread.sleep(2) }
        d.library.setWatched(movieKey(2), true)
        assertTrue("the rest goes on", d.sync.run(false))
        assertEquals(TraktProblem.FULL, d.sync.problem)
        assertEquals("the last added go first, and nothing is taken away", setOf("movie:90", "movie:4", "movie:3"), t.watchlist.keys)
        assertEquals(listOf("m:2"), t.plays.map { it.first })
        val writes = t.writes().size
        t.room = 4
        d.restart()
        assertEquals("said after a restart too", TraktProblem.FULL, d.sync.problem)
        assertTrue(d.again(true))
        assertEquals("not tried all the time", writes, t.writes().size)
        assertTrue("they stay in My List here", (1L..4L).all { d.library.inMyList(Device.card(it)) })
        clock.forward(25 * 3600)
        assertTrue(d.again(true))
        assertEquals(setOf("movie:90", "movie:4", "movie:3", "movie:2"), t.watchlist.keys)
        assertEquals(TraktProblem.FULL, d.sync.problem)
        t.room = 10
        d.sync.byHand()
        assertTrue(d.sync.run(true))
        assertEquals(5, t.watchlist.size)
        assertNull(d.sync.problem)
    }

    @Test
    fun rateLimitWaitsAsLongAsTraktSays() {
        d.ready()
        d.library.setWatched(movieKey(1), true)
        t.before = { reply(429, headers = mapOf("Retry-After" to "120")) }
        assertFalse(d.sync.run(false))
        assertEquals(120L, d.sync.waitSec)
        val calls = t.calls.size
        clock.forward(60)
        assertFalse(d.sync.run(true))
        assertEquals("not asked again meanwhile", calls, t.calls.size)
        clock.forward(61)
        t.before = { null }
        assertTrue(d.sync.run(false))
        assertEquals(1, t.plays.size)
    }

    @Test
    fun writesAreASecondApart() {
        d.ready()
        d.library.setWatched(movieKey(1), true)
        d.library.setInMyList(Device.card(1), true)
        d.library.setWatched(movieKey(2), true)
        val times = ArrayList<Long>()
        t.before = { c -> if (c.method != "GET") times += d.mono; null }
        d.sync.run(false)
        assertEquals(3, times.size)
        assertTrue(times.zipWithNext().all { (a, b) -> b - a >= 1000 })
    }

    // --- Reading

    @Test
    fun onlyWhatChangedIsRead() {
        d.ready()
        t.calls.clear()
        d.sync.run(true)
        assertEquals(listOf("/sync/last_activities"), t.calls.map { it.path })
        t.watchlist["movie:1"] = clock.now; t.touch(TraktApi.WATCHLIST)
        t.calls.clear()
        d.sync.run(true)
        assertTrue(t.calls.all { it.path == "/sync/last_activities" || it.path.startsWith("/sync/watchlist/") })
        assertTrue(d.library.inMyList(Device.card(1, MediaType.MOVIE)))
        clock.forward(25 * 3600)
        t.calls.clear()
        d.sync.run(true)
        assertTrue("everything once a day", t.calls.any { it.path.startsWith("/sync/watched/shows") })
    }

    @Test
    fun removedOnTraktIsRemovedHere() {
        d.library.setWatched(movieKey(1), true)
        d.library.setInMyList(Device.card(2), true)
        stop(movieKey(3), 3, 40)
        clock.forward(5)
        d.ready()
        d.sync.run(true)
        t.unplay("m:1")
        t.watchlist.clear(); t.touch(TraktApi.WATCHLIST)
        t.playback.clear(); t.touch(TraktApi.MOVIES_PAUSED)
        assertTrue(d.sync.run(true))
        assertFalse(d.library.isWatched("m:1"))
        assertTrue(d.library.myList().isEmpty())
        assertNull(d.library.resumePoint("m:3"))
    }

    @Test
    fun aBadAnswerNeverReadsAsRemoved() {
        (1L..3L).forEach { t.play(movieKey(it)) }
        t.play(episodeKey(5, 1, 1))
        t.watchlist["movie:9"] = clock.now
        t.pageSize = 2
        d.ready()
        val page = "/sync/watched/movies?page=1"
        fun total(n: Int) = mapOf("X-Pagination-Page-Count" to "1", "X-Pagination-Item-Count" to "$n")
        val bad = mapOf<String, (FakeTrakt.Call) -> com.nubusoft.replayer.net.HttpReply?>(
            "second page fails" to { c -> if ("movies?page=2" in c.path) reply(500) else null },
            "connection lost" to { c -> if ("movies?page=2" in c.path) offline() else null },
            "not json" to { c -> if (c.path.startsWith(page)) reply(200, "<html>", total(0)) else null },
            "an object" to { c -> if (c.path.startsWith(page)) reply(200, "{}", total(0)) else null },
            "empty without a count" to { c -> if (c.path.startsWith(page)) reply(200, "[]") else null },
            "empty but three" to { c -> if (c.path.startsWith(page)) reply(200, "[]", total(3)) else null },
            "fewer than counted" to { c -> if (c.path.startsWith(page)) reply(200, "[]", mapOf("X-Pagination-Page-Count" to "0", "X-Pagination-Item-Count" to "3")) else null },
            "item without movie" to { c -> if (c.path.startsWith(page)) reply(200, "[{}]", total(1)) else null },
            "bad date" to { c -> if (c.path.startsWith(page)) reply(200, """[{"last_watched_at":"x","movie":{"ids":{"tmdb":1}}}]""", total(1)) else null },
            "show without seasons" to { c -> if ("/watched/shows" in c.path) reply(200, """[{"show":{"ids":{"tmdb":5}}}]""", total(1)) else null },
            "activities broken" to { c -> if ("last_activities" in c.path) reply(200, "{}") else null },
        )
        for ((name, answer) in bad) {
            t.touch(TraktApi.MOVIES_WATCHED, TraktApi.EPISODES_WATCHED)
            t.before = answer
            assertFalse(name, d.sync.run(true))
            assertTrue(name, (1L..3L).all { d.library.isWatched(movieKey(it)) } && d.library.isWatched(episodeKey(5, 1, 1)) && d.library.inMyList(Device.card(9, MediaType.MOVIE)))
        }
        t.before = { null }
        assertTrue(d.again(true))
        assertTrue(d.library.isWatched("m:3"))
    }

    @Test
    fun allPagesAreRead() {
        (1L..95L).forEach { t.play(movieKey(it)) }
        t.pageSize = 10
        d.ready()
        assertTrue((1L..95L).all { d.library.isWatched(movieKey(it)) })
        assertEquals((1..10).toList(), t.calls.filter { "/watched/movies" in it.path }.map { it.path.substringAfter("page=").substringBefore('&').toInt() })
    }

    @Test
    fun aChangeWhileReadingPagesReadsThemAgain() {
        (1L..4L).forEach { t.play(movieKey(it)) }
        t.pageSize = 2
        d.ready()
        t.touch(TraktApi.MOVIES_WATCHED)
        var once = true
        // m:1 goes after page 1 was read, so m:3 slides into it and page 2 misses it.
        t.after = { c -> if ("movies?page=1" in c.path && once) { once = false; t.unplay("m:1") } }
        assertTrue(d.sync.run(true))
        assertFalse(d.library.isWatched("m:1"))
        assertTrue("only seen on the second reading", d.library.isWatched("m:3"))
    }

    @Test
    fun theNewestWins() {
        t.play(movieKey(1), clock.now.minusSeconds(3600)); t.play(movieKey(2), clock.now.minusSeconds(3600))
        d.ready()
        clock.now = Instant.now().plusSeconds(1)
        d.library.setWatched(movieKey(1), false)
        d.library.setWatched(movieKey(2), false)
        // Watched again on another device after this one unmarked it, before this one got online.
        t.play(movieKey(2), clock.now.plusSeconds(3600))
        clock.forward(7200)
        assertTrue(d.sync.run(true))
        assertFalse(d.library.isWatched("m:1"))
        assertNull(t.watched("m:1"))
        assertTrue(d.library.isWatched("m:2"))
        assertEquals("the newer play survives", 2, t.plays.size)
    }

    @Test
    fun aStaleListDoesNotUndoWhatWasJustSent() {
        t.play(movieKey(1), clock.now.minusSeconds(3600))
        d.ready()
        val old = t.plays.toList()
        clock.now = Instant.now().plusSeconds(1)
        d.library.setWatched(movieKey(1), false)
        assertTrue(d.sync.run(false))
        t.plays += old; t.touch(TraktApi.MOVIES_WATCHED) // Trakt's list still shows it
        d.sync.run(true)
        assertFalse(d.library.isWatched("m:1"))
        // Nor later, when something else changed and the films are not read again.
        clock.forward(11 * 60)
        t.watchlist["movie:9"] = clock.now; t.touch(TraktApi.WATCHLIST)
        assertTrue(d.sync.run(true))
        assertTrue(d.library.inMyList(Device.card(9, MediaType.MOVIE)))
        assertFalse(d.library.isWatched("m:1"))
    }

    @Test
    fun titlesWithoutASourceAreInMyListAndOnlyGoOnOnceTheyCanBePlayed() {
        t.play(movieKey(500))
        t.watchlist["movie:500"] = clock.now
        t.watchlist["movie:502"] = clock.now
        d.onTmdb += 502L
        t.pause(movieKey(501), 30.0)
        d.ready()
        assertTrue(d.library.isWatched("m:500"))
        assertEquals("by Trakt's word, or TMDB's", mapOf(500L to null, 502L to "/told.jpg"), d.library.myList().associate { it.tmdbId to it.posterPath })
        assertEquals("T500", d.library.myList().single { it.tmdbId == 500L }.title)
        assertTrue(d.library.watching().isEmpty())
        // An addon that gives files is switched on.
        d.canAsk = true
        d.restart()
        assertEquals("", d.library.watching().single().playing.uri)
        d.canAsk = false
        d.restart()
        assertTrue(d.library.watching().isEmpty())
        // They reach the catalog later.
        d.inCatalog += listOf(500L, 501L)
        d.sync.catalogChanged()
        assertEquals(2020, d.library.myList().single { it.tmdbId == 500L }.year)
        val w = d.library.watching().single()
        assertEquals(1_800_000L to "nebula://501-null-null", w.point.positionMs to w.playing.uri)
        assertTrue(t.writes().isEmpty())
    }

    @Test
    fun leftOutOfContinueWatchingItGoesFromTraktToo() {
        t.pause("m:3", 30.0)
        t.pause("s:6:1:1", 30.0); t.pause("s:6:1:2", 40.0); t.pause("s:66:1:2", 40.0)
        t.play("s:6:1:3")
        d.ready()
        assertEquals(4, d.library.watching().size + 1) // a series is one card
        d.library.removeFromWatching(Device.card(6, MediaType.SERIES))
        assertTrue(d.again(true))
        assertEquals(setOf("m:3", "s:66:1:2"), t.playback.keys)
        assertEquals("its history stays", 1, t.plays.size)
        assertEquals(setOf(3L, 66L), d.library.watching().map { it.playing.card.tmdbId }.toSet())
        assertTrue(d.library.isWatched("s:6:1:3"))
        // Played again on another device it is back.
        clock.forward(60)
        t.pause("s:6:1:2", 50.0)
        assertTrue(d.again(true))
        assertTrue(d.library.watching().any { it.playing.card.tmdbId == 6L })
    }

    @Test
    fun aPlaceTakenAwayOfflineIsntPutBackByASync() {
        t.pause("m:3", 30.0)
        d.ready()
        t.before = { c -> if (c.method == "DELETE") offline() else null }
        d.library.removeFromWatching(Device.card(3))
        t.touch(TraktApi.MOVIES_PAUSED)
        assertFalse(d.again(true))
        assertTrue(d.library.watching().isEmpty())
        d.restart()
        t.before = { null }
        assertTrue(d.again(true))
        assertTrue(t.playback.isEmpty() && d.library.watching().isEmpty())
    }

    /** B998: nothing is said of them, and the account's data doesn't replace theirs. */
    @Test
    fun whatHasNoTmdbIdStaysHere() {
        val nameless = Device.card(0).copy(title = "Home film")
        val key = com.nubusoft.replayer.data.movieKey(nameless)
        d.library.setWatched(key, true)
        d.library.setInMyList(nameless, true)
        d.library.setWatched(movieKey(1), true)
        Thread.sleep(5)
        d.ready(TraktSetup.DISCARD)
        assertTrue(d.library.isWatched(key) && d.library.inMyList(nameless))
        assertFalse(d.library.isWatched("m:1"))
        d.library.setWatched(key, false)
        d.library.setInMyList(nameless, false)
        d.library.removeFromWatching(nameless)
        assertTrue(d.queue.all().isEmpty())
        assertNull(Trakt(d.api, d.sync, d.queue, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), {}).playback(key, nameless))
    }

    @Test
    fun withoutAnAnswerEachTryWaitsTwiceAsLong() {
        d.ready()
        d.library.setWatched(movieKey(1), true)
        t.before = { reply(503) }
        val waits = List(8) { assertFalse(d.sync.run(false)); d.sync.waitSec.also { clock.forward(it) } }
        assertEquals(listOf(60L, 120, 240, 480, 960, 1920, 3600, 3600), waits)
        t.before = { null }
        assertTrue(d.again())
        assertEquals(1, t.plays.size)
    }

    @Test
    fun aRefusalStopsItUntilTheAppIsOpenedAgain() {
        d.ready()
        d.library.setWatched(movieKey(1), true)
        t.before = { reply(403) }
        assertTrue("nothing to try later", d.sync.run(false))
        assertEquals(TraktProblem.REFUSED, d.sync.problem)
        val calls = t.calls.size
        t.before = { null }
        d.sync.run(true)
        assertEquals(calls, t.calls.size)
        assertTrue(d.again(true))
        assertEquals(1, t.plays.size)
        assertNull(d.sync.problem)
    }

    @Test
    fun whatIsPlayingIsLeftAloneUntilItIsClosed() {
        stop(movieKey(3), 3, 40)
        d.ready()
        val p = d.playback("m:3")
        clock.forward(60)
        t.pause("m:3", 60.0)
        d.sync.run(true)
        assertEquals(2_400_000L, d.library.resumePoint("m:3")!!.positionMs)
        p.close()
        d.sync.run(false)
        assertEquals(3_600_000L, d.library.resumePoint("m:3")!!.positionMs)
    }

    /** F182, B993 */
    @Test
    fun releasedAndDevelopmentBuildsEachHaveTheirOwnClientId() {
        assertEquals("kVnyiRPKuK7QzM_awDw7f-7BbOV1pcRsLLDdfsxGRpo", traktClientId("com.nubusoft.replayer"))
        assertEquals("ZVDfUdXL1nClKmT379sVIaHyctfaovf5J1-vJwxcv1g", traktClientId("com.nubusoft.replayer.dev"))
        assertNotEquals(traktClientId("com.nubusoft.replayer"), traktClientId("com.nubusoft.replayer.dev"))
        assertNull(createTrakt(com.nubusoft.replayer.ReplayerApp(), kotlinx.coroutines.MainScope(), clientId = ""))
    }

    @Test
    fun aNewerPositionElsewhereMovesThisOne() {
        stop(movieKey(3), 3, 40)
        d.ready()
        t.pause("m:3", 40.3) // this device's own, rounded: the exact one stays
        d.sync.run(true)
        assertEquals(2_400_000L, d.library.resumePoint("m:3")!!.positionMs)
        clock.forward(3600)
        t.pause("m:3", 60.0)
        d.sync.run(true)
        assertEquals(3_600_000L, d.library.resumePoint("m:3")!!.positionMs)
        assertEquals("the file it was playing", "nebula://m:3", d.library.watching().single().playing.uri)
        t.pause("m:3", 10.0, clock.now.minusSeconds(7200))
        d.sync.run(true)
        assertEquals("an older one does not", 3_600_000L, d.library.resumePoint("m:3")!!.positionMs)
    }

    @Test
    fun anEpisodeWatchedElsewhereMovesTheSeriesOn() {
        stop(episodeKey(6, 1, 1), 6, 40, 1, 1)
        d.ready()
        clock.forward(60)
        t.play(episodeKey(6, 1, 1)); t.play(episodeKey(6, 1, 2))
        t.playback.clear()
        d.sync.run(true)
        val w = d.library.watching().single()
        assertEquals(3, w.playing.episode)
        assertEquals(0L, w.point.positionMs)
    }

    @Test
    fun markingWatchedClearsTheStoppedEntryOnTrakt() {
        t.pause("m:3", 30.0)
        t.pause("s:6:1:1", 30.0)
        d.ready()
        d.library.setSeriesWatched(Device.card(6, MediaType.SERIES), listOf(1 to 1), true)
        t.plays.clear()
        d.library.setWatched("m:3", true)
        d.sync.run(false)
        assertTrue(t.playback.isEmpty())
        assertEquals(listOf("m:3", "s:6:1:1"), t.plays.map { it.first }.sorted())
    }

    @Test
    fun anUnreadableSnapshotIsReadAgainAndRemovesNothing() {
        d.library.setWatched(movieKey(1), true)
        d.ready()
        d.sync.run(true)
        t.unplay("m:1")
        d.snapshotJson = "broken"
        d.restart()
        assertTrue(d.sync.run(true))
        assertTrue("unknown whether Trakt ever had it", d.library.isWatched("m:1"))
    }
}
