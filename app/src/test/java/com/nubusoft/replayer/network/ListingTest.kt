// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListingTest {
    private fun file(name: String, size: Long? = 1) = ServerEntry(FileName(name), false, size)
    private fun folder(name: String) = ServerEntry(FileName(name), true, null)
    private fun names(vararg entries: ServerEntry) = listing(entries.toList()).files.map { it.name.text }

    /** B902 */
    @Test fun `folders go first, each in natural order`() {
        assertEquals(
            listOf("Cine", "series", "Temporada 2", "Temporada 10", "a1.mkv", "A02.mkv", "a10.mkv", "b.mp3"),
            names(file("a10.mkv"), folder("Temporada 10"), file("b.mp3"), folder("series"), file("A02.mkv"), folder("Temporada 2"), file("a1.mkv"), folder("Cine")),
        )
        val long = "9".repeat(40)
        assertEquals(listOf("8.mkv", "$long.mkv", "1$long.mkv"), names(file("1$long.mkv"), file("$long.mkv"), file("8.mkv")))
    }

    /** B902 */
    @Test fun `only video and sound are listed, whatever the case of their ending`() {
        assertEquals(listOf("a.MKV", "b.Flac", "c.m2ts"), names(file("a.MKV"), file("b.Flac"), file("c.m2ts"), file("d.srt"), file("e.iso"), file("mkv"), file(".f.mkv"), folder(".git")))
        assertEquals(listOf(FileKind.VIDEO, FileKind.AUDIO), listing(listOf(file("a.ts"), file("b.wav"))).files.map { it.kind })
        assertEquals("also what this device may not play", listOf("a.flv", "b.aiff", "c.AIF", "d.wma"), names(file("a.flv"), file("b.aiff"), file("c.AIF"), file("d.wma")))
    }

    /** F135 */
    @Test fun `names that can't be safe are left out, and unreadable ones shown`() {
        assertEquals(emptyList<String>(), names(folder("."), folder(".."), folder(""), folder("a/b"), file("a\nb.mkv"), file("a/../b.mkv")))
        assertEquals("1024 bytes at the most, not characters", listOf("é".repeat(510) + ".mkv"), names(file("é".repeat(510) + ".mkv"), file("é".repeat(511) + ".mkv"), folder("x".repeat(1025))))
        val odd = ServerEntry(FileName(byteArrayOf('a'.code.toByte(), 0xF1.toByte()) + ".mkv".toByteArray()), false, -5)
        val listed = listing(listOf(odd)).files.single()
        assertEquals("a\uFFFD.mkv", listed.name.text)
        assertNull(listed.size)
    }

    /** B902 */
    @Test fun `ten thousand entries at most`() {
        val all = List(MAX_ENTRIES + 1) { file("$it.mkv") }
        assertEquals(MAX_ENTRIES to true, listing(all).let { it.files.size to it.more })
        assertFalse(listing(all.drop(1)).more)
    }

    /** B907 */
    @Test fun `the subtitles beside a video are the ones with its name`() {
        val found = subtitlesOf(FileName("Film.2020.mkv"), listOf(
            file("Film.2020.mkv"), file("Film.2020.srt"), file("Film.2020.es.srt"), file("Film.2020.spa.forced.ASS"), file("Film.2020.sdh.en.vtt"),
            file("Film.2020.director.ssa"), file("Film.2020b.srt"), file("Film.srt"), file("Film.2020.txt"), file("Film.2020.fr.srt", MAX_SUBTITLE_BYTES + 1L), folder("Film.2020.it.srt"),
        ))
        assertEquals(
            setOf("Film.2020.srt null", "Film.2020.es.srt es", "Film.2020.spa.forced.ASS spa forced", "Film.2020.sdh.en.vtt en sdh", "Film.2020.director.ssa null"),
            found.map { it.name.text + " " + it.language + (if (it.forced) " forced" else "") + (if (it.hearing) " sdh" else "") }.toSet(),
        )
        assertEquals(MAX_SUBTITLES, subtitlesOf(FileName("a.mkv"), List(30) { file("a.$it.srt") }).size)
    }

    /** F133 */
    @Test fun `an address leads back to its file`() {
        val id = "00000000-0000-0000-0000-000000000001"
        val address = NetworkAddress(id, listOf(FileName("Año: 100%"), FileName("1:2.mkv")))
        assertEquals("net:$id/Año%3A 100%25/1%3A2.mkv", address.toString())
        assertEquals(address, NetworkAddress.parse(address.toString()))
        val odd = NetworkAddress(id, listOf(FileName(byteArrayOf(0xF1.toByte()) + "o%.mkv".toByteArray())))
        assertEquals("net:$id/%F1o%25.mkv", odd.toString())
        assertEquals(odd, NetworkAddress.parse(odd.toString()))
        for (wrong in listOf("nebula://1", "net:$id", "net:$id/", "net:$id/a//b", "net:$id/..", "net:$id/a%2", "net:$id/a%2Fb")) assertNull(wrong, NetworkAddress.parse(wrong))
        assertTrue(NetworkAddress.isOne("net:$id/a"))
    }
}
