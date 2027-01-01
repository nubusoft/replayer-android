// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import android.text.format.DateFormat
import com.nubusoft.replayer.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/** What can be chosen as the app's own language, by its tag: the device's, or one of those it speaks. */
internal val APP_LANGUAGES = listOf("", "es", "en")

/** The language the app speaks now, as Android picks it: "es", or "en" for whoever has neither. */
fun appLanguage(context: Context): String {
    val chosen = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) null
        else context.getSystemService(LocaleManager::class.java)?.let { m -> m.applicationLocales.takeUnless { it.isEmpty } ?: m.systemLocales }
    return spoken(chosen ?: Resources.getSystem().configuration.locales)
}

/** What others are asked for their texts in (TMDB, the resolver): the app's language, never the device's (B485). */
internal fun askedLanguage(app: String): String = if (app == "es") "es-ES" else "en-US"

internal fun spoken(locales: LocaleList): String =
    (0 until locales.size()).map { locales[it].language }.firstOrNull { it == "es" || it == "en" } ?: "en"

/** [n] with [digits] decimals, and the decimal sign of the app's language, not of the device's region (B32). */
internal fun decimal(n: Double, digits: Int = 1): String = String.format(Locale.forLanguageTag(Playback.language()), "%.${digits}f", n)

/** The short months of each language, as they are written on screen: Android's own have changed between versions (B485d). */
internal fun months(language: String): List<String> =
    (if (language == "es") "ene feb mar abr may jun jul ago sep oct nov dic" else "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec").split(' ')

/** "27 dic 2026" or "Dec 27, 2026", in the app's [language], never the device's (B485d). */
internal fun writtenDate(day: LocalDate, language: String): String {
    val month = months(language)[day.monthValue - 1]
    return if (language == "es") "${day.dayOfMonth} $month ${day.year}" else "$month ${day.dayOfMonth}, ${day.year}"
}

/** The day of [atMs] for the screen: today and yesterday by their names, any other as [writtenDate] (B485d). */
internal fun dayText(context: Context, atMs: Long, today: LocalDate = LocalDate.now()): String =
    when (val day = Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()).toLocalDate()) {
        today -> context.getString(R.string.date_today)
        today.minusDays(1) -> context.getString(R.string.date_yesterday)
        else -> writtenDate(day, appLanguage(context))
    }

/** The moment [at] for the screen: of today only the time, as the device writes it (12 or 24 hours), and of any other day [dayText] too (B996). */
internal fun momentText(context: Context, at: Instant, today: LocalDate = LocalDate.now()): String {
    val time = DateFormat.getTimeFormat(context).format(Date.from(at))
    return if (at.atZone(ZoneId.systemDefault()).toLocalDate() == today) time else dayText(context, at.toEpochMilli(), today) + ", " + time
}
