// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.exoplayer.ExoPlayer
import android.os.Looper
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import androidx.compose.ui.test.hasContentDescription
import androidx.test.core.app.ActivityScenario
import com.nubusoft.replayer.R
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.ui.InterfaceMode
import com.nubusoft.replayer.ui.ReplayerTheme
import com.nubusoft.replayer.ui.Tokens
import com.nubusoft.replayer.ui.interfaceMode
import com.nubusoft.replayer.ui.textSize
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** B675: one section at a time, its text at the size chosen, and what doesn't fit scrolls. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InfoFrameTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private val state = InfoState()
    private lateinit var player: Film

    private class Film : SimpleBasePlayer(Looper.getMainLooper()) {
        var ready = true
        override fun getState(): State = State.Builder().setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("f").setDurationUs(7_200_000_000).build())).setPlaybackState(Player.STATE_BUFFERING)
            .setPlayWhenReady(ready, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).setContentPositionMs { 3_723_000 }.build()
        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> { ready = playWhenReady; return Futures.immediateVoidFuture() }
    }
    @After fun close() { if (::activity.isInitialized) activity.close(); interfaceMode.value = InterfaceMode.AUTO; textSize.intValue = 100 }

    private fun sections(vararg rows: Int) = listOf(R.string.info_summary, R.string.info_video, R.string.info_audio, R.string.info_file, R.string.info_device)
        .mapIndexed { i, title -> InfoSection(title, (1..rows[i]).map { "Etiqueta $it" to "Valor $it de $i" }, "Título".takeIf { i == 0 }, "Nebula · 12 GB".takeIf { i == 0 }) }

    private fun open(sections: List<InfoSection>, tv: Boolean, size: Int = 100) {
        interfaceMode.value = if (tv) InterfaceMode.TV else InterfaceMode.TOUCH
        textSize.intValue = size
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { a ->
            player = Film()
            a.setContent { ReplayerTheme { Box(Modifier.fillMaxSize()) { InfoFrame(sections, player, state, Modifier.align(Alignment.TopCenter).padding(Tokens.s4)) } } }
        }
        rule.waitForIdle()
    }

    private fun drawn(text: String) = rule.onNode(hasText(text)).fetchSemanticsNode()
    private fun there(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun fontSize(text: String): Float =
        ArrayList<TextLayoutResult>().also { drawn(text).config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single().layoutInput.style.fontSize.value

    @Config(qualifiers = "es-rES-w960dp-h540dp-land-television-xhdpi-notouch")
    @Test fun `it opens on the summary and shows one section, at the size chosen however long`() {
        open(sections(3, 120, 2, 2, 2), tv = true, size = 130)
        rule.onNode(hasText("RESUMEN")).assertIsSelected()
        assertTrue(there("Título") && there("Nebula · 12 GB") && there("Valor 1 de 0") && !there("Valor 1 de 1"))
        val size = fontSize("Valor 1 de 0")
        activity.onActivity { state.show(1) }
        rule.waitForIdle()
        assertTrue(!there("Título") && there("Valor 1 de 1"))
        assertEquals(size, fontSize("Valor 1 de 1"))
        assertTrue("more below", state.scroll.canScrollForward)
        assertTrue("inside the screen", drawn("Valor 1 de 1").boundsInRoot.top < rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode().boundsInRoot.bottom)
        assertTrue(rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNode().boundsInRoot.bottom <= 1080)
        // The remote never lands on a name.
        assertTrue(rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).fetchSemanticsNodes().none { it.config.getOrElse(SemanticsProperties.Focused) { false } })
    }

    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `the top row says where the film is and that it is paused, also on a phone`() {
        open(sections(2, 2, 2, 2, 2), tv = false, size = 130)
        fun mark() = rule.onAllNodes(hasContentDescription(RuntimeEnvironment.getApplication().getString(R.string.pause))).fetchSemanticsNodes()
        val at = drawn("1:02:03").boundsInRoot
        assertEquals("loading isn't being paused", 0, mark().size)
        assertTrue("whole, at the right end of the names' row", at.right <= 720 && at.width > 0 && at.center.y in drawn("RESUMEN").boundsInRoot.run { top..bottom })
        activity.onActivity { player.pause() }
        rule.waitUntil(5_000) { mark().size == 1 }
        assertTrue(mark().single().boundsInRoot.right <= drawn("1:02:03").boundsInRoot.left)
    }

    @Config(qualifiers = "es-rES-w1280dp-h720dp-land-xhdpi")
    @Test fun `two columns only where there is room for them and more than twelve rows`() {
        open(sections(12, 13, 2, 2, 2), tv = false)
        fun left(text: String) = drawn(text).boundsInRoot.left
        assertEquals(left("Etiqueta 1"), left("Etiqueta 12"))
        activity.onActivity { state.show(1) }
        rule.waitForIdle()
        assertEquals("seven and six", listOf(true, false), listOf(7, 8).map { left("Etiqueta $it") == left("Etiqueta 1") })
        assertEquals(drawn("Etiqueta 1").boundsInRoot.top, drawn("Etiqueta 8").boundsInRoot.top)
    }

    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `a finger changes the section by its name or sideways`() {
        open(sections(2, 20, 2, 2, 2), tv = false)
        rule.onNode(hasText("VÍDEO")).performClick()
        rule.waitForIdle()
        assertEquals(1, state.section)
        assertEquals("one column", drawn("Etiqueta 1").boundsInRoot.left, drawn("Etiqueta 13").boundsInRoot.left)
        val rows = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        rows.performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals(2, state.section)
        repeat(3) { rows.performTouchInput { swipeRight() }; rule.waitForIdle() }
        assertEquals("it stops at the first", 0, state.section)
    }

    /** Before anything is known of the film, on ExoPlayer: nothing fails, and what isn't known isn't there. */
    @Config(qualifiers = "en-rUS")
    @Test fun `the five sections of a player that has nothing yet`() {
        val ctx = RuntimeEnvironment.getApplication()
        com.nubusoft.replayer.data.Playback.device = DeviceAnswers(ctx)
        val renderers = ReplayerRenderersFactory(ctx)
        val player = ExoPlayer.Builder(ctx, renderers).build()
        val about = InfoAbout("Film", "origin:1", ResolvedLink("https://host.test/film.mkv?key=secret", null), EngineReason.CHOSEN, VideoFit.FIT, 1f)
        val all = exoSections(ctx, player, renderers, PlaybackFacts(), PictureRate(), 0, Traffic(), LoadingStops(0), DeviceFacts(ctx), about)
        player.release()
        assertEquals(listOf("Summary", "Video", "Audio", "File and network", "Device"), all.map { ctx.getString(it.title) })
        assertEquals("Film" to "Origin", all[0].heading to all[0].foot)
        assertEquals(listOf("Engine"), all[1].rows.map { it.first })
        val file = all[3].rows.toMap()
        assertEquals(listOf("film.mkv", "MKV", "host.test", "Origin"), listOf("File", "Container", "Source", "Reached by").map(file::get))
        val device = all[4].rows.toMap()
        assertTrue("$device", device.getValue("App").endsWith("standard " + java.io.File("../STANDARD").readText().trim()))
        assertTrue(device.keys.containsAll(listOf("Model", "System", "Processor", "Display HDR", "HDMI accepts")))
        assertTrue("no key anywhere", all.none { "secret" in it.toString() })
    }

    /** B328, on ExoPlayer; MPV's in MpvInfoPanelTest. */
    @Config(qualifiers = "en-rUS")
    @Test fun `a film in 3D says how it is and what is shown of it`() {
        val ctx = RuntimeEnvironment.getApplication()
        com.nubusoft.replayer.data.Playback.device = DeviceAnswers(ctx)
        val renderers = ReplayerRenderersFactory(ctx)
        val idle = ExoPlayer.Builder(ctx, renderers).build()
        val film = androidx.media3.common.Format.Builder().setSampleMimeType("video/avc").setWidth(1920).setHeight(1080).build()
        val player = object : ExoPlayer by idle { override fun getVideoFormat() = film }
        fun told(stereo: Stereo?, oneEye: Boolean): List<String?> {
            val about = InfoAbout("Film", "origin:1", ResolvedLink("https://host.test/film.mkv", null), EngineReason.CHOSEN, VideoFit.FIT, 1f, stereo, oneEye)
            val (summary, video) = exoSections(ctx, player, renderers, PlaybackFacts(), PictureRate(), 0, Traffic(), LoadingStops(0), DeviceFacts(ctx), about).map { it.rows.toMap() }
            return listOf(video["3D"], summary["Video"]?.substringBefore(" · SDR"), summary["On the way"])
        }
        val sideBySide = Stereo(StereoLayout.SIDE_BY_SIDE)
        assertEquals(listOf("Side by side · one eye is shown in 2D (960 × 1080)", "1920 × 1080 · 3D", "Film in 3D: only one eye is shown, in 2D"), told(sideBySide, true))
        assertEquals(listOf("Side by side · shown as it is, with both eyes", "1920 × 1080 · 3D", null), told(sideBySide, false))
        assertEquals(listOf(null, "1920 × 1080", null), told(null, false))
        idle.release()
    }
}
