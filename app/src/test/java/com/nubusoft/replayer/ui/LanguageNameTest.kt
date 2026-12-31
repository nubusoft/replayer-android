// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.SourceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B633: a language is named in the app's language, not the device's, with a capital and its variants apart. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class LanguageNameTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun names(vararg tags: String?) = tags.map { languageName(context, it) }

    @Config(qualifiers = "es-rES")
    @Test fun `in Spanish, with the variants apart`() {
        assertEquals(setOf("Español (España)"), names("es", "es-ES", "spa", "es-GQ").toSet())
        assertEquals(setOf("Español (Latinoamérica)"), names("es-419", "es-MX", "es_AR", "spa-CO", "es-US", "lat").toSet())
        assertEquals(setOf("Portugués (Portugal)"), names("pt", "pt-PT", "por").toSet())
        assertEquals(setOf("Portugués (Brasil)"), names("pt-BR", "pt_br", "por-BR", "pob").toSet())
        assertEquals(setOf("Chino"), names("zh", "chi", "zho", "cmn").toSet())
        assertEquals(setOf("Chino (simplificado)"), names("zh-Hans", "zh-CN", "zh-Hans-CN", "chi-CN", "cmn-Hans", "chs").toSet())
        assertEquals(setOf("Chino (tradicional)"), names("zh-Hant", "zh-TW", "zh-HK", "zho-TW", "cht").toSet())
    }

    @Config(qualifiers = "en-rUS")
    @Test fun `in English, with the variants apart`() {
        assertEquals(
            listOf("Spanish (Spain)", "Spanish (Latin America)", "Portuguese (Portugal)", "Portuguese (Brazil)", "Chinese", "Chinese (Simplified)", "Chinese (Traditional)"),
            names("es", "es-419", "pt", "pt-BR", "zh", "zh-Hans", "zh-Hant"),
        )
    }

    @Config(qualifiers = "en-rUS")
    @Test fun `the track's own name decides the variant, as when it is chosen`() {
        for ((tag, label) in listOf("es" to "Latino", "spa" to "Español (Latinoamérica)", "es-ES" to "LATAM", null to "Spanish Latino", "es-MX" to "Forzados")) {
            assertEquals("$tag $label", SourceInfo.LATIN_AMERICAN, SourceInfo.trackLanguage(tag, label))
            assertEquals("$tag $label", "Spanish (Latin America)", languageName(context, tag, label))
        }
        for ((tag, label) in listOf("es" to "Castellano", "spa" to null, null to "Castellano")) assertEquals("$tag $label", "Spanish (Spain)", languageName(context, tag, label))
        assertEquals("only Spanish has it", "English", languageName(context, "en", "Latino"))
        assertNull(languageName(context, null, "Commentary"))
    }

    @Config(qualifiers = "en-rUS")
    @Test fun `the names of Unicode's CLDR`() {
        assertEquals(
            listOf("Norwegian Bokmål", "Norwegian Nynorsk", "Norwegian", "Tagalog", "Filipino", "Bangla", "Cantonese"),
            names("nob", "nno", "nor", "tgl", "fil", "ben", "yue"),
        )
        assertEquals("the older codes too", listOf("Welsh", "Albanian", "Malay", "Slovak", "Persian"), names("wel", "alb", "zsm", "slo", "per"))
        assertEquals("one code, one name", names("cy", "sq", "ms", "sk", "fa"), names("wel", "alb", "may", "slo", "per"))
    }

    @Config(qualifiers = "es-rES")
    @Test fun `two and three letters of one language give one name`() {
        assertEquals(listOf("Francés", "Francés", "Alemán", "Galés", "Galés"), names("fra", "fre", "deu", "wel", "cy"))
        assertEquals("one the app's own list lacks", names("uk"), names("ukr"))
        assertEquals(listOf("Ucraniano"), names("uk"))
    }

    @Config(qualifiers = "es-rES")
    @Test fun `no language says nothing, and one nobody names shows its code`() {
        assertEquals(listOf(null, null, null), names(null, "", "und"))
        assertEquals(listOf("qtz"), names("qtz"))
    }

    @Config(qualifiers = "fr-rFR")
    @Test fun `the app's language, not the device's`() {
        assertEquals("a device in a third language: English", listOf("Spanish (Spain)", "Spanish (Latin America)"), names("es", "es-419"))
        context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags("es")
        assertEquals("Spanish chosen in Settings", listOf("Español (España)", "Español (Latinoamérica)", "Inglés"), names("es", "es-419", "en"))
    }
}
