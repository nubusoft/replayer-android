// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.trakt.TraktApi.Companion.movieKey
import com.nubusoft.replayer.trakt.FakeTrakt.Companion.offline
import com.nubusoft.replayer.trakt.FakeTrakt.Companion.reply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class TraktAuthTest {
    @Test
    fun anExpiredTokenIsRefreshedAndTheNewPairSavedBeforeUse() {
        val d = Device(tokens = TraktTokens("access-1", "refresh-1", Instant.EPOCH))
        d.trakt.before = { c ->
            if (!c.path.startsWith("/oauth")) assertEquals("saved before anything uses it", "refresh-r${d.trakt.refreshes}", d.store.tokens!!.refresh)
            null
        }
        d.api.activities()
        assertEquals(1, d.trakt.refreshes)
        assertEquals("access-r1", d.store.tokens!!.access)
        // The next refresh uses the rotated token: the fake refuses a used one.
        d.trakt.access = "revoked elsewhere"
        d.api.activities()
        assertEquals("refresh-r2", d.store.tokens!!.refresh)
        val asked = d.trakt.calls.last { it.path == "/oauth/token" }.body!!
        assertEquals(setOf("client_id", "refresh_token", "grant_type", "redirect_uri"), asked.keys().asSequence().toSet())
        assertEquals("https://replayer.nubusoft.com/", asked.getString("redirect_uri"))
    }

    /** F183 */
    @Test
    fun theLinkIsKeptAsTheStandardSays() {
        val t = TraktTokens("a", "r", Instant.parse("2027-01-08T10:00:00Z"))
        val o = org.json.JSONObject(t.toJson())
        assertEquals(mapOf("access" to "a", "refresh" to "r", "expires" to "2027-01-08T10:00:00Z"), o.keys().asSequence().associateWith(o::getString))
        assertEquals(t, TraktTokens.fromJson(t.toJson()))
        assertNull(TraktTokens.fromJson("{}"))
    }

    @Test
    fun concurrentCallersShareOneRefresh() {
        val d = Device(tokens = TraktTokens("access-1", "refresh-1", Instant.EPOCH))
        val go = CountDownLatch(1)
        val got = Collections.synchronizedList(ArrayList<String>())
        d.trakt.before = { c -> if (c.path == "/oauth/token") Thread.sleep(50); null }
        val threads = List(8) { thread { go.await(); got += d.api.auth.access() } }
        go.countDown()
        threads.forEach { it.join() }
        assertEquals(1, d.trakt.refreshes)
        assertEquals(List(8) { "access-r1" }, got)
        // The same with a token the API has just refused.
        val again = List(8) { thread { d.api.auth.access(rejected = "access-r1") } }
        again.forEach { it.join() }
        assertEquals(2, d.trakt.refreshes)
    }

    @Test
    fun invalidGrantLosesTheLinkButNoData() {
        val d = Device()
        d.library.setWatched(movieKey(1), true)
        val t = facade(d.ready())
        d.trakt.access = "x"; d.trakt.refresh = "y"
        runBlocking { assertTrue("nothing to retry", t.run(true)) }
        assertEquals(TraktState.Unlinked(TraktProblem.LOST), t.state.value)
        assertNull(d.store.tokens)
        assertTrue(d.library.isWatched(movieKey(1)))
    }

    @Test
    fun aFailedRefreshKeepsTheLink() {
        val d = Device(tokens = TraktTokens("access-1", "refresh-1", Instant.EPOCH)).apply { queue.choose(TraktSetup.MERGE) }
        for (answer in listOf<() -> com.nubusoft.replayer.net.HttpReply>({ offline() }, { reply(503) }, { reply(400, """{"error":"invalid_client"}""") }, { reply(200, "{}") })) {
            d.trakt.before = { answer() }
            assertFalse(d.sync.run(true))
            assertEquals("refresh-1", d.store.tokens!!.refresh)
        }
    }

    /** The log tells a refused renewal by this name, and by nothing else that the answer holds. */
    @Test
    fun onlyAnErrorsNameIsTakenFromARefusal() {
        assertEquals("invalid_grant", errorName(reply(400, """{"error":"invalid_grant","error_description":"refresh-1"}""")))
        for (body in listOf("", "<html>", "{}", """{"error":"Refresh-1 is not valid"}""", """{"error":{"token":"x"}}""")) assertNull(errorName(reply(400, body)))
    }

    @Test
    fun unlinkingDuringARefreshDoesNotBringTheAccountBack() {
        val d = Device(tokens = TraktTokens("access-1", "refresh-1", Instant.EPOCH))
        d.trakt.after = { c -> if (c.path == "/oauth/token") d.api.auth.forget() }
        assertThrows(TraktException::class.java) { d.api.auth.access() }
        assertNull(d.store.tokens)
        assertEquals("the fresh token is revoked too", "access-r1", d.trakt.calls.last { it.path == "/oauth/revoke" }.body!!.getString("token"))
    }

    // --- Linking

    private fun facade(d: Device) = Trakt(
        d.api, d.sync, d.queue, CoroutineScope(Dispatchers.Unconfined), {}, Dispatchers.Unconfined, { d.mono }, { d.mono += it },
    )

    /** Links with these answers to the polls, in order; the last one repeats. */
    private fun link(d: Device, vararg answers: () -> com.nubusoft.replayer.net.HttpReply): Trakt {
        val left = ArrayDeque(answers.toList())
        d.trakt.before = { c -> if (c.path == "/oauth/device/token") (if (left.size > 1) left.removeFirst() else left.first())() else null }
        return facade(d).apply { link() }
    }

    private fun polls(d: Device) = d.trakt.calls.count { it.path == "/oauth/device/token" }

    @Test
    fun approvedAfterWaitingAndNothingIsSentBeforeTheChoice() {
        val d = Device(tokens = null)
        d.library.setWatched(movieKey(1), true)
        val t = link(d, { reply(400) }, { reply(429) }, { offline() }, { reply(200, d.trakt.tokens()) })
        assertEquals(TraktState.Choose, t.state.value)
        assertEquals("5 s, 5 s, then 10 s twice after slow down", 30_000L, d.mono)
        assertFalse("the code request carries no secret", d.trakt.calls[0].body!!.has("client_secret"))
        d.library.setWatched(movieKey(2), true)
        t.opened(); t.send(); t.syncNow()
        runBlocking { t.run(true) }
        assertTrue(d.trakt.calls.all { it.path.startsWith("/oauth/device") })
        assertFalse("the phone page has no last sync yet", t.toJson().has("synced"))
        t.choose(TraktSetup.MERGE)
        assertEquals(TraktState.Linked(first = false, busy = false, problem = null, synced = d.clock.now), t.state.value)
        assertEquals("F190", d.clock.now, Instant.parse(t.toJson().getString("synced")))
        assertEquals(setOf("m:1", "m:2"), d.trakt.plays.map { it.first }.toSet())
    }

    @Test
    fun aCancelledAttemptDoesNotTouchTheNextOne() {
        val d = Device(tokens = null)
        val release = CountDownLatch(1)
        val answered = CountDownLatch(1)
        var codes = 0
        fun code(name: String) = reply(200, """{"device_code":"$name","user_code":"$name","verification_url":"https://auth.trakt.tv/activate","expires_in":600,"interval":5}""")
        d.trakt.before = { c ->
            if (c.path != "/oauth/device/code") null
            else if (synchronized(d) { ++codes } == 1) { release.await(); answered.countDown(); code("ONE") } else code("TWO")
        }
        val scope = CoroutineScope(Dispatchers.IO)
        val t = Trakt(d.api, d.sync, d.queue, scope, {}, Dispatchers.IO, { 0 }, { Thread.sleep(60_000) })
        fun until(what: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!what()) { check(System.nanoTime() < end); Thread.sleep(5) } }
        t.link()
        until { synchronized(d) { codes } == 1 }
        t.cancelLink()
        t.link()
        until { (t.state.value as? TraktState.Code)?.code == "TWO" }
        release.countDown()
        answered.await()
        Thread.sleep(200)
        assertEquals("TWO", (t.state.value as TraktState.Code).code)
        t.cancelLink()
        assertEquals(TraktState.Unlinked(), t.state.value)
    }

    @Test
    fun refusedExpiredAndUnreachable() {
        fun outcome(answer: () -> com.nubusoft.replayer.net.HttpReply) = Device(tokens = null).let { d -> link(d, answer).state.value to polls(d) }
        assertEquals(TraktState.Unlinked(TraktProblem.DENIED) to 1, outcome { reply(418) })
        assertEquals(TraktState.Unlinked(TraktProblem.EXPIRED) to 1, outcome { reply(410) })
        assertEquals(TraktState.Unlinked(TraktProblem.EXPIRED) to 1, outcome { reply(404) })
        assertEquals("stops at expires_in", TraktState.Unlinked(TraktProblem.EXPIRED) to 119, outcome { reply(400) })
        val d = Device(tokens = null)
        d.trakt.before = { offline() }
        assertEquals(TraktState.Unlinked(TraktProblem.NETWORK), facade(d).apply { link() }.state.value)
        for (url in listOf("http://trakt.tv/activate", "https://evil.test/activate", "https://eviltrakt.tv", "https://trakt.tv@evil.test/", "https://trakt.tv.evil.test", "not an address")) {
            d.trakt.before = { reply(200, """{"device_code":"d","user_code":"c","verification_url":"$url","expires_in":600,"interval":5}""") }
            assertEquals(url, TraktState.Unlinked(TraktProblem.RESPONSE), facade(d).apply { link() }.state.value)
        }
    }

    @Test
    fun unlinkingRevokesForgetsAndKeepsTheData() {
        val d = Device()
        d.library.setWatched(movieKey(1), true)
        d.library.setInMyList(Device.card(2), true)
        d.ready()
        val t = facade(d)
        t.unlink()
        assertEquals(TraktState.Unlinked(), t.state.value)
        assertEquals("access-1", d.trakt.calls.last().body!!.getString("token"))
        assertNull(d.store.tokens)
        assertNull(d.snapshotJson)
        assertTrue(d.library.isWatched(movieKey(1)) && d.library.inMyList(Device.card(2)))
        assertEquals("Trakt's data is left alone", listOf("m:1"), d.trakt.plays.map { it.first })
        val before = d.trakt.calls.size
        d.library.setWatched(movieKey(1), false)
        d.playback(movieKey(3)).saved(60_000, 100_000, false)
        t.opened(); t.send(); t.syncNow()
        d.restart()
        d.sync.run(true)
        assertEquals("not linked: no request at all", before, d.trakt.calls.size)
        assertTrue(d.queue.all().isEmpty())
    }

    @Test
    fun unlinkingOfflineStillUnlinksAndSaysSo() {
        val d = Device().ready()
        d.trakt.before = { offline() }
        val t = facade(d).apply { unlink() }
        assertEquals(TraktState.Unlinked(TraktProblem.NOT_REVOKED), t.state.value)
        assertNull(d.store.tokens)
    }

    @Test
    fun tokensNeverReachTheQueueOrTheSnapshot() {
        val d = Device().ready()
        d.library.setWatched(movieKey(1), true)
        d.sync.run(true)
        for (stored in listOf(d.queueJson, d.snapshotJson, d.libraryJson)) assertFalse("access-1" in stored!! || "refresh-1" in stored)
        assertFalse("access-1" in TraktException.of(reply(500, "access-1")).toString())
    }
}
