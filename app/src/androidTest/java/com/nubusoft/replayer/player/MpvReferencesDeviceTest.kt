// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.nubusoft.replayer.nebula.ResolvedLink
import fi.iki.elonen.NanoHTTPD
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Test

/** F175 with the real mpv: a file that names other addresses opens none of them, and fails. Nothing sounds. */
@UnstableApi
class MpvReferencesDeviceTest {
    private val asked = Collections.synchronizedList(ArrayList<String>())
    private val server = object : NanoHTTPD("127.0.0.1", 0) {
        val other get() = "http://127.0.0.1:$listeningPort/other"
        val files get() = mapOf(
            "m3u" to "#EXTM3U\n$other\n",
            "hls" to "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\n$other\n#EXT-X-ENDLIST\n",
            "master" to "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\n$other\n",
            "pls" to "[playlist]\nFile1=$other\nNumberOfEntries=1\n",
            "edl" to "# mpv EDL v0\n$other,0,5\n",
            "concat" to "ffconcat version 1.0\nfile '$other'\n",
            "cue" to "FILE \"$other\" WAVE\n  TRACK 01 AUDIO\n    INDEX 01 00:00:00\n",
        )
        override fun serve(session: IHTTPSession): Response {
            asked += session.uri
            val body = files[session.uri.drop(1)]?.toByteArray() ?: silence
            return newFixedLengthResponse(Response.Status.OK, "application/octet-stream", body.inputStream(), body.size.toLong())
        }
    }

    /** Two seconds of it, as WAV. */
    private val silence = ByteBuffer.allocate(44 + 32_000).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + 32_000).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(8000).putInt(16_000).putShort(2).putShort(16).put("data".toByteArray()).putInt(32_000).array()

    @Test fun nothingThatAFileNamesIsOpened() {
        server.start()
        val on = InstrumentationRegistry.getInstrumentation()
        try {
            for (name in server.files.keys + "silence") {
                asked.clear()
                val url = "http://127.0.0.1:${server.listeningPort}/$name"
                val surface = Surface(SurfaceTexture(0))
                val holder = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SurfaceHolder::class.java)) { _, m, _ -> if (m.name == "getSurface") surface else null } as SurfaceHolder
                lateinit var player: MpvPlayer
                on.runOnMainSync { player = MpvPlayer(on.targetContext); player.surfaceCreated(holder); player.load(ResolvedLink(url, null), 0, MediaItem.fromUri(url)) }
                var error: PlaybackException? = null
                val until = SystemClock.elapsedRealtime() + 15_000
                var length = 0L
                while (error == null && length <= 0 && SystemClock.elapsedRealtime() < until) { SystemClock.sleep(100); on.runOnMainSync { error = player.playerError; length = player.duration } }
                SystemClock.sleep(500)
                on.runOnMainSync { player.surfaceDestroyed(holder); player.release() }
                assertEquals(name, setOf("/$name"), asked.toSet())
                assertEquals("$name fails", name != "silence", error != null)
            }
        } finally { server.stop() }
    }
}
