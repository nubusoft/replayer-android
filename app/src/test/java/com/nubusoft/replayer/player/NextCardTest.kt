// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.ui.ReplayerTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The next-episode card takes the remote's keys while it shows. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "es-rES-w960dp-h540dp-land-television-xhdpi-notouch")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NextCardTest {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private lateinit var player: NearTheEnd
    private var nextPlayed = 0
    private var timesLeft = 0
    private var started by mutableStateOf(true)
    private var bitstream by mutableStateOf(false)
    private var info by mutableStateOf<InfoState?>(null)
    private var controls = true
    /** The second is far taller than the screen. */
    private val sections = listOf(R.string.info_summary, R.string.info_video, R.string.info_audio, R.string.info_file, R.string.info_device)
        .mapIndexed { i, title -> InfoSection(title, (1..if (i == 1) 200 else 2).map { "Etiqueta $it" to "Valor" }) }
    private var speed by mutableStateOf(1f)

    /** Ten seconds before the end of a long episode. */
    private class NearTheEnd : SimpleBasePlayer(Looper.getMainLooper()) {
        var ready = true
        private val audio = Tracks(listOf("es", "en").mapIndexed { i, language ->
            val format = Format.Builder().setId("$i").setSampleMimeType(MimeTypes.AUDIO_AAC).setLanguage(language).build()
            Tracks.Group(TrackGroup("$i", format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(i == 0))
        })
        var at = 3_590_000L
        fun goTo(ms: Long) { at = ms; invalidateState() }
        var plays = PlaybackParameters.DEFAULT
        /** As ExoPlayer does when the sound goes out untouched. */
        fun dropSpeed() { plays = PlaybackParameters.DEFAULT; invalidateState() }
        override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> { plays = playbackParameters; return Futures.immediateVoidFuture() }
        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(MediaItemData.Builder("e").setMediaItem(MediaItem.EMPTY).setDurationUs(3_600_000_000).setTracks(audio).build()))
            .setPlaybackState(STATE_READY).setPlayWhenReady(ready, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(plays).setContentPositionMs { at }.build()
        override fun handleSetTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters): ListenableFuture<*> = Futures.immediateVoidFuture()
        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> { at = positionMs; return Futures.immediateVoidFuture() }
        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> { ready = playWhenReady; return Futures.immediateVoidFuture() }
    }

    @Before fun open() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val card = TitleCard(1, 7, MediaType.SERIES, "Serie", 2020, null, null, null, Quality.FHD, false)
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { a ->
            player = NearTheEnd()
            a.setContentView(ComposeView(a).apply {
                setContent {
                    ReplayerTheme {
                        var cancelled by remember { mutableStateOf(false) }
                        val next = remember { NextCard() }
                        Box(Modifier.fillMaxSize()) {
                            PlayerControls(player, "Serie", info, onToggleInfo = { info = null }, onVisibleChange = { controls = it }, infoPanel = { info?.let { InfoFrame(sections, player, it, Modifier) } }, onBack = { timesLeft++ }, fit = VideoFit.FIT, onCycleResize = {}, nextCard = next, started = started, boostLabel = "125 %", speedOffered = speedOffered(bitstream), onSpeedPicked = { speed = it })
                            HoldSpeed(player, speed) { bitstream }
                            if (!cancelled) NextEpisodeCard(player, PlayRequest(card, "nebula://2", 1, 2), next, true, { nextPlayed++ }, { cancelled = true })
                        }
                    }
                }
            })
        }
        rule.waitUntil(5_000) { card() }
    }

    @After fun close() { activity.close() }

    private fun card() = rule.onAllNodes(hasText("S01E02", substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun key(code: Int) {
        activity.onActivity { a ->
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) KeyEvent(action, code).let { if (PlayerKeys.handler?.invoke(it) != true) a.dispatchKeyEvent(it) }
        }
        rule.waitForIdle()
    }

    @Test fun itKeepsTheFocusWhenTheControlsHide() {
        rule.mainClock.advanceTimeBy(10_000)
        rule.waitForIdle()
        assertEquals(1, rule.onAllNodes(isFocused() and hasText(ApplicationProvider.getApplicationContext<Application>().getString(R.string.play_now))).fetchSemanticsNodes().size)
    }

    @Test fun okPlaysTheNextEpisode() {
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, nextPlayed)
        assertEquals("not paused", true, player.ready)
    }

    @Test fun backHidesItAndTheEpisodeGoesOn() {
        key(KeyEvent.KEYCODE_BACK)
        assertEquals("the card is gone", false, card())
        assertEquals(listOf(0, 0), listOf(nextPlayed, timesLeft))
        assertEquals(true, player.ready)
        // The keys are the player's again: the first Back hides its controls, if they still show, and the next one leaves.
        repeat(2) { key(KeyEvent.KEYCODE_BACK) }
        assertEquals(true, timesLeft > 0)
    }

    /** B675, B688 */
    @Test fun theInfoPanelHasTheKeysWhileItIsOpen() {
        val panel = InfoState()
        // B661: under the card it has none.
        activity.onActivity { info = panel }
        rule.waitForIdle()
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("the card's", 0, panel.section)
        activity.onActivity { player.goTo(60_000) }
        rule.waitUntil(5_000) { !card() }
        activity.onActivity { info = panel }
        rule.waitUntil(5_000) { !controls }
        val at = player.at
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("it stops at the ends", 0, panel.section)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(1, panel.section)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("it scrolls", true, panel.scroll.value > 0)
        key(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(0 to at, panel.scroll.value to player.at)
        for (pause in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            val ready = player.ready
            key(pause)
            assertEquals(!ready to at, player.ready to player.at)
        }
        repeat(9) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("the end of a section leads nowhere", 4 to panel, panel.section to info)
        key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        assertEquals("it still jumps", at + 10_000, player.at)
        assertEquals("and none of it shows the controls", false, controls)
        key(KeyEvent.KEYCODE_BACK)
        assertEquals("Back closes it alone", null to 0, info to timesLeft)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.waitUntil(5_000) { controls }
    }

    /** B675: a finger has no Back key; beside the panel is the way out of it. */
    @Test fun aTapBesideTheInfoPanelClosesIt() {
        activity.onActivity { player.goTo(60_000); info = InfoState() }
        rule.waitUntil(5_000) { !card() && !controls }
        rule.onNode(hasText("Etiqueta 1"), useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals("on it, nothing", true, info != null)
        rule.onRoot().performTouchInput { click(bottomCenter) }
        rule.waitForIdle()
        assertEquals(null, info)
    }

    /** B621 */
    @Test fun stopLeavesThePlayerWhateverIsOpen() {
        key(KeyEvent.KEYCODE_MEDIA_STOP)
        assertEquals("with the card", 1, timesLeft)
        activity.onActivity { player.goTo(60_000) }
        rule.waitUntil(5_000) { !card() }
        val app = ApplicationProvider.getApplicationContext<Application>()
        rule.onNode(hasContentDescription(app.getString(R.string.audio_track))).performClick()
        rule.waitForIdle()
        key(KeyEvent.KEYCODE_MEDIA_STOP)
        assertEquals("with a sheet", 2, timesLeft)
    }

    /** B661: one Back cancels it, whatever was open. */
    @Test fun anOpenSheetClosesAsItAppears() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun showing(text: Int) = rule.onAllNodes(hasText(app.getString(text))).fetchSemanticsNodes().isNotEmpty()
        activity.onActivity { player.goTo(60_000) }
        rule.waitUntil(5_000) { !card() }
        rule.onNode(hasContentDescription(app.getString(R.string.audio_track))).performClick()
        rule.waitUntil(5_000) { showing(R.string.audio_track) }
        activity.onActivity { player.goTo(3_590_000) }
        rule.waitUntil(5_000) { card() && !showing(R.string.audio_track) }
        assertEquals(1, rule.onAllNodes(isFocused() and hasText(app.getString(R.string.play_now))).fetchSemanticsNodes().size)
        key(KeyEvent.KEYCODE_BACK)
        assertEquals("cancelled", false, card())
        assertEquals(listOf(0, 0), listOf(nextPlayed, timesLeft))
    }

    /** B649 */
    @Test fun beforeTheFirstPictureNoKeyMovesWhereItStarts() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        activity.onActivity { player.goTo(60_000) }
        rule.waitUntil(5_000) { !card() }
        fun all() {
            key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            rule.onNode(hasContentDescription(app.getString(R.string.forward_10))).performClick()
            rule.mainClock.advanceTimeBy(1_000)
            key(KeyEvent.KEYCODE_DPAD_UP)
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            rule.mainClock.advanceTimeBy(1_000)
            rule.waitForIdle()
        }
        activity.onActivity { started = false }
        rule.waitForIdle()
        all()
        assertEquals(60_000L, player.at)
        activity.onActivity { started = true }
        rule.waitForIdle()
        all()
        assertEquals("three times 10 s once it plays", 90_000L, player.at)
    }

    @Test fun rightGoesToCancelAndNoArrowLeavesTheCard() {
        for (k in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)) key(k)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("cancelled", false, card())
        assertEquals(0, nextPlayed)
    }

    /** B615 */
    @Test fun `the speed and the boost are read out by their names, with their value`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        fun value(name: Int) = rule.onAllNodes(hasContentDescription(context.getString(name))).fetchSemanticsNodes().single()
            .config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription]
        assertEquals("1×", value(R.string.speed))
        assertEquals("125 %", value(R.string.volume_boost))
    }

    /** B651 */
    @Test fun `the speed is hidden while the sound goes out untouched, and comes back`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        fun shown(name: Int) = rule.onAllNodes(hasContentDescription(context.getString(name))).fetchSemanticsNodes().size
        assertEquals(1, shown(R.string.speed))
        activity.onActivity { bitstream = true }
        rule.waitForIdle()
        assertEquals("the boost stays, to say why it can't act (B652)", 0 to 1, shown(R.string.speed) to shown(R.string.volume_boost))
        activity.onActivity { bitstream = false }
        rule.waitForIdle()
        assertEquals(1, shown(R.string.speed))
    }

    /** B651 */
    @Test fun `the picked speed gives way to untouched sound and comes back with a decoded track`() {
        val button = hasContentDescription(ApplicationProvider.getApplicationContext<Application>().getString(R.string.speed))
        fun plays(): Float { rule.waitForIdle(); return player.plays.speed }
        repeat(2) { rule.onNode(button).performClick(); rule.waitForIdle() }
        assertEquals("picked by hand", 1.5f to 1.5f, speed to plays())
        activity.onActivity { bitstream = true }
        assertEquals(1f, plays())
        assertEquals("still the pick", 1.5f, speed)
        activity.onActivity { bitstream = false }
        assertEquals(1.5f, plays())
        activity.onActivity { player.dropSpeed() }
        assertEquals("untouched for less than a frame", 1.5f, plays())
    }
}
