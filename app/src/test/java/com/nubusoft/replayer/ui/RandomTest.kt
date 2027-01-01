// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.PlaybackPrefs
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.episodeKey
import com.nubusoft.replayer.nebula.CatalogDb
import com.nubusoft.replayer.player.DeviceAnswers
import com.nubusoft.replayer.player.FileFacts
import com.nubusoft.replayer.player.FileFactsStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B374: which episode of a series is drawn. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class RandomTest {
    @get:Rule val tmp = TemporaryFolder()
    private val library = Library(null) {}

    @Before fun start() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FileFactsStore.init(context)
        Playback.device = DeviceAnswers(context)
        FileFactsStore.put("nebula://dead", FileFacts(Quality.UHD, null, emptyList(), emptyList(), emptyList(), playable = false, tracks = emptyList(), threeD = false))
    }

    /** A series of [seasons] with [each] episodes, whose files don't play here, but for those of [live]. */
    private fun series(seasons: IntRange, each: Int, vararg live: Pair<Int, Int>): CatalogRepository {
        val file = smallCatalog(File(tmp.newFolder(), "nebula.sqlite"), 2)
        CatalogDb.open(file).use { db ->
            db.exec("DELETE FROM rb_episode_links")
            val all = seasons.flatMap { s -> (1..each).map { s to it } }
            db.exec("INSERT INTO rb_episode_links (title_id, url, quality, hdr, remux, file_size, season, episode) VALUES " +
                all.joinToString { (s, e) -> "(2, 'nebula://${if (s to e in live) "live" else "dead"}', '4K', 0, 0, 1, $s, $e)" })
        }
        return checkNotNull(CatalogRepository.open(file))
    }
    private fun CatalogRepository.draw() = randomEpisodeOf(this, library, PlaybackPrefs(), card(2)!!)?.let { it.season to it.episode }

    @Test fun `the one episode of a long series that plays is always the one`() = series(0..39, 50, 23 to 31).use { r ->
        repeat(10) { assertEquals(23 to 31, r.draw()) }
    }

    @Test fun `those not watched go first, and then any`() = series(1..1, 30, 1 to 4, 1 to 9).use { r ->
        val card = r.card(2)!!
        library.setWatched(episodeKey(card, 1, 4), true)
        repeat(20) { assertEquals(1 to 9, r.draw()) }
        library.setWatched(episodeKey(card, 1, 9), true)
        assertEquals(setOf(1 to 4, 1 to 9), List(60) { r.draw() }.toSet())
    }

    @Test fun `a special only if nothing else plays`() {
        series(0..2, 5, 0 to 3, 2 to 1).use { r -> repeat(20) { assertEquals(2 to 1, r.draw()) } }
        series(0..2, 5, 0 to 3).use { r -> assertEquals(0 to 3, r.draw()) }
    }

    @Test fun `nothing comes out of a series with nothing that plays`() = series(0..39, 50).use { r -> assertNull(r.draw()) }
}
