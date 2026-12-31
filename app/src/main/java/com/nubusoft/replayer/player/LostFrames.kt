// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.media3.common.Player

/**
 * The frames lost while the film plays, for the info panel, on either engine. Those a player drops before the picture moves and in the
 * first second after a start, a skip or a resume are left out: it is catching up, and nothing is missed (standard B676). Going on after
 * a stop to load is a resume too. Main thread.
 */
internal class LostFrames(
    /** Runs something so many milliseconds later. */
    private val later: (Long, () -> Unit) -> Unit,
    /** Asks the player how many it has dropped in all; it may answer later, but in order, or never. */
    private val dropped: ((Int) -> Unit) -> Unit,
) : Player.Listener {
    var count = 0
        private set
    private var total = 0
    private var moving = false
    /** What is dropped now doesn't count. */
    private var settling = true
    private var turn = 0

    /** Brings [count] up to date. */
    fun look() {
        val counts = !settling
        dropped { now ->
            // The player counts from 0 again when it makes its decoder again.
            if (now < total) { total = 0; count = 0 }
            if (counts) count += now - total
            total = now
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        moving = isPlaying
        settle()
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) settle()
    }

    /** At the start it may come after the player says that it plays. */
    override fun onRenderedFirstFrame() = settle()

    private fun settle() {
        look()
        settling = true
        val mine = ++turn
        if (moving) later(SETTLE_MS) { if (mine == turn) { look(); settling = false } }
    }

    private companion object {
        const val SETTLE_MS = 1_000L
    }
}
