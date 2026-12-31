// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.content.Context
import android.content.res.Configuration
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.SourceInfo
import com.nubusoft.replayer.data.appLanguage
import java.util.Locale

/**
 * A language's name wherever a track's or a file's language is named (B633): in the app's language, not the device's,
 * with a capital, and the variants with their region ("Español (España)", "Portugués (Brasil)", "Chino (simplificado)").
 * [tag] is a BCP 47 tag or an ISO 639-2 code; [label], the track's own name, decides with it as it does when the track is
 * chosen ([SourceInfo.trackLanguage], F114). Null: it doesn't say. The code itself where nobody has a name for it.
 */
fun languageName(context: Context, tag: String?, label: String? = null): String? {
    val written = tag.orEmpty().lowercase().split('-', '_')
    val parts = (OTHER_CODES[written[0]] ?: written[0]).split('-') + written.drop(1)
    val code = SourceInfo.trackLanguage(parts.joinToString("-"), label) ?: return null
    val locale = Locale.forLanguageTag(appLanguage(context))
    val where = parts.drop(1)
    val variant = when {
        // `SourceInfo` calls any region but Spain Latin American; here only America's is, or what is called so without one.
        code == SourceInfo.LATIN_AMERICAN && (where.any { it in AMERICA } || SourceInfo.trackLanguage(parts[0], label) == code) -> R.string.language_es_419
        code == "es" || code == SourceInfo.LATIN_AMERICAN -> R.string.language_es_es
        code == "pt" && "br" in where -> R.string.language_pt_br
        code == "pt" -> R.string.language_pt_pt
        code == "zh" && where.any { it in SIMPLIFIED } -> R.string.language_zh_hans
        code == "zh" && where.any { it in TRADITIONAL } -> R.string.language_zh_hant
        else -> null
    }
    // The context's own words may be in another language than the app's (the application's, on some versions).
    if (variant != null) return context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) }).getString(variant)
    val language = TWO_LETTERS[code] ?: code
    return Locale.forLanguageTag(language).getDisplayLanguage(locale).takeIf { it.isNotBlank() && it != language }?.replaceFirstChar { it.titlecase(locale) } ?: code
}

/** Latin America and the countries of America that Unicode's CLDR has a Spanish for. */
private val AMERICA = setOf(
    "419", "ar", "bo", "br", "bz", "cl", "co", "cr", "cu", "do", "ec", "gt", "hn", "mx", "ni", "pa", "pe", "pr", "py", "sv", "us", "uy", "ve",
)
private val SIMPLIFIED = setOf("hans", "cn", "sg")
private val TRADITIONAL = setOf("hant", "tw", "hk", "mo")

/** Codes files carry that the system has no name for: ISO 639-2's older ones, the standard Chinese and Malay, and what releases write. */
private val OTHER_CODES = mapOf(
    "alb" to "sq", "arm" to "hy", "bur" to "my", "geo" to "ka", "ice" to "is", "mac" to "mk", "may" to "ms", "per" to "fa", "slo" to "sk",
    "wel" to "cy", "zsm" to "ms", "cmn" to "zh", "chs" to "zh-hans", "cht" to "zh-hant", "pob" to "pt-br", "pb" to "pt-br",
)

/** ISO 639-2 → ISO 639-1, for the languages `SourceInfo` has no entry for: both codes give one name. */
private val TWO_LETTERS: Map<String, String> by lazy { Locale.getISOLanguages().associateBy { Locale.forLanguageTag(it).isO3Language } }

/** One audio language of a file: a flag emoji, or [own] for one the app draws (ca, eu, gl), else just the [code]. */
data class LanguageBadge(val code: String, val emoji: String? = null, val own: String? = null)

/** ISO 639-1 codes, or es-419 (as `SourceInfo.languages` gives them) → badges, in order. */
fun languageBadges(codes: List<String>): List<LanguageBadge> = codes.distinct().map { code ->
    LanguageBadge(
        code.uppercase(),
        COUNTRY[code]?.let { c -> c.map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("") },
        code.takeIf { it in OWN_FLAGS },
    )
}

private val OWN_FLAGS = setOf("ca", "eu", "gl")

// Flag shown for each language: the country most associated with it in film releases.
private val COUNTRY = mapOf(
    "es" to "ES", "es-419" to "MX", "en" to "GB", "fr" to "FR", "de" to "DE", "it" to "IT", "pt" to "PT", "ja" to "JP", "ko" to "KR",
    "zh" to "CN", "ru" to "RU", "nl" to "NL", "pl" to "PL", "sv" to "SE", "da" to "DK", "no" to "NO", "fi" to "FI",
    "tr" to "TR", "ar" to "SA", "he" to "IL", "hi" to "IN", "th" to "TH", "el" to "GR", "cs" to "CZ", "hu" to "HU",
    "ro" to "RO",
)
