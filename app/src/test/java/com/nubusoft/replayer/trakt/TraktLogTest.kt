// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import android.app.Application
import com.nubusoft.replayer.trakt.FakeTrakt.Companion.reply
import com.nubusoft.replayer.trakt.TraktApi.Companion.movieKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** What the log says of Trakt: how many and why, never a token, a code or a title. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class TraktLogTest {
    @Test fun `from the link to the unlink`() {
        val d = Device(tokens = null)
        d.library.setWatched(movieKey(1), true)
        d.trakt.play(movieKey(2))
        d.trakt.pause(movieKey(3), 50.0)
        d.trakt.pause(movieKey(500), 50.0) // nothing here has it
        d.trakt.before = { c -> if (c.path == "/oauth/device/token") reply(200, d.trakt.tokens()) else null }
        val t = Trakt(d.api, d.sync, d.queue, CoroutineScope(Dispatchers.Unconfined), {}, Dispatchers.Unconfined, { d.mono }, { d.mono += it })
        t.link()
        t.choose(TraktSetup.MERGE)
        d.trakt.before = { c -> if (c.path == "/sync/last_activities") reply(403, """{"error":"invalid_api_key","error_description":"access-1"}""") else null }
        t.syncNow()
        d.trakt.before = { null }
        t.unlink()
        assertEquals(
            listOf(
                "linked",
                "sync started: whole, 0 waiting", "sync ended: 3 received, 1 sent, 1 not playable here, 0 waiting",
                "sync started: whole, 0 waiting", "sync stopped: refused 403 invalid_api_key, 0 received, 0 sent",
                "unlinked",
            ),
            ShadowLog.getLogsForTag("replayer.trakt").map { it.msg },
        )
    }
}
