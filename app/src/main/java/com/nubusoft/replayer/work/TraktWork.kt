// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nubusoft.replayer.ReplayerApp
import java.util.concurrent.TimeUnit

/** Another try at a Trakt sync that left something undone, once there is a network (any: it is a few KB). How long it waits is TraktSync's to say. */
object TraktWork {
    private const val NAME = "trakt-sync"

    /** [after]: asked for by the one that is running, which doesn't count as waiting. */
    fun schedule(context: Context, delaySec: Long, after: Boolean = false) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            NAME, if (after) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<TraktWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delaySec, TimeUnit.SECONDS).build(),
        )
    }
}

class TraktWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as ReplayerApp
        app.startup.join()
        val trakt = app.trakt ?: return Result.success()
        if (!trakt.run(read = true)) TraktWork.schedule(app, trakt.waitSec.coerceAtLeast(LEAST_SEC), after = true)
        return Result.success()
    }

    private companion object {
        /** Without a wait of its own, as after an answer that made no sense. */
        const val LEAST_SEC = 3600L
    }
}
