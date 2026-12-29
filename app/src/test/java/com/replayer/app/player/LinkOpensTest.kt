// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.player

import com.replayer.app.nebula.ResolvedLink
import android.app.Application
import fi.iki.elonen.NanoHTTPD
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B809: whether a kept link still opens its file. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class LinkOpensTest {
    private val ranges = mutableListOf<String?>()
    private val server = object : NanoHTTPD("127.0.0.1", 0) {
        override fun serve(session: IHTTPSession): Response {
            ranges += session.headers["range"]
            val status = session.uri.drop(1).toInt()
            return newFixedLengthResponse(object : Response.IStatus {
                override fun getDescription() = "$status Test"
                override fun getRequestStatus() = status
            }, "video/x-matroska", "a")
        }
    }

    @Before fun start() = server.start()
    @After fun stop() = server.stop()

    private fun opens(status: Int) = linkOpens(ResolvedLink("http://127.0.0.1:${server.listeningPort}/$status", null))

    @Test fun `only what B610 names is a dead link`() {
        assertTrue(opens(206))
        assertEquals("no more than its first byte", listOf<String?>("bytes=0-0"), ranges)
        assertTrue("a server that knows no ranges", opens(200))
        for (status in listOf(401, 403, 404, 410, 429, 500, 502, 503)) assertFalse("$status", opens(status))
        assertTrue("the player will say what is wrong", opens(451))
        val gone = server.listeningPort
        server.stop()
        assertFalse("no connection", linkOpens(ResolvedLink("http://127.0.0.1:$gone/206", null)))
    }
}
