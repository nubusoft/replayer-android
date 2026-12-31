// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class PlayerSessionTest {
    private val card = TitleCard(1, 2, MediaType.SERIES, "Dark", 2017, "/p.jpg", "/b.jpg", null, Quality.FHD, false)
    private val secret = "https://cdn.example/dl/token123/file.mkv"

    @Test fun episodeShowsSeriesAndNumber() {
        val info = sessionInfo(PlayRequest(card, secret, season = 1, episode = 3))
        assertEquals(SessionInfo("Dark", "S01E03", "https://image.tmdb.org/t/p/w1280/b.jpg"), info)
    }

    @Test fun filmShowsYearAndFallsBackToPoster() {
        val info = sessionInfo(PlayRequest(card.copy(type = MediaType.MOVIE, backdropPath = null), secret))
        assertEquals(SessionInfo("Dark", "2017", "https://image.tmdb.org/t/p/w500/p.jpg"), info)
    }

    @Test fun untrustedImagePathsAndTheFileUrlNeverLeak() {
        val info = sessionInfo(PlayRequest(card.copy(backdropPath = "https://evil/x.jpg", posterPath = null, year = null), secret))
        assertNull(info.artworkUrl)
        assertNull(info.subtitle)
        assertFalse(info.toString().contains("token123"))
    }
}

/** Standard B649, for what comes from outside: a headset, Assistant, the system's own controls. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SessionSeeksTest {
    private class Film : SimpleBasePlayer(Looper.getMainLooper()) {
        var at = 60_000L
        var ready = true
        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("x").setMediaItem(MediaItem.EMPTY).setDurationUs(3_600_000_000).setIsSeekable(true).build()))
            .setPlaybackState(STATE_READY).setPlayWhenReady(ready, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs { at }.build()
        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> { at = positionMs; return Futures.immediateVoidFuture() }
        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> { ready = playWhenReady; return Futures.immediateVoidFuture() }
    }

    @Test fun nothingSeeksBeforeTheFirstPicture() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val film = Film()
        var started = false
        val session = MediaSession.Builder(context, StillUntilStarted(film) { started }).build()
        val connecting = MediaController.Builder(context, session.token).buildAsync()
        fun settle() = shadowOf(Looper.getMainLooper()).idle()
        settle()
        val outside = connecting.get()
        for (seek in listOf<() -> Unit>({ outside.seekTo(5_000) }, outside::seekForward, outside::seekBack)) {
            started = false
            film.at = 60_000
            seek(); settle()
            assertEquals(60_000L, film.at)
            started = true
            seek(); settle()
            assertFalse("it seeks once it plays", film.at == 60_000L)
        }
        started = false
        outside.pause(); settle()
        assertFalse("pausing is never refused", film.ready)
        outside.release(); session.release()
    }
}
