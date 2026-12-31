// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.media3.common.C
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

/** B676: only the frames lost while the film plays. */
class LostFramesTest {
    private var now = 0L
    private val waiting = mutableListOf<Pair<Long, () -> Unit>>()
    private var total = 0
    private val lost = LostFrames({ ms, then -> waiting += now + ms to then }, { it(total) })

    private fun pass(ms: Long) {
        now += ms
        val due = waiting.filter { it.first <= now }
        waiting -= due.toSet()
        due.forEach { it.second() }
    }
    private fun drops(n: Int) { total += n }
    private fun place(ms: Long) = Player.PositionInfo(null, 0, null, null, 0, ms, ms, C.INDEX_UNSET, C.INDEX_UNSET)
    private fun jump(reason: Int = Player.DISCONTINUITY_REASON_SEEK) = lost.onPositionDiscontinuity(place(0), place(60_000), reason)
    private fun plays(on: Boolean) = lost.onIsPlayingChanged(on)
    private fun assertLost(n: Int) { lost.look(); assertEquals(n, lost.count) }
    private fun started() { drops(5); plays(true); lost.onRenderedFirstFrame(); drops(15); pass(1_000) }

    @Test fun `what is dropped at the start isn't lost, what comes after is`() {
        drops(5)
        assertLost(0)
        plays(true)
        lost.onRenderedFirstFrame()
        drops(10); pass(900); drops(4)
        assertLost(0)
        pass(100)
        assertLost(0)
        drops(3)
        assertLost(3)
        pass(60_000); drops(1)
        assertLost(4)
    }

    /** The panel may be closed all along: nobody looks but at the edges. */
    @Test fun `what was lost before a skip stays, what the skip drops doesn't`() {
        started()
        pass(5_000); drops(2)
        jump(); drops(10)
        plays(false); drops(3); pass(4_000)
        plays(true); drops(6); pass(1_000)
        assertLost(2)
    }

    @Test fun `a skip within what is loaded has its second too, and a second skip starts it again`() {
        started()
        jump(); pass(800); jump(); drops(9)
        pass(800); drops(9)
        assertLost(0)
        pass(200); drops(1)
        assertLost(1)
    }

    @Test fun `nor does a pause, nor going on after it`() {
        started()
        drops(1)
        plays(false); drops(4); pass(30_000); drops(4)
        assertLost(1)
        plays(true); drops(4); pass(1_000); drops(2)
        assertLost(3)
    }

    @Test fun `a pause within the first second leaves no count running`() {
        plays(true); pass(500); plays(false)
        pass(5_000); drops(7)
        assertLost(0)
    }

    @Test fun `playing on into another part isn't a skip`() {
        started()
        jump(Player.DISCONTINUITY_REASON_AUTO_TRANSITION); drops(2)
        assertLost(2)
    }

    @Test fun `a decoder made again counts from none`() {
        started()
        drops(8)
        assertLost(8)
        plays(false); total = 0
        plays(true); drops(3); pass(1_000)
        assertLost(0)
        drops(1)
        assertLost(1)
    }

    /** mpv answers from its own thread. */
    @Test fun `an answer that comes late counts as when it was asked for`() {
        val answers = ArrayDeque<(Int) -> Unit>()
        val late = LostFrames({ ms, then -> waiting += now + ms to then }, { answers += it })
        late.onIsPlayingChanged(true); pass(1_000)
        repeat(2) { answers.removeFirst()(10) }
        late.look()
        late.onIsPlayingChanged(false)
        late.onIsPlayingChanged(true)
        answers.removeFirst()(12); answers.removeFirst()(12); answers.removeFirst()(30)
        assertEquals(2, late.count)
    }
}
