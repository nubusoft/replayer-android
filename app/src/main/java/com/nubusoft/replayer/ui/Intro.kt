// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.provider.Settings
import android.view.KeyEvent
import android.view.animation.OvershootInterpolator
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nubusoft.replayer.player.Chime
import com.nubusoft.replayer.player.Opening
import com.nubusoft.replayer.player.PlayerKeys
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/*
 * The opening: the logo lights up, on a TV with its sound, and holds while Home gets ready behind it, so it can't be skipped. Its
 * timing, drawing and sounds are those of Replayer for LG (its screens/src/intro.rs), counted from when the logo lights up.
 */

/** When every opening sound lands on its last chord. */
private const val CHORD_MS = 1_950L
/** From when nothing moves any more. */
internal const val STILL_MS = 2_450L
/** The shortest and the longest that the logo stays, before it fades. */
private const val HOLD_MS = 2_550L
private const val HOLD_MAX_MS = 5_700L
private const val FADE_MS = 700
/** The logo waits, barely lit, for frames that come steadily and for its sound: this long at least and at most. */
private const val REST_MS = 250L
private const val REST_MAX_MS = 2_500L
/** Of that, for the sound to begin (B165): then the logo goes on, and the sound follows when it can. */
private const val SOUND_MS = 1_000L
private const val STEADY_FRAME_MS = 25L
private const val UNLIT = 0.14f
/** A key still held for longer than this after the logo is let go. */
private const val KEY_UP_MS = 1_000L

/** Back leaves the app ([IntroScreen]). */
private val LET_THROUGH = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)

/** Only as the app starts afresh: not on coming back to it ([again]), nor when a card of the TV's home screen asked for a title. */
internal fun opens(again: Boolean, asked: Boolean) = !again && !asked

/** Whether the logo goes, [shown] ms after it lit up. */
internal fun leaves(ready: Boolean, shown: Long) = shown >= HOLD_MAX_MS || (ready && shown >= HOLD_MS)

/** From 0 to 1 between [from] and [from] + [length]. */
private fun part(t: Long, from: Long, length: Long) = ((t - from).toFloat() / length).coerceIn(0f, 1f)

/** What the rest of the app needs to know of the opening. */
class Intro(shown: Boolean) {
    /** Over the page: no dialog, preview or screen reader yet. */
    var covers by mutableStateOf(shown)
        private set
    /** The logo is moving: Home reads what it needs but builds nothing, as that would make the logo stumble. */
    var moving by mutableStateOf(shown)
        private set
    /** Home is built and has its first pictures. */
    var homeReady = false
    internal var leaving by mutableStateOf(false)
    /** The key that is down, until it is released: Home must not get the rest of that press. */
    private var held by mutableStateOf<Int?>(null)

    internal fun still() { moving = false }
    fun end() { moving = false; covers = false }
    /** Something else is to be seen. */
    fun cut() { Chime.stop(); end() }

    internal fun onKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        return when {
            e.keyCode in LET_THROUGH -> false
            e.keyCode == held -> { if (!down) held = null; true }
            leaving -> false
            else -> { if (down) held = e.keyCode; true }
        }
    }

    internal suspend fun keyReleased() { withTimeoutOrNull(KEY_UP_MS) { snapshotFlow { held }.first { it == null } } }
}

