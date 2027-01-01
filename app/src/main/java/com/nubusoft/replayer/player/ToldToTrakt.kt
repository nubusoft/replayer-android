// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.nubusoft.replayer.ReplayerApp
import com.nubusoft.replayer.trakt.TraktPlayback

/** What Trakt hears of the playback on screen; null when it hears nothing. */
internal val LocalTraktPlayback = staticCompositionLocalOf<TraktPlayback?> { null }

/** One playback of [req] to Trakt, whatever engines, links and retries [content] goes through (standard B1004). */
@Composable
internal fun ToldToTrakt(req: PlayRequest, content: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext as? ReplayerApp
    val told = remember(req.key) { app?.trakt?.playback(req.key, req.card) }
    DisposableEffect(told) { onDispose { told?.close() } }
    CompositionLocalProvider(LocalTraktPlayback provides told, content = content)
}
