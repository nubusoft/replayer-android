// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.Application
import android.content.Context
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.NebulaReader
import com.nubusoft.replayer.catalog.PlaybackPrefs
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.catalog.TrackCombo
import com.nubusoft.replayer.player.DeviceAnswers
import com.nubusoft.replayer.player.SoundOutput
import com.nubusoft.replayer.player.choose
import com.nubusoft.replayer.player.lengths
import com.nubusoft.replayer.origin.Origin
import com.nubusoft.replayer.origin.Release
import com.nubusoft.replayer.ui.smallCatalog
import com.nubusoft.replayer.nebula.Boot
import com.nubusoft.replayer.nebula.NebulaError
import com.nubusoft.replayer.nebula.ResolveError
import com.nubusoft.replayer.nebula.ResolveException
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** F7: a provider that is switched off is asked for nothing, and what was downloaded from it stays. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SwitchedOffTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    /** Nobody answers there: a sync that does start fails at once. */
    private val boot = Boot("0123456789abcdef", listOf("https://127.0.0.1:1/"), listOf("https://127.0.0.1:1/k"), "")
    private lateinit var catalog: CatalogStore
    private var updated = 0
    private var kept: SyncFailure? = null

    @Before fun open() {
        TestKeyStore.install()
        Playback.secrets = Secrets(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("off", Context.MODE_PRIVATE))
        catalog = CatalogStore(tmp.root, "test", scope, { false }, { kept = it }) { updated++ }
    }
    @After fun close() { catalog.current?.close(); scope.cancel() }

    private fun origin(stored: android.content.SharedPreferences, on: Boolean, nebula: Boolean) = stored.edit().putString("originKey", Secrets(stored).encrypt("k"))
        .putString("catalogSettings", """{"url": "https://origin.test", "enabled": $on, "nebula": $nebula}""").commit()
    private fun nebula(on: Boolean) = Playback.secrets.setCatalogs("", "", false, on)
    private fun until(what: () -> Boolean) { repeat(500) { if (what()) return; Thread.sleep(10) }; assertTrue(what()) }

    @Test fun aNebulaSwitchedOffIsNotSynced() = runBlocking {
        nebula(false)
        assertTrue(catalog.refresh(boot).await())
        assertNull(catalog.syncing.value)
        assertEquals(CatalogState.Empty, catalog.state.value)
        nebula(true)
        assertFalse("and it does sync when on", catalog.refresh(boot).await())
        assertEquals("neither counts as an update (B443)", 0, updated)
        fun failure() = catalog.failure.value!!.run { listOf(this.boot, online, byHand) }
        assertEquals("why is kept (B157)", listOf(boot, false, false), failure())
        catalog.refresh(boot, byHand = true).await()
        assertEquals(listOf(boot, false, true), failure())
        assertEquals("and handed over to be stored", catalog.failure.value, kept)
    }

    @Test fun itsCatalogStaysAndShowsAgainBeforeItsSync() {
        val file = smallCatalog(File(tmp.root, "nebula.sqlite"), 3)
        nebula(false)
        catalog.reload()
        until { catalog.state.value == CatalogState.Empty }
        assertTrue(file.exists())
        nebula(true)
        catalog.reload { boot }
        until { catalog.state.value is CatalogState.Failed }
        assertTrue("shown, though its sync failed", catalog.current!!.hasNebula)
    }

    /** Each change waits for the one before it: a slow answer about the first would hide what the second shows. */
    @Test fun switchedOffAndOnAtOnceItsCatalogStillShows() {
        smallCatalog(File(tmp.root, "nebula.sqlite"), 3)
        val main = Executors.newSingleThreadScheduledExecutor()
        val dispatched = AtomicInteger()
        val slow = CountDownLatch(1)
        // One thread, as the app's: what the first change found on disk comes back late.
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (dispatched.getAndIncrement() == 1) main.schedule({ block.run(); slow.countDown() }, 300, TimeUnit.MILLISECONDS) else main.execute(block)
            }
        }
        catalog = CatalogStore(tmp.root, "test", CoroutineScope(dispatcher))
        nebula(false)
        catalog.reload()
        until { dispatched.get() == 2 }
        nebula(true)
        catalog.reload { boot }
        assertTrue(slow.await(5, TimeUnit.SECONDS))
        until { catalog.state.value is CatalogState.Failed }
        assertTrue(catalog.current!!.hasNebula)
        main.shutdown()
    }

    /** B154 */
    @Test fun anOriginThatDoesNotAnswerIsAnErrorUnlessSomethingWasKept() = runBlocking {
        val file = File(tmp.root, "catalog.sqlite")
        fun silent() = CatalogRepository(null, Origin("https://127.0.0.1:1", "key"), file)
        catalog.state.value = CatalogState.Syncing(null)
        val repo = silent()
        catalog.ask(repo)
        assertEquals(NebulaError.NETWORK, (catalog.state.value as CatalogState.Failed).error.error)
        assertTrue(repo.isClosed)
        assertFalse(silent().use { it.hasKept() })
        com.nubusoft.replayer.nebula.CatalogDb.open(file).use { it.exec("INSERT INTO pages VALUES ('https://127.0.0.1:1', 'popular', 'movie', 0, 907)") }
        assertTrue(silent().use { it.hasKept() })
    }

    @Test fun itsLinksAreNotResolved() {
        nebula(false)
        val e = assertThrows(ResolveException::class.java) { Playback.resolve("nebula://abc") }
        assertEquals(ResolveError.NOT_CONFIGURED, e.error)
    }

    @Test fun aProviderIsOffOnlyWhileItIsThere() {
        val stored = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("off", Context.MODE_PRIVATE)
        nebula(false)
        assertFalse("removed, not off", Playback.isOff("nebula://abc"))
        assertFalse(Playback.isOff("origin:abc"))
        stored.edit().putString(ProviderField.URL.pref, "sealed").commit()
        origin(stored, on = false, nebula = false)
        Playback.secrets = Secrets(stored)
        assertTrue(Playback.isOff("nebula://abc"))
        assertTrue(Playback.isOff("origin:abc"))
        assertNull("nothing to ask with either", Playback.secrets.origin())
        assertFalse(Playback.isOff("https://host.test/film.mkv"))
        Playback.secrets.setCatalogs("https://origin.test", "", false, true)
        assertFalse(Playback.isOff("nebula://abc"))
        assertTrue("each by itself", Playback.isOff("origin:abc"))
    }

    /** F7 */
    @Test fun aSavedTitleIsLookedUpInTheProvidersThatAreOn() {
        val asked = mutableListOf<Long>()
        val api = object : Origin("https://127.0.0.1:1", "key") {
            override fun files(type: MediaType, id: Long): List<Release> {
                asked += id
                if (id == 7000L) throw IOException()
                fun release(name: String, vararg attrs: Pair<String, String>) = Release(name, name, type, id, mapOf(*attrs))
                return when {
                    id == 901L -> listOf(release("one"))
                    type == MediaType.SERIES && id == 5000L -> listOf(release("e1", "season" to "S02", "episode" to "E01"), release("e2", "season" to "S02", "episode" to "E02"))
                    else -> emptyList()
                }
            }
        }
        fun left(id: Long, type: MediaType) = TitleCard(0, id, type, "Left", 2020, "/p.jpg", null, null, Quality.UNKNOWN, false)
        CatalogRepository(null, api, File(tmp.root, "catalog.sqlite")).use { origin ->
            val series = left(5000, MediaType.SERIES)
            assertNull("none of its lists brought it", origin.find(series))
            assertEquals("Left", origin.lookUp(series)!!.card.title)
            assertEquals(listOf("origin:e1", "origin:e2"), origin.episodes(origin.find(series)!!.titleId, 2).map { it.sources.single().uri })
            assertNull("it doesn't have it", origin.lookUp(left(6000, MediaType.MOVIE)))
            assertNull("nor is it kept as if it had", origin.find(left(6000, MediaType.MOVIE)))
            asked.clear()
            assertNull("without an id there is nothing to join by", origin.lookUp(left(0, MediaType.MOVIE)))
            assertEquals(emptyList<Long>(), asked)
            assertThrows(IOException::class.java) { origin.lookUp(left(7000, MediaType.MOVIE)) }
        }
        CatalogRepository(NebulaReader.open(smallCatalog(File(tmp.root, "nebula.sqlite"), 3)), api, File(tmp.root, "catalog.sqlite")).use { both ->
            assertEquals(1L, both.lookUp(left(901, MediaType.MOVIE))!!.card.titleId)
            assertTrue("origin:one" in both.movieSources(1).map { it.uri })
        }
    }

    /** F7, B227: the file that OK would play stands for the one left; then the preview's own rule. */
    @Test fun aTitleWhoseProviderIsOffIsPreviewedFromTheOneThatIsOn() {
        val stored = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("off", Context.MODE_PRIVATE)
        stored.edit().putString(ProviderField.URL.pref, "sealed").commit()
        origin(stored, on = false, nebula = true)
        Playback.secrets = Secrets(stored)
        Playback.device = DeviceAnswers({ SoundOutput(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES, dtsHd = false) }, { emptySet() }, { emptySet() })
        val prefs = PlaybackPrefs(combos = TrackCombo.defaults("es"))
        fun left(id: Long, uri: String) = Playing(TitleCard(0, id, MediaType.MOVIE, "Left", 2020, null, null, null, Quality.UNKNOWN, false), uri)
        fun link(id: Int, uri: String, gb: Int, hdr: Int = 0) =
            "INSERT INTO rb_movie_links VALUES ($id, 1, '', '$uri', '', ${gb}000000000, 'F.$id.1080p.mkv', 'FHD', '1080p', $hdr, 0, 'spa', 'AC3', '{}', '', '2026-12-01 10:00:00')"

        // Title 1 (TMDB 901) has a 4K HDR file, and these two.
        val nebula = smallCatalog(File(tmp.root, "nebula.sqlite"), 3)
        com.nubusoft.replayer.nebula.CatalogDb.open(nebula).use { it.exec(link(101, "nebula://big", 30)); it.exec(link(102, "nebula://small", 10)) }
        fun chosen(p: Playing, leftMs: Long = 0) = CatalogRepository(NebulaReader.open(nebula), null, File(tmp.root, "catalog.sqlite")).use { choose(it, p, prefs, leftMs)?.uri }
        assertEquals("OK would play the 4K one in HDR: the lightest of 1080p", "nebula://small", chosen(left(901, "origin:gone")))
        assertNull("nobody else has it", chosen(left(5000, "origin:gone")))
        com.nubusoft.replayer.nebula.CatalogDb.open(nebula).use { it.exec("DELETE FROM rb_movie_links WHERE id = 1") }
        assertEquals("the very one OK would play, though there is a lighter", "nebula://big", chosen(left(901, "origin:gone")))


        // Only the same cut as the one left (B227), as far as the lengths are known.
        try {
            lengths["nebula://big"] = 7_260_001
            assertEquals("the left one's isn't known", "nebula://big", chosen(left(901, "origin:gone")))
            assertEquals("60 seconds are the same cut", "nebula://big", chosen(left(901, "origin:gone"), 7_200_001))
            assertEquals("another one's isn't known", "nebula://small", chosen(left(901, "origin:gone"), 7_200_000))
            lengths["nebula://small"] = 7_100_000
            assertNull("none left", chosen(left(901, "origin:gone"), 7_200_000))
            assertEquals("with every provider on too", "nebula://small", chosen(left(901, "nebula://hdr"), 7_100_000))
            assertEquals("the very one that was left, whatever was noted", "nebula://big", chosen(left(901, "nebula://big"), 7_000_000))
        } finally { lengths.clear() }

        // The other way round, Origin has to be asked, and its best isn't "another one from Usenet" (B228).
        origin(stored, on = true, nebula = false)
        Playback.secrets = Secrets(stored)
        val api = object : Origin("https://127.0.0.1:1", "key") {
            override fun files(type: MediaType, id: Long): List<Release> =
                listOf("small" to "10", "big" to "30").map { (name, gb) -> Release(name, "$name.1080p", type, id, mapOf("size" to "${gb}000000000", "language" to "spa")) }
        }
        CatalogRepository(null, api, File(tmp.root, "catalog.sqlite")).use { assertEquals("origin:big", choose(it, left(901, "nebula://gone"), prefs, 0)?.uri) }
    }
}
