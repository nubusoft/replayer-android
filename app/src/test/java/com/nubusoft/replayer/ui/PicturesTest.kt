// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.addon.AddonTitles
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.FakeAddon
import com.nubusoft.replayer.addon.IdSources
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.TestKeyStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class PicturesTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    /** F167 */
    @Test fun `the pictures of the cards in view are asked for four at a time`() {
        TestKeyStore.install()
        Playback.secrets = Secrets(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("pictures", Context.MODE_PRIVATE)).apply { setAddons(listOf(FakeAddon.addon())); setTmdbKey("k") }
        val fake = FakeAddon(pages = arrayOf("catalog/movie/popular.json" to FakeAddon.metas(*Array(10) { FakeAddon.film(it + 1) })))
        val addons = Addons({ Playback.secrets }, fake.client(), { on -> AddonTitles(File(tmp.root, "addons.sqlite"), fake.client(), on, IdSources()) }, { _, _ -> null })
        try {
            CatalogRepository(null, null, File(tmp.root, "catalog.sqlite"), null, addons).use { repo ->
                addons.titles.ask(MediaType.MOVIE, 10, again = true)
                val now = AtomicInteger()
                val all = AtomicInteger()
                val answer = CountDownLatch(1)
                repo.askTmdb = { _, _ ->
                    now.incrementAndGet(); all.incrementAndGet()
                    answer.await()
                    now.decrementAndGet()
                    JSONObject("""{"poster_path": "/p.jpg"}""")
                }
                val cards = addons.titles.lists(MediaType.MOVIE, 10).single()
                rule.setContent { Column { for (c in cards) Text(pictured(c, repo).posterPath ?: "none") } }
                rule.waitUntil(5_000) { now.get() == 4 }
                Thread.sleep(200)
                assertEquals(4 to 4, now.get() to all.get())
                answer.countDown()
                rule.waitUntil(5_000) { rule.onAllNodesWithText("/p.jpg").fetchSemanticsNodes().size == 10 }
                assertEquals(10, all.get())
            }
        } finally { addons.titles.close() }
    }
}
