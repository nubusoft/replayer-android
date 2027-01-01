// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import com.nubusoft.replayer.catalog.PlaybackPrefs
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.Source
import com.nubusoft.replayer.catalog.TrackCombo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewTest {
    private val prefs = PlaybackPrefs(combos = TrackCombo.defaults("es"))
    private fun file(uri: String, quality: Quality = Quality.FHD, hdr: Boolean = false, languages: List<String> = listOf("es"), size: Long = 10) =
        Source(0, uri, quality, hdr, false, languages, emptyList(), false, size)
    private fun chosen(left: String, vararg files: Source, ahead: Boolean = false, unfit: (String) -> Boolean = { false }) =
        previewFile(left, withLeft(left, files.toList()), prefs, ahead, unfit)?.uri

    /** B227 */
    @Test fun `the file that was left, if it is neither HDR nor above 1080p`() {
        val lighter = file("nebula://a", size = 1)
        for (quality in listOf(Quality.SD, Quality.HD, Quality.FHD)) assertEquals("nebula://x", chosen("nebula://x", lighter, file("nebula://x", quality, languages = listOf("fr"))))
        assertEquals("from Usenet too", "origin:1", chosen("origin:1", lighter, file("origin:1")))
        assertEquals("Origin doesn't list it: its header tells", "origin:1", chosen("origin:1", lighter))
    }

    /** B227 */
    @Test fun `one of 1080p in place of HDR, Dolby Vision or 4K, though there are lighter ones`() {
        val others = arrayOf(file("nebula://sd", Quality.SD, size = 1), file("nebula://hd", Quality.HD, size = 2), file("nebula://fhd", size = 90))
        assertEquals("nebula://fhd", chosen("nebula://x", *others, file("nebula://x", hdr = true)))
        assertEquals("nebula://fhd", chosen("nebula://x", *others, file("nebula://x").copy(hdrFormat = "DV 8")))
        assertEquals("nebula://fhd", chosen("nebula://x", *others, file("nebula://x", Quality.UHD, size = 1)))
        assertEquals("gone from the catalog", "nebula://fhd", chosen("nebula://x", *others))
    }

    /** B227 */
    @Test fun `without one of 1080p, the lightest`() {
        val left = file("nebula://x", hdr = true)
        assertEquals("nebula://hd", chosen(left.uri, left, file("nebula://sd", Quality.SD, size = 5), file("nebula://hd", Quality.HD, size = 4)))
        assertEquals("one of unknown size isn't", "nebula://hd", chosen(left.uri, left, file("nebula://sd", Quality.SD, size = 0), file("nebula://hd", Quality.HD, size = 4)))
    }

    /** B227, B311 */
    @Test fun `between two alike, the user's language`() {
        val left = file("nebula://x", hdr = true)
        val french = file("nebula://fr", languages = listOf("fr"), size = 1)
        assertEquals("nebula://es", chosen(left.uri, left, french, file("nebula://es", size = 80)))
        assertEquals("nebula://small", chosen(left.uri, left, french, file("nebula://es", size = 80), file("nebula://small", size = 20)))
        assertEquals("any if there is no other", "nebula://fr", chosen(left.uri, left, french))
        assertEquals("nebula://es", chosen(left.uri, left, french.copy(quality = Quality.HD), file("nebula://es", Quality.HD, size = 1)))
    }

    /** B227 */
    @Test fun `above 1080p only with nothing lighter`() {
        val left = file("nebula://x", Quality.UHD, size = 50)
        val hdr = file("nebula://hdr", hdr = true)
        assertEquals("nebula://sd", chosen(left.uri, left, file("nebula://sd", Quality.SD, size = 60)))
        assertEquals("nebula://what", chosen(left.uri, left, file("nebula://what", Quality.UNKNOWN)))
        assertEquals("nebula://x", chosen(left.uri, left, hdr))
        assertEquals("nebula://4k", chosen(hdr.uri, hdr, file("nebula://4k", Quality.UHD)))
    }

    /** B227, B328 */
    /** B328 */
    @Test fun `one in 3D only when there is no other`() {
        val threeD = file("nebula://3d").copy(threeD = true, stereo = Stereo(StereoLayout.OVER_UNDER))
        assertEquals("nebula://3d", chosen("nebula://3d", threeD))
        assertEquals("nebula://x", chosen("nebula://3d", threeD, file("nebula://x")))
    }

    @Test fun `none when every file is HDR, Dolby Vision or 3D`() {
        assertNull(chosen("nebula://x", file("nebula://x", hdr = true), file("nebula://dv").copy(hdrFormat = "DV 8"), file("nebula://3d").copy(playable = false, threeD = true)))
    }

    /** B228 */
    @Test fun `another file from Usenet only when there is no other`() {
        val left = file("nebula://x", hdr = true)
        val usenet = file("origin:2", size = 1)
        assertEquals("nebula://sd", chosen(left.uri, left, usenet, file("nebula://sd", Quality.SD, size = 90)))
        assertEquals("not even one above 1080p", "nebula://4k", chosen(left.uri, left, usenet, file("nebula://4k", Quality.UHD)))
        assertEquals("nor when that is the one that was left", "nebula://x", chosen(left.uri, file(left.uri, Quality.UHD), usenet))
        assertEquals("origin:2", chosen(left.uri, left, usenet))
        assertEquals("among them, the same order", "origin:2", chosen(left.uri, left, file("origin:3", Quality.SD), usenet))
        assertEquals("nebula://a", chosen("origin:1", file("origin:1", hdr = true), usenet, file("nebula://a")))
    }

    /** What its own header or its release said, or its provider being off. */
    @Test fun `one that won't do isn't chosen, and the next is`() {
        val files = arrayOf(file("nebula://a", size = 1), file("nebula://b", size = 2))
        assertEquals("nebula://b", chosen("nebula://a", *files) { it == "nebula://a" })
        assertEquals("nebula://a", chosen("origin:1", *files) { it == "origin:1" })
        assertNull(chosen("nebula://a", *files) { true })
    }

    /** B909 */
    @Test fun `a plain file of a server is previewed by itself, unless its name says HDR`() {
        assertEquals("net:a/M/holidays.mkv", chosen("net:a/M/holidays.mkv"))
        assertEquals("above 1080p with nothing lighter", "net:a/M/x 2160p.mkv", chosen("net:a/M/x 2160p.mkv"))
        assertNull(chosen("net:a/M/x HDR.mkv"))
        assertNull("a link that no title lists is gone", chosen("nebula://x"))
    }

    /** B811 */
    @Test fun `nothing of an addon's is previewed`() {
        assertEquals(null, chosen("addon:id/1", file("addon:id/1"), file("addon:id/2")))
        assertEquals("nebula://1", chosen("addon:id/1", file("addon:id/1"), file("nebula://1")))
    }

    /** B812 */
    @Test fun `with its setting on an addon's is, as any other, unless it isn't ready`() {
        val waits = file("addon:id/1").copy(ready = false)
        assertEquals("addon:id/1", chosen("addon:id/1", file("addon:id/1"), file("nebula://1"), ahead = true))
        assertEquals("nebula://1", chosen(waits.uri, waits, file("nebula://1"), ahead = true))
        assertEquals("addon:id/2", chosen(waits.uri, waits, file("addon:id/2"), ahead = true))
        assertNull(chosen(waits.uri, waits, ahead = true))
    }

    @Test fun aFilmThatHasJustClosedWaitsForTheRemote() {
        val w = com.nubusoft.replayer.data.Watching("k", com.nubusoft.replayer.data.Playing(com.nubusoft.replayer.catalog.TitleCard(1, 1, com.nubusoft.replayer.catalog.MediaType.MOVIE, "T", null, null, null, null, Quality.FHD, false), "nebula://a"),
            com.nubusoft.replayer.data.ResumePoint(1, 2), java.time.Instant.EPOCH)
        HomePreview.filmClosed()
        HomePreview.rest(w)
        assertNull(HomePreview.rest)
        HomePreview.moved()
        HomePreview.rest(w)
        assertEquals(w, HomePreview.rest?.watching)
        HomePreview.leave()
        assertNull(HomePreview.rest)
    }
}
