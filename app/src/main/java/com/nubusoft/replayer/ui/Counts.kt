// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.nubusoft.replayer.R

/** The texts with a count that read otherwise when it is exactly 1 (standard F9), each with that form. No text holds two of them. */
private val ONE = mapOf(
    R.string.collection_titles to R.string.collection_titles_one,
    R.string.info_channels to R.string.info_channels_one,
    R.string.info_channels_max to R.string.info_channels_max_one,
    R.string.info_connections to R.string.info_connections_one,
    R.string.info_dropouts to R.string.info_dropouts_one,
    R.string.info_frames_dropped to R.string.info_frames_dropped_one,
    R.string.info_frames_dropped_player to R.string.info_frames_dropped_player_one,
    R.string.info_frames_given to R.string.info_frames_given_one,
    R.string.info_frames_shown to R.string.info_frames_shown_one,
    R.string.info_out_app to R.string.info_out_app_one,
    R.string.info_out_device to R.string.info_out_device_one,
    R.string.info_subtitles_n to R.string.info_subtitles_n_one,
    R.string.minutes_left to R.string.minutes_left_one,
    R.string.network_library_exploring to R.string.network_library_exploring_one,
    R.string.network_library_left_out to R.string.network_library_left_out_one,
    R.string.network_library_unread to R.string.network_library_unread_one,
    R.string.seasons_count to R.string.seasons_count_one,
)

/** Which text says [n] of [id]. */
@StringRes internal fun countForm(@StringRes id: Int, n: Int): Int = ONE.getValue(id).let { if (n == 1) it else id }

fun countText(ctx: Context, @StringRes id: Int, n: Int): String = ctx.getString(countForm(id, n), n)

@Composable fun countText(@StringRes id: Int, n: Int): String = stringResource(countForm(id, n), n)
