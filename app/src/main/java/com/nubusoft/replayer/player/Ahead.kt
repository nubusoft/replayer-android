// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.nubusoft.replayer.data.Kept
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Preparer
import com.nubusoft.replayer.ui.isTv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** How much of a film is kept from where it will start (docs/preloading.md). */
private const val KEPT_US = 15_000_000L

/** The app's [Preparer]: the link or NZB, what the file's header says, and the seconds from where it was left. */
object Ahead {
    lateinit var preparer: Preparer<Asked>
        private set

    fun init(context: Context, on: () -> Boolean) {
        val app = context.applicationContext
        preparer = Preparer(
            MainScope(), on,
            ask = { w -> runInterruptible(Dispatchers.IO) { askAhead(w.uri, w.season, w.episode) } },
            read = { w, asked, onHeader -> read(app, w.uri, w.fromMs, asked, onHeader) },
            known = FileFactsStore::has,
        )
    }

    /** The setting was turned off. From any thread. */
    fun stop() { Handler(Looper.getMainLooper()).post { preparer.stop() } }

    @OptIn(UnstableApi::class)
    private suspend fun read(context: Context, uri: String, fromMs: Long, asked: Asked, onHeader: () -> Unit) {
        // Mobile data is the user's: the link is all that is asked for.
        if (!isTv(context) && context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) return
        // Of a release with several videos, it isn't known yet which one it will be.
        withFile(context, asked, asked.videos.singleOrNull()) { link ->
            // Of a file of the user's own servers only what it is (standard F141): nothing of it is kept (B911).
            if (link.network != null) { FileFactsStore.read(context, uri, link, null); return@withFile onHeader() }
            val keeping = withContext(Dispatchers.IO) { Keeping(Kept.store) }
            try {
                FileFactsStore.read(context, uri, link, keeping)
                onHeader()
                val source = videoSource(link, videoHttp(), keeping)
                runInterruptible(Dispatchers.IO) { readStretch(link.url, source.createDataSource(), fromMs * 1000, KEPT_US) { !keeping.wantsMore } }
            } finally {
                // A link that opens something else, such as a notice, isn't kept for Play (standard F168).
                if (link.given?.isAnother == true) Playback.forget(uri)
            }
        }
    }
}
