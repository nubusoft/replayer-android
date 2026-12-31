// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.data.AppUpdates
import com.nubusoft.replayer.data.CatalogState
import com.nubusoft.replayer.data.CatalogStore
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.LogoKind
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.TmdbLogos
import com.nubusoft.replayer.data.UserPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Home's top block holds its fullest title at every text size, and never changes its height (standard B202). */
@OptIn(DelicateCoilApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeBlockTest(private val device: String, private val size: Int, private val system: Float, private val theme: String) {
    companion object {
        private val DEVICES = mapOf("tv" to "w960dp-h540dp-land-television-xhdpi-notouch", "tablet" to "w1280dp-h800dp-land-xhdpi")

        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1} % {2} {3}")
        fun all() = DEVICES.keys.flatMap { d -> TEXT_SIZES.flatMap { s -> listOf(1f, 1.3f).flatMap { f -> listOf("graphite", "marquee").map { arrayOf<Any>(d, s, f, it) } } } }
    }

    @get:Rule val rule = createEmptyComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val tv = device == "tv"
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private val logos = TmdbLogos::class.java.getDeclaredField("memory").apply { isAccessible = true }.let {
        @Suppress("UNCHECKED_CAST") (it.get(TmdbLogos) as MutableMap<String, Map<LogoKind, String>>)
    }

    @After fun close() {
        textSize.intValue = 100
        logos.clear()
        HomeFocus.value = null
        coil3.SingletonImageLoader.reset()
        if (::activity.isInitialized) activity.close()
        scope.cancel()
    }

    @Test fun `the overview stays clear of the first row, which never moves`() {
        open()
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun popular(tab: Int) = context.getString(R.string.row_popular, context.getString(tab))
        val row = popular(R.string.nav_movies)
        // The first film has a logo, the second a written title.
        val logo = gap(row)
        val before = top(row)
        val screen = RuntimeEnvironment.getApplication().resources.displayMetrics.heightPixels
        val title = top(row)
        assertTrue("$logo px under the overview", logo >= 16 * px - 2)
        if (tv) {
            until("the first card's focus") { focused().isNotEmpty() }
            rule.mainClock.advanceTimeBy(500)
            assertEquals("nor as it gets the focus", before, top(row), 0f)
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) activity.onActivity { it.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_RIGHT)) }
            until("the second card") { HomeFocus.value?.tmdbId == 903L }
        } else HomeFocus.value = HomeFocus.value!!.copy(titleId = 3, tmdbId = 903)
        assertTrue(gap(row) >= logo)
        assertEquals(title, top(row), 0f)
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        // The first row down to its focused card, caption included: up to the next row's title or, if that one is off the screen, to the poster.
        val name = if (tv) "Teléfono" else "Avatar"
        // Rows off the screen are made ahead too, but not placed.
        val next = nodes().firstOrNull { it.layoutInfo.isPlaced && popular(R.string.nav_series) in it.text() && it.positionInRoot.y > title }
        val end = if (next != null) next.positionInRoot.y - with(Tokens) { s1 * 2 }.value * px
        else nodes().filter { SemanticsActions.OnClick in it.config && it.positionInRoot.y > title && under(it).any { n -> n.text().any { t -> name in t } } }
            .minBy { it.positionInRoot.y }.let { it.positionInRoot.y + it.size.height * if (tv) Tokens.rowZoom else 1f }
        val safe = screen - Tokens.overscanV.value * px
        if (lines == Specs.Hero.OVERVIEW_LINES) assertTrue("the first row ends at $end px", end <= safe + 1)
        else assertTrue("three lines fit", end + line > safe - 1)
    }

    private var lines = 0
    private var line = 0f
    private fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
    private fun until(what: String, met: () -> Boolean) = rule.waitUntil(what, 10_000) { rule.mainClock.advanceTimeBy(100); met() }

    private val density get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density
    /** Of one dp as the interface draws it. */
    private val px get() = density * if (tv) Tokens.TV_SCALE else 1f
    private fun top(text: String) = nodes().first { text in it.text() }.positionInRoot.y

    /** From the overview's last line to the title of [row]. */
    private fun gap(row: String): Float {
        until("Home") { nodes().flatMap { it.text() }.let { all -> row in all && all.any { "Una descripción" in it } } }
        val overview = nodes().first { n -> n.text().any { "Una descripción" in it } }
        val layout = mutableListOf<TextLayoutResult>().also { overview.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.first()
        assertTrue("${layout.lineCount} lines", lines == 0 || layout.lineCount == lines)
        lines = layout.lineCount
        line = layout.getLineBottom(0)
        assertTrue("the overview is cut", overview.boundsInRoot.height >= layout.getLineBottom(layout.lineCount - 1) - 1)
        return top(row) - overview.boundsInRoot.bottom
    }

    private fun nodes() = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap { under(it) }
    private fun under(n: androidx.compose.ui.semantics.SemanticsNode): List<androidx.compose.ui.semantics.SemanticsNode> = listOf(n) + n.children.flatMap(::under)
    private fun androidx.compose.ui.semantics.SemanticsNode.text() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun open() {
        RuntimeEnvironment.setQualifiers("es-rES-${DEVICES.getValue(device)}")
        RuntimeEnvironment.setFontScale(system)
        textSize.intValue = size
        InstrumentationRegistry.getInstrumentation().setInTouchMode(!tv)
        interfaceMode.value = if (tv) InterfaceMode.TV else InterfaceMode.TOUCH
        chosenTheme.value = themeOf(theme)
        HomeFocus.value = null
        val context = ApplicationProvider.getApplicationContext<Context>()
        val picture = Bitmap.createBitmap(500, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }.asImage()
        coil3.SingletonImageLoader.setUnsafe(coil3.ImageLoader.Builder(context).components {
            add(coil3.intercept.Interceptor { coil3.request.SuccessResult(picture, it.request, coil3.decode.DataSource.MEMORY) })
        }.build())
        logos["movie:901"] = mapOf(LogoKind.SPAIN to "/a.png")
        fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        Playback.secrets = Secrets(prefs("secrets"))
        Playback.device = com.nubusoft.replayer.player.DeviceAnswers(context)
        com.nubusoft.replayer.player.FileFactsStore.init(context)
        com.nubusoft.replayer.data.Kept.init(File(context.cacheDir, "test")) { 1L shl 30 }
        com.nubusoft.replayer.player.Ahead.init(context) { false }
        val user = UserPrefs(prefs("settings")).apply { textSize = size }
        val catalog = CatalogStore(tmp.root, "test", scope).apply { state.value = CatalogState.Ready(checkNotNull(CatalogRepository.open(smallCatalog(File(tmp.root, "nebula.sqlite"))))) }
        val updates = AppUpdates(context, user, scope)
        val requested = mutableStateOf<com.nubusoft.replayer.work.TitleRef?>(null)
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent { ReplayerTheme { App(Library(null) {}, user, catalog, updates, requested) } }
            })
        }
    }
}
