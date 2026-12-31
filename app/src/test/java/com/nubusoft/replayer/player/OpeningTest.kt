// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@androidx.media3.common.util.UnstableApi
class OpeningTest {
    @Test fun `an unknown one is the soft one`() {
        for (o in Opening.entries) assertEquals(o, Opening.of(o.id))
        for (bad in listOf(null, "", "drums", "SOFT")) assertEquals(Opening.SOFT, Opening.of(bad))
    }

    @Test fun `a random one always sounds and isn't always the same`() {
        val drawn = List(200) { Opening.RANDOM.draw() }.toSet()
        assertTrue(drawn.size > 1 && drawn.all { it in Opening.SOUNDS })
        assertEquals(Opening.SILENT, Opening.SILENT.draw())
    }

    @Test fun `each one that sounds has its file and no other is shipped`() =
        assertEquals(Opening.SOUNDS.flatMap { listOf("${it.id}.mka", "${it.id}-surround.mka") }.toSet(), File("src/main/assets/openings").list()!!.toSet())

    /** B165 */
    @Test fun `in as many channels as the output says it takes`() {
        assertEquals(listOf(8, 8, 6, 6, 2, 2, 2), listOf(
            pcmChannels(8, false, false), pcmChannels(2, true, true), pcmChannels(6, false, false), pcmChannels(null, true, false),
            pcmChannels(2, false, false), pcmChannels(null, false, false), pcmChannels(0, false, false)))
        val five = fiveMix()
        fun row(from: Int) = List(6) { five.getMixingCoefficient(from, it) }
        assertEquals(listOf(0f, 0f, 1f, 0f, 0f, 0f), row(2))
        assertEquals("behind joins the side", listOf(listOf(0f, 0f, 0f, 0f, 0.7071f, 0f), listOf(0f, 0f, 0f, 0f, 1f, 0f)), listOf(row(4), row(6)))
    }
}
