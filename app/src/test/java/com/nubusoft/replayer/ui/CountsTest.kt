// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** F9: a text with a count has its own form for exactly 1. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "es-rES")
class CountsTest {
    private val ids = R.string::class.java.fields.associate { it.name to it.getInt(null) }
    /** The keys that have such a form; SharedTextsTest sees that none of the standard's is missing. */
    private val counted = ids.keys.filter { it.endsWith("_one") }.map { it.removeSuffix("_one") }

    @Test fun `every form for 1 is reached, and only by 1`() {
        assertTrue(counted.isNotEmpty())
        for (key in counted) {
            assertEquals(key, ids["${key}_one"], countForm(ids.getValue(key), 1))
            for (n in listOf(0, 2, 11, 21)) assertEquals(key, ids[key], countForm(ids.getValue(key), n))
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(listOf("0 canales", "1 canal", "2 canales"), listOf(0, 1, 2).map { countText(context, R.string.info_channels, it) })
    }

    @Test fun `no screen says a count without it`() {
        val name = Regex("""R\.string\.(\w+)""")
        // What takes one of these texts: countText here, counted on the phone page.
        val asked = Regex("""\b(?:countText\((?:\w+, )?|counted\()R\.string\.(\w+)""")
        val wrong = File("src/main/java").walk().filter { it.extension == "kt" && it.name != "Counts.kt" }.flatMap { file ->
            file.readLines().flatMap { line ->
                val right = asked.findAll(line).map { it.groupValues[1] }.toList()
                name.findAll(line).map { it.groupValues[1] }.filter { it.removeSuffix("_one") in counted }.toList().let { all -> all - right.toSet() }.map { "${file.name}: $it" }
            }
        }.toList()
        assertEquals(emptyList<String>(), wrong)
    }
}