/** [ready]: what is behind can be seen. */
@Composable
fun IntroScreen(intro: Intro, opening: Opening, ready: () -> Boolean) {
    val context = LocalContext.current
    val isReady by rememberUpdatedState(ready)
    /** Since the logo lit up. */
    var time by remember { mutableLongStateOf(0L) }
    val all = remember { Animatable(1f) }
    // Without animations the logo is whole from the start, and goes at once: the fade follows that setting by itself.
    val animated = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
    // What is behind isn't seen yet, and must not take it.
    val activity = LocalActivity.current
    BackHandler(enabled = !intro.leaving) { activity?.finish() }
    DisposableEffect(intro) {
        val keys = intro::onKey
        PlayerKeys.opening = keys
        onDispose { if (PlayerKeys.opening === keys) PlayerKeys.opening = null }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    /** Left before the sound began, as when a TV that wakes changes its input: the opening goes on if the app is back in its time (B165). */
    var away by remember { mutableStateOf(false) }
    var back by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        Chime.stop()
        // Coming back is not opening the app.
        if (opening == Opening.SILENT || Chime.sounded || intro.leaving) intro.end() else away = true
    }
    // Not as it starts: Android refuses the sound to an app that isn't in front yet.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { back = true }
    LaunchedEffect(intro) {
        var since = withFrameMillis { it }
        var lit = false
        val asked = since
        away = false
        back = false
        Chime.prepare(context, opening)
        suspend fun frame(): Long {
            var now = withFrameMillis { it }
            while (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) now = withFrameMillis { it }
            if (away) {
                away = false
                if (leaves(isReady(), now - since)) intro.end()
            }
            if (back) {
                back = false
                if (intro.covers && opening != Opening.SILENT && Chime.missed) {
                    Chime.prepare(context, opening)
                    if (lit) Chime.start()
                }
            }
            return now
        }
        var last = asked
        fun resting() = last - asked < REST_MAX_MS
        // The app's first frames are slow: begun among them, the logo jumped.
        var steady = 0
        while (resting() && (steady < 3 || last - asked < REST_MS)) {
            val now = frame()
            steady = if (now - last < STEADY_FRAME_MS) steady + 1 else 0
            last = now
        }
        lit = true
        Chime.start()
        val sounds = last
        while (resting() && last - sounds < SOUND_MS && !Chime.begun) last = frame()
        since = last
        var shown = 0L
        while (!leaves(isReady(), shown)) {
            shown = frame() - since
            time = if (animated) shown else STILL_MS
            if (shown >= STILL_MS) intro.still()
        }
        intro.leaving = true
        intro.still()
        all.animateTo(0f, tween(FADE_MS))
        intro.keyReleased()
        intro.end()
    }
    Column(
        // Each drawing fades by itself: a layer of the whole screen over Home is slow on a TV.
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = all.value; compositingStrategy = CompositingStrategy.ModulateAlpha }
            .background(Tokens.background)
            // What is behind must not get the touches.
            .pointerInput(Unit) { detectTapGestures { } }
            .clearAndSetSemantics { contentDescription = APP_NAME },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Specs.Intro.gap, Alignment.CenterVertically),
    ) {
        Canvas(Modifier.size(Specs.Intro.logo)) {
            mark(STILL_MS, UNLIT)
            mark(time, 1f)
        }
        Box {
            Wordmark(Specs.Intro.nameHeight, Modifier.graphicsLayer { alpha = UNLIT })
            Wordmark(
                Specs.Intro.nameHeight,
                Modifier.graphicsLayer {
                    val word = FastOutSlowInEasing.transform(part(time, CHORD_MS + 100, 400))
                    alpha = word
                    translationY = Specs.Intro.rise.toPx() * (1 - word)
                },
            )
        }
    }
}

/** The opening's logo, still and whole, in the theme's colours or the [brand]'s and without the icon's margin. */
@Composable
internal fun Logo(modifier: Modifier = Modifier, brand: Boolean = false) = Canvas(modifier.semantics { contentDescription = APP_NAME }) {
    scale(108f / MARK, Offset.Zero) { translate(-MARK_START * size.minDimension / 108f, -MARK_START * size.minDimension / 108f) { if (brand) mark(STILL_MS, 1f) else mark(STILL_MS, 1f, SolidColor(Tokens.accentText), Tokens.accentText, Tokens.textPrimary) } }
}

/** What [mark] fills of the icon's canvas, both ways. */
private const val MARK_START = 26f
private const val MARK = 56f

/** The launcher icon's shapes (drawable/ic_launcher_foreground.xml), on its canvas of 108 units. */
private val arrow = Path().apply { moveTo(68f, 33f); lineTo(80f, 36.5f); lineTo(76f, 48f); close() }
private val triangle = Path().apply {
    moveTo(47f, 42.5f); quadraticTo(47f, 40f, 49.2f, 41.2f); lineTo(65f, 51.6f); quadraticTo(67f, 53f, 65f, 54.4f)
    lineTo(49.2f, 64.8f); quadraticTo(47f, 66f, 47f, 63.5f); close()
}
private val pop = OvershootInterpolator(2.5f)

/** The icon [t] ms after it began to light up: its ring goes round from three o'clock, and on the chord the arrow and the triangle pop in. */
private fun DrawScope.mark(
    t: Long, alpha: Float, ring: Brush = Brush.linearGradient(listOf(Tokens.brandViolet, Tokens.brandMint), Offset(30f, 78f), Offset(80f, 30f)),
    arrowColor: Color = Tokens.brandMint, triangleColor: Color = Tokens.brandWhite,
) = scale(size.minDimension / 108f, Offset.Zero) {
    val drawn = FastOutSlowInEasing.transform(part(t, 0, CHORD_MS))
    if (drawn == 0f) return@scale
    drawArc(ring, 0f, 324.2f * drawn, false, Offset(29f, 29f), Size(50f, 50f), alpha, Stroke(6f, cap = StrokeCap.Round))
    fun popped(length: Long, pivot: Offset, shape: Path, color: Color) {
        val inside = pop.getInterpolation(part(t, CHORD_MS, length))
        if (inside > 0f) scale(inside, pivot) { drawPath(shape, color, alpha) }
    }
    popped(300, Offset(74.7f, 39.2f), arrow, arrowColor)
    popped(350, Offset(56f, 53f), triangle, triangleColor)
}
