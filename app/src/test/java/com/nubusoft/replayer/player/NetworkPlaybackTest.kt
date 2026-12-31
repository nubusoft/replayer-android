// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.network.Connections
import com.nubusoft.replayer.network.FailureReason
import com.nubusoft.replayer.network.FakeFiles
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class NetworkPlaybackTest {
    private val server = NetworkServer(Protocol.WEBDAV, "nas.test", id = "a", name = "NAS", user = "u", password = "secret")
    private val video = ByteArray(5000) { it.toByte() }
    private val srt = "1\n00:00:01,000 --> 00:00:02,000\n{\\i1}Hola\n".toByteArray()
    private val files = FakeFiles(mapOf(
        "Films/Holiday.mkv" to video, "Films/Holiday.es.srt" to srt, "Films/Holiday.en.forced.vtt" to "no header".toByteArray(), "Films/Other.srt" to srt,
    ))
    private val connections = Connections { _, _ -> files }
    private fun link(uri: String = "net:a/Films/Holiday.mkv") = networkLink(uri, listOf(server), connections)

    private fun read(link: ResolvedLinkSource, uri: String): ByteArray {
        val source = link.createDataSource()
        source.open(DataSpec(Uri.parse(uri)))
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(700)
        while (true) { val n = source.read(buffer, 0, buffer.size); if (n == C.RESULT_END_OF_INPUT) break; out.write(buffer, 0, n) }
        source.close()
        return out.toByteArray()
    }

    @Before fun init() = FileFactsStore.init(ApplicationProvider.getApplicationContext())

    /** B906, B911 */
    @Test fun `a file plays from its server and nothing of it is kept`() {
        val link = link()
        assertEquals(listOf(NETWORK_URL, "Holiday.mkv", "NAS", null), listOf(link.url, link.filename, link.via, link.keptAs))
        assertArrayEquals(video, read(videoSource(link, { error("not over HTTP") }), link.url))
        assertEquals(5000L, link.network!!.size)
        assertFalse(listOf("nas.test", "secret", "Films").any { it in link.network.toString() })
    }

    /** B907 */
    @Test fun `the subtitles beside it are its tracks, and a broken one doesn't stop it`() {
        val link = link()
        val byLanguage = link.beside.associateBy { it.file.language }
        assertEquals(setOf("es", "en"), byLanguage.keys)
        assertArrayEquals(srt, byLanguage.getValue("es").bytes())
        assertEquals("WEBVTT\n\n", String(byLanguage.getValue("en").bytes()))
        val forMpv = byLanguage.getValue("es").let { s -> { read(s.cleanSource(), s.uri.toString()).decodeToString() } }
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\n<i>Hola</i>\n\n\n", forMpv())
        files.failures += NetworkFailure(FailureReason.DENIED)
        assertEquals("never empty", "\n", forMpv())
        files.failures += NetworkFailure(FailureReason.DENIED)
        assertEquals("\n", String(byLanguage.getValue("es").bytes()))
        val source = { BesideDataSource(videoSource(link, { error("not over HTTP") }), link.beside) }
        assertArrayEquals(srt, read(source, byLanguage.getValue("es").uri.toString()))
        assertArrayEquals(video, read(source, link.url))
        val configured = mediaItem(link, PlayRequest(com.nubusoft.replayer.ui.playRequest("a", listOf(com.nubusoft.replayer.network.FileName("x.mkv"))).card, "net:a/x.mkv")).with(link.beside)
        assertEquals(link.beside.map { it.id }, configured.localConfiguration!!.subtitleConfigurations.map { it.id })
        assertTrue(configured.localConfiguration!!.subtitleConfigurations.single { it.language == "en" }.selectionFlags and C.SELECTION_FLAG_FORCED != 0)
    }

    @Test fun `a track's id is the same alone or among other sources`() {
        assertEquals(listOf("3", "3", "beside0", "1/257"), listOf("3", "0:3", "1:beside0", "1/257").map(::ownTrackId))
    }

    /** F134 */
    @Test fun `what is gone says so at once`() {
        for (uri in listOf("net:b/Films/Holiday.mkv", "net:a/Films/Gone.mkv", "net:a/Nowhere/Holiday.mkv")) {
            assertEquals(uri, FailureReason.PATH, assertThrows(NetworkFailure::class.java) { link(uri) }.reason)
        }
    }
}

private typealias ResolvedLinkSource = androidx.media3.datasource.DataSource.Factory
