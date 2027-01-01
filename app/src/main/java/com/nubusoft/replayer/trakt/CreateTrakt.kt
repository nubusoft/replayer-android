// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import android.content.Context
import androidx.core.content.edit
import com.nubusoft.replayer.ReplayerApp
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.net.USER_AGENT
import com.nubusoft.replayer.net.httpApi
import com.nubusoft.replayer.work.TraktWork
import kotlinx.coroutines.CoroutineScope

/** More than any page of a list with its details. */
private const val MAX_BYTES = 32L shl 20

/** What links [app] to Trakt, or null in a build without a client id (standard B993). */
internal fun createTrakt(app: ReplayerApp, scope: CoroutineScope, clientId: String = TRAKT_CLIENT_ID): Trakt? {
    if (clientId.isEmpty()) return null
    val tokens = object : TokenStore {
        override fun load() = Playback.secrets.trakt()?.let(TraktTokens::fromJson)
        override fun save(tokens: TraktTokens?) = Playback.secrets.setTrakt(tokens?.toJson())
    }
    val api = TraktApi(clientId, USER_AGENT, { method, url, headers, json -> httpApi(method, url, json, MAX_BYTES, headers, TRAKT_HEADERS) }, tokens)
    // Two files: the queue is small and written often, and what was last read of Trakt is large and written after a sync.
    val queued = app.getSharedPreferences("trakt", Context.MODE_PRIVATE)
    val read = app.getSharedPreferences("trakt_snapshot", Context.MODE_PRIVATE)
    val queue = TraktQueue(queued.getString("json", null), { queued.edit { putString("json", it) } })
    lateinit var created: Trakt
    val sync = TraktSync(
        api, app.library, queue, { read.getString("json", null) }, { read.edit { putString("json", it) } },
        catalog = { app.catalog.titles?.let { RepositoryCatalog(it, app.userPrefs) } }, due = { created.send() },
        episodeIds = queued.getString("episodes", null), persistEpisodeIds = { queued.edit { putString("episodes", it) } },
    )
    created = Trakt(api, sync, queue, scope, retryLater = { TraktWork.schedule(app, it) })
    return created
}
