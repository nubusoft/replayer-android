// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CleanKeyTest {
    /** A key saved with a line break inside made every film fail with "NETWORK: IllegalArgumentException". */
    @Test fun dropsWhatPastingAdds() {
        for (pasted in listOf("abc123", " abc123\n", "abc\n123", "abc\r\n123", "abc 123", "abc\t123", "abc\u00a0123", "\ufeffabc123", "abc123\u200b", "abc\u0000123")) {
            assertEquals("abc123", cleanKey(pasted))
        }
    }

    @Test fun keepsEverythingElse() {
        val token = "eyJhbGciOi.J9_a-b.C+/="
        assertEquals(token, cleanKey(token))
    }

    /** B19 */
    @Test fun aFieldTakesNoControlCharactersNorMoreThan2048() {
        assertEquals("a b ñ 日本", cleanText("a b\n\t\u0000 ñ\u007f\u0085 日本"))
        assertEquals(2048, cleanText("x".repeat(3000)).length)
        assertEquals("😀".repeat(2048), cleanText("😀".repeat(2049)))
        assertEquals("119", cleanText("-1a1.9 ٣", number = true))
    }

    @Test fun nothingLeftMeansNoKey() {
        assertEquals("", cleanKey(null))
        assertEquals("", cleanKey(" \n"))
    }
}
