// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPlacesTest {
    private fun file(name: String, kind: FileKind = FileKind.VIDEO) = ListedFile(FileName(name), kind, 1)
    private val shown = listOf(file("Extras", FileKind.FOLDER), file("1.mkv"), file("2.mkv"), file("3.mp3", FileKind.AUDIO))

    /** B904 */
    @Test fun `the folder above is on the one just left, up to the starting one`() {
        val place = NetworkPlaces().of("a")
        place.enter(FileName("Films")); place.enter(FileName("Old"))
        assertNull(place.row)
        assertTrue(place.leave())
        assertEquals(listOf(FileName("Films")) to FileName("Old"), place.folder to place.row)
        assertTrue(place.leave())
        assertFalse(place.leave())
        assertEquals(FileName("Films"), place.row)
    }

    /** B914 */
    @Test fun `from a favourite one goes up as from any folder`() {
        val place = NetworkPlaces().of("a")
        place.enter(FileName("Music")); place.row = FileName("x")
        place.go(listOf(FileName("Films"), FileName("Old")))
        assertNull(place.row)
        assertTrue(place.leave())
        assertEquals(listOf(FileName("Films")) to FileName("Old"), place.folder to place.row)
    }

    /** B908 */
    @Test fun `a file that ends leaves the next one, or itself when it is the last`() {
        fun after(name: String) = NetworkPlaces.after(FileName(name), shown).text
        assertEquals("2.mkv", after("1.mkv"))
        assertEquals("3.mp3", after("2.mkv"))
        assertEquals("3.mp3", after("3.mp3"))
        val places = NetworkPlaces()
        places.of("a").enter(FileName("Films"))
        // One of another folder, played from Continue watching.
        places.ended("net:a/Other/1.mkv", shown)
        assertNull(places.of("a").row)
        places.ended("net:a/Films/1.mkv", shown)
        assertEquals(FileName("2.mkv"), places.of("a").row)
    }
}
