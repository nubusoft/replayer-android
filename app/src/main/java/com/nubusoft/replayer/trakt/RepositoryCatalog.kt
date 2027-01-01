// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.SourcePicker
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.player.PlayRequest
import com.nubusoft.replayer.ui.filesOf
import com.nubusoft.replayer.ui.nextEpisode
import java.io.IOException

/** [TraktCatalog] over the catalogs that are on; files are picked as the Play button does. A provider that doesn't answer has nothing for now. */
class RepositoryCatalog(private val repo: CatalogRepository, private val prefs: UserPrefs) : TraktCatalog {
    private fun <T> orNull(block: () -> T?): T? = try { block() } catch (_: IOException) { null }

    override fun card(type: MediaType, tmdbId: Long) = orNull { repo.card(type, tmdbId) }
    override fun told(type: MediaType, tmdbId: Long) = orNull { repo.told(type, tmdbId) }

    override fun playing(type: MediaType, tmdbId: Long, season: Int?, episode: Int?): Playing? = orNull {
        val card = repo.card(type, tmdbId) ?: return@orNull null
        val files = repo.filesOf(Playing(card, "", season, episode)).ifEmpty { return@orNull null }
        SourcePicker.best(files, prefs.playback(repo.originalLanguage(card)), Playback.deviceCaps())?.let { Playing(card, it.uri, season, episode) }
    }

    override fun runtimeMs(type: MediaType, tmdbId: Long): Long? = orNull { repo.card(type, tmdbId)?.let { repo.detail(it.titleId) }?.durationSec?.let { it * 1000L } }

    override fun next(after: Playing, watched: (Int, Int) -> Boolean): Playing? = orNull {
        val choosing = prefs.playback(repo.originalLanguage(after.card))
        generateSequence(nextEpisode(repo, PlayRequest(after.card, after.uri, after.season, after.episode), choosing)) { nextEpisode(repo, it, choosing) }
            .firstOrNull { !watched(it.season!!, it.episode!!) }?.let { Playing(it.card, it.uri, it.season, it.episode) }
    }
}
