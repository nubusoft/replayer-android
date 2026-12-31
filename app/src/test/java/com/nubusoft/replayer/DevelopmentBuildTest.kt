// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.picturesHttp
import com.nubusoft.replayer.net.USER_AGENT
import com.nubusoft.replayer.net.httpRequest
import com.nubusoft.replayer.net.userAgentOf
import com.nubusoft.replayer.player.videoHttpFactory
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/** F8: a development build is another app beside the released one. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DevelopmentBuildTest {
    @Test fun `it has its own id and name`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("com.nubusoft.replayer.dev", context.packageName)
        assertEquals("Replayer dev", context.applicationInfo.loadLabel(context.packageManager).toString())
    }

    /** F173 */
    @Test fun `it tells servers so, wherever it asks`() {
        assertEquals("replayer-android/1.0.0", userAgentOf("com.nubusoft.replayer", "1.0.0"))
        assertEquals("replayer-android-dev/1.0.0", userAgentOf("com.nubusoft.replayer.dev", "1.0.0"))
        assertEquals("replayer-android-dev/${BuildConfig.VERSION_NAME}", USER_AGENT)
        Playback.secrets = Secrets(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("agent", Context.MODE_PRIVATE))
        assertEquals(USER_AGENT, Playback.resolverConfig().userAgent)
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val said = Collections.synchronizedList(ArrayList<String>())
            thread(isDaemon = true) {
                while (true) (try { server.accept() } catch (_: IOException) { return@thread }).use { s ->
                    s.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.filter { it.startsWith("User-Agent", ignoreCase = true) }.forEach { said += it.substringAfter(": ") }
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
            val url = "http://127.0.0.1:${server.localPort}/"
            httpRequest(url, ByteArrayOutputStream(), 10, allowHttp = true)
            picturesHttp().newCall(Request.Builder().url(url).build()).execute().close()
            videoHttpFactory().createDataSource().run { open(DataSpec(Uri.parse(url))); close() }
            assertEquals(List(3) { USER_AGENT }, said.toList())
        }
    }

    @Test fun `its icon and banner are marked`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationInfo
        assertEquals(listOf("ic_launcher_dev", "banner_dev"), listOf(app.icon, app.banner).map(context.resources::getResourceEntryName))
    }
}
