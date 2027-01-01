// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PreparerTest {
    private val did = mutableListOf<String>()
    private var on = true
    private var refuses = false
    private var link: CompletableDeferred<Unit>? = null
    private var stuck = false
    private var now = 0L

    private fun TestScope.preparer(may: (String) -> Boolean = com.nubusoft.replayer.addon.Addons::mayAhead) = Preparer(
        backgroundScope, { on },
        ask = { did += "ask ${it.uri}"; link?.await(); if (refuses) throw IOException("no"); it.uri },
        read = { w, _, header -> header(); did += "read ${w.uri}@${w.fromMs}"; if (stuck) awaitCancellation() },
        may = may,
        clock = { now },
    )

    private fun film(uri: String, from: Long = 0) = Wanted(uri, null, null, from)
    private fun TestScope.wait(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun onlyWhereTheFocusRests() = runTest {
        val p = preparer()
        for (i in 1..5) { p.focus(film("$i")); wait(200) }
        assertEquals(emptyList<String>(), did)
        wait(500)
        assertEquals(listOf("ask 5", "read 5@0"), did)
    }

    /** B811 */
    @Test fun nothingOfAnAddonIsAskedForBeforePlay() = runTest {
        val p = preparer()
        p.focus(film("addon:id/1")); wait(5_000)
        p.play("addon:id/1"); p.next(film("addon:id/2")); wait(5_000)
        p.closed(film("addon:id/1", 60_000)); wait(5_000)
        assertEquals(emptyList<String>(), did)
    }

    /** B812: which may be is known when each is rested on. */
    @Test fun oneOfAnAddonThatMayBeIsGotReadyAsAnyOther() = runTest {
        val may = mutableSetOf("addon:id/1", "addon:id/2")
        val p = preparer(may::contains)
        p.focus(film("addon:id/1")); wait(600)
        p.focus(film("addon:id/3")); wait(600)
        p.play("addon:id/1"); p.next(film("addon:id/2")); wait(100)
        assertEquals(listOf("ask addon:id/1", "read addon:id/1@0", "ask addon:id/2", "read addon:id/2@0"), did)
        may.clear()
        p.closed(film("addon:id/1", 60_000)); wait(600)
        assertEquals(4, did.size)
    }

    @Test fun oneThatIsReadyIsNotPreparedAgainWhileItsLinkLasts() = runTest {
        val p = preparer()
        p.focus(film("a", 90_000)); wait(600)
        p.focus(film("b")); wait(600)
        p.focus(film("a", 90_000)); wait(600)
        assertEquals(listOf("ask a", "read a@90000", "ask b", "read b@0"), did)
        now = Playback.LINK_TTL_MS
        p.focus(film("a", 90_000)); wait(600)
        assertEquals(6, did.size)
    }

    @Test fun theNewestWins() = runTest {
        stuck = true
        val p = preparer()
        p.focus(film("a")); wait(600)
        p.focus(film("b")); wait(600)
        assertEquals(listOf("ask a", "read a@0", "ask b", "read b@0"), did)
    }

    @Test fun leavingStopsItButNotWhatCameAfter() = runTest {
        val p = preparer()
        p.focus(film("a")); p.leave(film("a")); wait(1000)
        assertEquals(emptyList<String>(), did)
        // The row that loses the focus can say so after the one that gets it.
        p.focus(film("a")); wait(10)
        p.focus(film("b")); p.leave(film("a")); wait(1000)
        assertEquals(listOf("ask b", "read b@0"), did)
    }

    @Test fun playWaitsForALinkOnItsWayInsteadOfAskingTwice() = runTest {
        link = CompletableDeferred()
        val p = preparer()
        p.focus(film("a")); wait(600)
        p.play("a"); p.leave(); wait(1000)
        link!!.complete(Unit); wait(10)
        assertEquals(listOf("ask a"), did)
        p.focus(film("b")); wait(1000)
        assertEquals(listOf("ask a"), did)
    }

    @Test fun theNextEpisodeOnceWhilePlaying() = runTest {
        val p = preparer()
        p.next(film("n")); wait(10)
        assertEquals(emptyList<String>(), did)
        p.play("a")
        repeat(3) { p.next(film("n")); wait(10_000) }
        assertEquals(listOf("ask n", "read n@0"), did)
    }

    @Test fun aClosedFilmGoesOnAfterItsPageIsLeft() = runTest {
        val p = preparer()
        p.play("a")
        p.closed(film("a", 60_000)); p.leave(); wait(1000)
        assertEquals(listOf("ask a", "read a@60000"), did)
        p.play("b"); p.closed(null); wait(1000)
        assertEquals(2, did.size)
    }

    @Test fun aFinishedFilmLeavesItsPlaceToWhereTheFocusIs() = runTest {
        val p = preparer()
        p.play("a"); p.focus(film("b")); wait(1000)
        assertEquals(emptyList<String>(), did)
        p.closed(null); wait(1000)
        assertEquals(listOf("ask b", "read b@0"), did)
    }

    @Test fun offIsOffEverywhere() = runTest {
        on = false
        val p = preparer()
        p.focus(film("a")); wait(1000)
        p.play("a"); p.next(film("n")); wait(1000)
        p.closed(film("a", 60_000)); wait(1000)
        assertEquals(emptyList<String>(), did)
    }

    /** B325 */
    @Test fun aRefusalIsKeptForItsRowAndTriedAgainOnReturn() = runTest {
        refuses = true
        val p = preparer()
        p.focus(film("a")); wait(600)
        assertEquals(true, p.failedRead("a")?.gettingLink)
        assertEquals("no", p.failure("a")?.message); assertNull(p.reading)
        p.leave(film("a")); wait(200); p.focus(film("b")); wait(600)
        assertEquals("kept on the others", listOf("no", "no"), listOf("a", "b").map { p.failure(it)?.message })
        refuses = false
        p.focus(film("a")); wait(600)
        assertNull(p.failure("a"))
        assertEquals(listOf("ask a", "ask b", "ask a", "read a@0"), did)
        p.left()
        assertNull("its page was left", p.failure("b"))
    }
}
