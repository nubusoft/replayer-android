// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

/** The video's own bit rate, averaged over 10 s, and the highest since the start (standard B676). Told once a second, panel open or not. */
internal class PictureRate {
    @Volatile var now: Double? = null
        private set
    @Volatile var peak: Double? = null
        private set

    private val told = ArrayDeque<Double>()

    /** One second's, where the player says it itself. */
    fun second(bitsPerSecond: Double) {
        told.addLast(bitsPerSecond)
        if (told.size > WINDOW_S) told.removeFirst()
        say(told.average().takeIf { told.size >= SHORTEST_S })
    }

    private class Picture(val timeUs: Long, val bytes: Int)
    private val pictures = ArrayDeque<Picture>()

    /** A picture was read from the file, ahead of being shown. Any thread. */
    @Synchronized fun read(timeUs: Long, bytes: Int) {
        // After a jump, what was read before it doesn't join it.
        if (pictures.isNotEmpty() && kotlin.math.abs(timeUs - pictures.last().timeUs) > JUMP_US) pictures.clear()
        pictures.addLast(Picture(timeUs, bytes))
    }

    /** The frame rate told by the pictures [read], for a file that doesn't say its own; null until there are enough, or if they are uneven. */
    @get:Synchronized var frames: Double? = null
        private set
        get() {
            // Those at the start may have lost neighbours that [showing] let go.
            if (field == null) field = frameRateOf(pictures.map { it.timeUs }.sorted().drop(REORDER_MARGIN))
            return field
        }

    /** What is on screen now, of the pictures [read]. */
    @Synchronized fun showing(positionMs: Long) {
        val to = positionMs * 1000
        val from = to - WINDOW_S * 1_000_000L
        while (pictures.size > 1 && pictures.first().timeUs < from) pictures.removeFirst()
        val since = pictures.firstOrNull()?.timeUs ?: return say(null)
        val seconds = (to - since) / 1e6
        say(if (seconds < SHORTEST_S) null else pictures.sumOf { if (it.timeUs in since..<to) it.bytes.toLong() else 0L } * 8 / seconds)
    }

    private fun say(bitsPerSecond: Double?) {
        now = bitsPerSecond
        if (bitsPerSecond != null) peak = maxOf(peak ?: 0.0, bitsPerSecond)
    }

    private companion object {
        const val WINDOW_S = 10
        /** Less is one picture's size more than a rate. */
        const val SHORTEST_S = 3
        /** More than pictures out of order or a gap between two of them. */
        const val JUMP_US = 5_000_000L
    }
}
