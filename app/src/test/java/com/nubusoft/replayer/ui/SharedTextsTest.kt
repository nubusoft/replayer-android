// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.R
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Every text of the shared standard has the same words here. Skipped where the standard isn't beside this folder. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SharedTextsTest {
    @Config(qualifiers = "en-rUS")
    @Test fun `the English texts are the standard's`() = same("en.json")

    @Config(qualifiers = "es-rES")
    @Test fun `the Spanish texts are the standard's`() = same("es.json")

    /** No app keeps a text of its own: one that isn't in the standard is added there first. */
    @Test fun `every text is the standard's`() {
        val file = File("../../replayer-standard/texts/en.json")
        assumeTrue("no standard at ${file.absolutePath}", file.exists())
        val shared = JSONObject(file.readText()).keys().asSequence().toSet()
        assertEquals("not in the standard", emptySet<String>(), R.string::class.java.fields.map { it.name }.toSet() - shared - AWAITED)
    }

    private companion object {
        /** Proposed for the standard and not there yet. */
        val AWAITED = emptySet<String>()
    }

    private fun same(name: String) {
        val file = File("../../replayer-standard/texts/$name")
        assumeTrue("no standard at ${file.absolutePath}", file.exists())
        val standard = JSONObject(file.readText()).let { json -> json.keys().asSequence().associateWith { key -> json.getString(key) } }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ids = R.string::class.java.fields.associate { it.name to it.getInt(null) }
        val app = standard.keys.associateWith { key -> ids[key]?.let(context::getString) }
        assertEquals("keys whose words differ", emptyMap<String, String>(), standard.filter { (key, text) -> app[key] != text }.mapValues { (key, text) -> "${app[key]} | $text" })
    }
}
