// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import com.nubusoft.replayer.data.ResumePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** B601 and B665 of the shared standard: when the resume question is asked, and where playback starts. */
class StartPositionTest {
    private val left = ResumePoint(600_000, 2_400_000)

    @Test fun `an episode chosen by hand asks when it was left halfway`() {
        assertNull(startPosition(left, resumeDirectly = false, fromStart = false))
    }

    @Test fun `continue watching goes on from where it was left`() {
        assertEquals(600_000L, startPosition(left, resumeDirectly = true, fromStart = false))
    }

    @Test fun `without a resume point it starts from the beginning`() {
        assertEquals(0L, startPosition(null, resumeDirectly = false, fromStart = false))
    }

    @Test fun `an episode that starts by itself never asks and starts from the beginning`() {
        assertEquals(0L, startPosition(left, resumeDirectly = false, fromStart = true))
        assertEquals(0L, startPosition(null, resumeDirectly = false, fromStart = true))
    }

    /** F7 */
    @Test fun `two files are as long as each other within 60 seconds, and only if both say`() {
        assertEquals(true, sameLength(7_200_000, 7_260_000))
        assertEquals(true, sameLength(7_260_000, 7_200_000))
        assertEquals(false, sameLength(7_200_000, 7_260_001))
        for ((a, b) in listOf(null to 7_200_000L, 7_200_000L to null, 0L to 0L, 0L to 4_000L)) {
            assertEquals("$a, $b", false, sameLength(a, b))
            assertEquals("not known to differ (B227): $a, $b", false, otherCut(a, b))
        }
        assertEquals(false, otherCut(7_200_000, 7_260_000))
        assertEquals(true, otherCut(7_200_000, 7_260_001))
    }
}
