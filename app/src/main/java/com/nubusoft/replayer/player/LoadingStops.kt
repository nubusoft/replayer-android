// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.decimal

/**
 * How long a playback took to show its first picture, and each time it halted to load since, on either engine. Loading that the viewer
 * asked for doesn't count: the start, a seek, another track. Main thread.
 */
internal class LoadingStops(
    /** When the player was opened, on [clock]: before the link, the screen's change and an engine that failed. */
    private val openedAt: Long,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : Player.Listener {
    private var state = Player.STATE_IDLE
    private var started = false
    private var hasTracks = false
    /** Loading that doesn't count. */
    private var asked = true
    private var quietUntil = 0L
    private var since: Long? = null
    private var ended = 0L

    /** Null until there is a picture. */
    var startMs: Long? = null
        private set
    var count = 0
        private set
    /** The one going on now included. */
    val totalMs: Long get() = ended + (since?.let { clock() - it } ?: 0)

    override fun onRenderedFirstFrame() { if (startMs == null) startMs = clock() - openedAt }

    override fun onPlaybackStateChanged(playbackState: Int) {
        state = playbackState
        when (playbackState) {
            Player.STATE_BUFFERING -> if (since == null) {
                if (!started || clock() < quietUntil) asked = true else { count++; since = clock() }
            }
            Player.STATE_READY -> {
                close()
                started = true
                // MPV goes on after a seek with nothing read ahead, and may halt again at once: still the same wait.
                if (asked) { asked = false; quietUntil = clock() + QUIET_MS }
            }
            Player.STATE_ENDED -> close()
            // An expired link: the film stays halted until the new one has loaded.
            Player.STATE_IDLE -> Unit
        }
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        // Idle, it is the player being given a fresh link, not the viewer.
        if (reason == Player.DISCONTINUITY_REASON_SEEK && state != Player.STATE_IDLE) viewerAsked()
    }

    override fun onTracksChanged(tracks: Tracks) {
        // From none or to none, it is a link being loaded.
        val had = hasTracks
        hasTracks = !tracks.isEmpty
        if (had && hasTracks) viewerAsked()
    }

    /** Also when the film is taken up again on coming back to the app. */
    fun viewerAsked() {
        if (since != null) { close(); asked = true }
        quietUntil = clock() + QUIET_MS
    }

    private fun close() {
        since?.let { ended += clock() - it }
        since = null
    }

    private companion object {
        /** From what the viewer asks for to the loading that it causes. */
        const val QUIET_MS = 1_000L
    }
}

/** "1.8 s · stops to load: 2 · 7.4 s in all"; null until there is a picture. */
internal fun startRow(ctx: Context, stops: LoadingStops): Pair<String, String>? = stops.startMs?.let { ms ->
    ctx.getString(R.string.info_start) to listOfNotNull(
        decimal(ms / 1000.0) + " s",
        ctx.getString(R.string.info_stops, stops.count),
        if (stops.count > 0) ctx.getString(R.string.info_stops_time, decimal(stops.totalMs / 1000.0)) else null,
    ).joinToString(" · ")
}
