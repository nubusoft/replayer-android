// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.replayer.app.themes.ThemeFile
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Every theme of the shared standard has the same tokens here, as the app would export it. Skipped where the standard isn't beside this folder. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS")
class SharedThemesTest {
    private val files = File("../../replayer-standard/themes").listFiles { f -> f.name.endsWith(ThemeFile.EXTENSION) }.orEmpty().associateBy { it.name.removeSuffix(ThemeFile.EXTENSION) }

    @Test fun `the themes are the standard's`() {
        assumeTrue("no standard beside this folder", files.isNotEmpty())
        assertEquals(files.keys, Themes.map { it.id }.toSet())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val differ = Themes.flatMap { theme ->
            // Its files may still say the app's id before this one, which is read the same (F83).
            val standard = values(JSONObject(files.getValue(theme.id).readText().replace("\"com.replayer.app\"", "\"com.nubusoft.replayer\"")))
            val app = values(JSONObject(ThemeFile.write(theme, context.getString(theme.label))))
            (standard.keys + app.keys).filter { standard[it] != app[it] }.map { "${theme.id} $it: ${app[it]} | ${standard[it]}" }
        }
        assertEquals("tokens that differ, the app's first", "", differ.joinToString("\n"))
    }

    /** Every value by its path; 1 and 1.0 are the same. */
    private fun values(json: JSONObject, path: String = ""): Map<String, Any> = json.keys().asSequence().toList().flatMap { key ->
        when (val v = json.get(key)) {
            is JSONObject -> values(v, "$path/$key").toList()
            is Number -> listOf("$path/$key" to v.toDouble())
            is org.json.JSONArray -> List(v.length()) { i -> "$path/$key/$i" to (v.get(i).let { (it as? Number)?.toDouble() ?: it }) }
            else -> listOf("$path/$key" to v)
        }
    }.toMap()
}
