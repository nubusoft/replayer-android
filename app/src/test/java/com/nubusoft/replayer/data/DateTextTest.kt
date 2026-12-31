// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B485d */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class DateTextTest {
    private val today = LocalDate.of(2027, 1, 1)
    private fun text(day: LocalDate, time: LocalTime = LocalTime.NOON) =
        dayText(ApplicationProvider.getApplicationContext<Context>(), day.atTime(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), today)

    @Test fun `every month in both languages, whatever the device's locale`() {
        val before = Locale.getDefault()
        try {
            for (device in listOf(Locale.FRANCE, Locale.forLanguageTag("ar-EG"), Locale.UK)) {
                Locale.setDefault(device)
                val days = (1..12).map { LocalDate.of(2026, it, 3) }
                assertEquals(
                    "ene feb mar abr may jun jul ago sep oct nov dic".split(' ').map { "3 $it 2026" }, days.map { writtenDate(it, "es") },
                )
                assertEquals(
                    "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(' ').map { "$it 3, 2026" }, days.map { writtenDate(it, "en") },
                )
            }
        } finally { Locale.setDefault(before) }
        assertEquals("27 dic 2026", writtenDate(LocalDate.of(2026, 12, 27), "es"))
        assertEquals("Dec 27, 2026", writtenDate(LocalDate.of(2026, 12, 27), "en"))
    }

    @Config(qualifiers = "es-rES")
    @Test fun `today and yesterday have their names, by the day and not by the hours gone`() {
        assertEquals(
            listOf("hoy", "hoy", "ayer", "ayer", "30 dic 2026"),
            listOf(text(today), text(today, LocalTime.MIN), text(today.minusDays(1), LocalTime.MAX), text(today.minusDays(1), LocalTime.MIN), text(today.minusDays(2), LocalTime.MAX)),
        )
        // A clock put back since.
        assertEquals("2 ene 2027", text(today.plusDays(1)))
    }

    /** British English writes the day first; the app has one English. */
    @Config(qualifiers = "en-rGB")
    @Test fun `the region doesn't change it`() {
        assertEquals(listOf("today", "yesterday", "Dec 30, 2026"), listOf(0L, 1, 2).map { text(today.minusDays(it)) })
    }
}
