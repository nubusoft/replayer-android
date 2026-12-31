// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import com.nubusoft.replayer.data.Playback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LightTest {
    /** As Media3 writes it: the type, eight chromaticities, and the four brightnesses. */
    private fun info(masteredTo: Int, masteredFrom: Int, peak: Int, average: Int) = ByteArray(25).also { bytes ->
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).position(17)
            .let { it as ByteBuffer }.putShort(masteredTo.toShort()).putShort(masteredFrom.toShort()).putShort(peak.toShort()).putShort(average.toShort())
    }

    @Test fun `reads the file's own brightness`() {
        assertEquals(Light(812.0, 143.0, null, 4000.0), staticLight(info(4000, 0, 812, 143)))
        assertEquals("above what a signed number holds", 40_000.0, staticLight(info(40_000, 0, 1, 1))!!.masteredTo!!, 0.0)
    }

    @Test fun `what Media3 makes up is not shown`() {
        assertEquals(Light(null, null, null, 1000.0), staticLight(info(1000, 0, 1000, 200)))
        assertEquals(Light(1000.0, 180.0, null, 1000.0), staticLight(info(1000, 0, 1000, 180)))
    }

    @Test fun `without it nothing is said`() {
        assertNull(staticLight(null))
        assertNull(staticLight(ByteArray(3)))
    }

    @Test fun `nits have only the decimals they need`() {
        val before = Playback.language
        try {
            Playback.language = { "es" }
            assertEquals(listOf("0,005", "0,0001", "1000"), listOf(0.005, 0.0001, 1000.0).map(::nitsLabel))
        } finally { Playback.language = before }
    }

    @Test fun `only sound made of objects loses something`() {
        assertEquals("Dolby Atmos", objectSound("audio/eac3-joc", null))
        assertEquals("Dolby Atmos", objectSound(null, "Dolby TrueHD + Dolby Atmos"))
        assertEquals("DTS:X", objectSound(null, "DTS-HD MA + DTS:X"))
        assertNull(objectSound("audio/true-hd", null))
    }
}
