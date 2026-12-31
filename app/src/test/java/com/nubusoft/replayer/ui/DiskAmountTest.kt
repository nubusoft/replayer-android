// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import com.nubusoft.replayer.data.KeptStore
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.decimal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** Standard B32. */
class DiskAmountTest {
    private val before = Locale.getDefault()
    private val language = Playback.language
    /** The device's region never counts. */
    @Before fun spain() { Locale.setDefault(Locale.forLanguageTag("es-ES")); Playback.language = { "en" } }
    @After fun back() { Locale.setDefault(before); Playback.language = language }

    @Test fun `the decimal sign is that of the app's language`() {
        assertEquals("1.5 GB" to "7.0", diskAmount(mb(1536.0)) to decimal(7.0))
        Playback.language = { "es" }
        Locale.setDefault(Locale.US)
        assertEquals("1,5 GB" to "7,0", diskAmount(mb(1536.0)) to decimal(7.0))
    }

    private fun mb(n: Double) = (n * (1 shl 20)).toLong()

    @Test fun `KB below 1000, never 0 for something`() = assertEquals(
        listOf("0 KB", "1 KB", "1 KB", "2 KB", "300 KB", "999 KB", "1 MB"),
        listOf(0, 1, 1023, 1536, 300 shl 10, 999 shl 10, 1000 shl 10).map { diskAmount(it.toLong()) },
    )

    @Test fun `MB below 1000, then GB with a decimal unless it is 0`() {
        assertEquals(
            listOf("1 MB", "850 MB", "999 MB", "1 GB", "1 GB", "1.5 GB", "2 GB", "12.3 GB"),
            listOf(1.0, 850.4, 999.4, 999.5, 1024.0, 1536.0, 2040.0, 12_595.0).map { diskAmount(mb(it)) },
        )
    }

    @Test fun `a limit reads as its name`() = assertEquals(listOf("512 MB", "1 GB", "2 GB", "4 GB"), KeptStore.LIMITS.map(::diskAmount))
}
