// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.data.Library

/** Where a playback is reported. Called on the UI thread: implementations only note things down. */
interface PlaybackSink {
    /** In the player from now until [closed]. */
    fun opened(key: String)
    /** The position to keep for later, while playing. */
    fun position(key: String, title: String?, year: Int?, percent: Double)
    /** Playing or paused right now. */
    fun state(key: String, title: String?, year: Int?, playing: Boolean, percent: Double)
    /** Watched to the end: one play. */
    fun finished(key: String, title: String?, year: Int?, percent: Double)
    fun closed(key: String)
}

/**
 * One playback as Trakt hears of it, from opening the player to leaving it, whatever engines play it in between: they
 * all report to the same object, so a handover is not a second scrobble.
 *
 * It follows the device's own rules: nothing before the point where the device keeps a position (and Trakt accepts
 * one, 1 %), watched when the device marks it watched, and only once.
 */
class TraktPlayback(private val sink: PlaybackSink, private val key: String, private val title: String?, private val year: Int?) {
    init { sink.opened(key) }

    private var playing = false
    private var told: Boolean? = null
    private var finished = false
    private var closed = false

    /** The player started or paused (buffering and seeking are neither). */
    fun playing(on: Boolean, positionMs: Long, durationMs: Long) {
        playing = on
        tell(positionMs, durationMs)
    }

    /** The device has just saved this position; [watched]: and marked it watched. */
    fun saved(positionMs: Long, durationMs: Long, watched: Boolean) {
        val percent = tell(positionMs, durationMs) ?: return
        if (watched) {
            finished = true
            sink.finished(key, title, year, percent.coerceAtLeast(Library.WATCHED_AT * 100))
        } else sink.position(key, title, year, percent)
    }

    fun close() {
        if (closed) return
        closed = true
        sink.closed(key)
    }

    /** The percentage, when there is something to say about it. */
    private fun tell(positionMs: Long, durationMs: Long): Double? {
        if (finished || closed || positionMs < Library.RESUME_FROM_MS) return null
        val percent = TraktSync.percentOf(positionMs, durationMs)?.takeIf { it >= TraktSync.FROM_PERCENT } ?: return null
        if (told != playing && (playing || told != null)) {
            told = playing
            sink.state(key, title, year, playing, percent)
        }
        return percent
    }
}
