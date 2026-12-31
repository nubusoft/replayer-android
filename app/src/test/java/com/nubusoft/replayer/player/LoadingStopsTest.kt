// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoadingStopsTest {
    private var now = 0L
    private val stops = LoadingStops(openedAt = 0) { now }

    private fun state(state: Int, afterMs: Long = 0) { now += afterMs; stops.onPlaybackStateChanged(state) }
    private fun loads(afterMs: Long = 0) = state(Player.STATE_BUFFERING, afterMs)
    private fun plays(afterMs: Long = 0) = state(Player.STATE_READY, afterMs)
    private fun place(ms: Long) = Player.PositionInfo(null, 0, null, null, 0, ms, ms, C.INDEX_UNSET, C.INDEX_UNSET)
    private fun seek() = stops.onPositionDiscontinuity(place(0), place(60_000), Player.DISCONTINUITY_REASON_SEEK)
    private fun tracks(vararg selected: Boolean) = stops.onTracksChanged(Tracks(selected.mapIndexed { i, on ->
        Tracks.Group(TrackGroup("$i", Format.Builder().setSampleMimeType("audio/ac3").build()), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(on))
    }))
    private fun started() { loads(); tracks(true, false); plays(2_000); stops.onRenderedFirstFrame() }
    private fun assertStops(count: Int, totalMs: Long) = assertEquals(count to totalMs, stops.count to stops.totalMs)

    @Test fun `the start is timed and is no stop`() {
        loads()
        assertNull(stops.startMs)
        plays(1_800)
        stops.onRenderedFirstFrame()
        now += 5_000
        stops.onRenderedFirstFrame()
        assertEquals(1_800L, stops.startMs)
        assertStops(0, 0)
    }

    /** B679 */
    @Test fun `the start counts from opening the player, not from the engine`() {
        now = 2_500
        val late = LoadingStops(openedAt = 500) { now }
        now += 1_000
        late.onRenderedFirstFrame()
        assertEquals(3_000L, late.startMs)
    }

    @Test fun `each stop counts, with its time, the one going on too`() {
        started()
        loads(10_000); plays(3_000)
        assertStops(1, 3_000)
        loads(10_000); now += 500
        assertStops(2, 3_500)
        plays(500)
        assertStops(2, 4_000)
    }

    @Test fun `a seek is no stop, nor is halting again right after it`() {
        started()
        now += 10_000
        seek(); loads(50); plays(4_000)
        loads(300); plays(2_000)
        assertStops(0, 0)
        loads(5_000); plays(1_000)
        assertStops(1, 1_000)
    }

    @Test fun `a seek within what is loaded hides no later stop`() {
        started()
        now += 10_000
        seek()
        loads(20_000); plays(1_000)
        assertStops(1, 1_000)
    }

    @Test fun `a seek ends the stop it finds`() {
        started()
        loads(10_000); now += 2_000
        seek(); plays(6_000)
        assertStops(1, 2_000)
    }

    @Test fun `another track is no stop`() {
        started()
        now += 10_000
        tracks(false, true); loads(100); plays(1_000)
        assertStops(0, 0)
    }

    @Test fun `waiting for a fresh link is one stop until the film goes on`() {
        started()
        loads(10_000)
        state(Player.STATE_IDLE, 1_000)
        tracks()
        seek()
        loads(2_000)
        tracks(true, false)
        plays(3_000)
        assertStops(1, 6_000)
    }
}
