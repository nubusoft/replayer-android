// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView

/** How long a key is held before it is a long OK, or an arrow starts to repeat (B18). */
private const val HOLD_MS = 500L
private const val REPEAT_MS = 50L
private const val REPEAT_END_MS = 30_000L

private val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
private val REPEATING = setOf(
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
)
private val ONCE = setOf(
    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE,
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP,
)

/**
 * What holding a key does, the same in the whole app (standard B18), in place of the system's own times. Every window's keys
 * pass here first: the activity's through [dispatch], a dialog's or a menu's through [heldKeys].
 *
 * The system's repeats are dropped. Arrows, Rewind and Forward get the app's; OK is handed over whole, press and release, when it is let
 * go in time, and held longer it is only the focused card's long OK ([longOk]).
 */
object HeldKeys {
    private class Press(val down: KeyEvent, val window: View, val since: Long) {
        /** An OK held too long to be a press. */
        var long = false
        var next: Runnable? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private val presses = HashMap<Int, Press>()
    /** An event of this object's own is on its way: [heldKeys] lets it through. */
    internal var sending = false
        private set

    /** The focused card's long OK, and the window it is in. */
    internal var longOk: Pair<View, () -> Unit>? = null

    /** True when [event] is dealt with. [send] hands an event to what [window] shows. */
    fun dispatch(event: KeyEvent, window: View, send: (KeyEvent) -> Boolean): Boolean {
        val code = event.keyCode
        if (code !in OK_KEYS && code !in REPEATING && code !in ONCE) return send(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount > 0) return true
            if (code in ONCE) return send(event)
            forget(code)
            // Only the last key pressed repeats, as on any keyboard.
            if (code in REPEATING) presses.keys.filter { it in REPEATING }.forEach(::forget)
            val press = Press(event, window, SystemClock.uptimeMillis())
            presses[code] = press
            if (code in OK_KEYS) {
                after(press, press.since + HOLD_MS) {
                    press.long = true
                    longOk?.let { (where, act) -> if (where === window) act() }
                }
                return true
            }
            repeat(press, press.since + HOLD_MS, 1, send)
            return send(event)
        }
        val press = forget(code)
        if (code !in OK_KEYS || press == null) return send(event)
        // Let go over another window, it is no press of that one's.
        if (!press.long && press.window === window && !event.isCanceled) {
            own(press.down, send)
            own(event, send)
        }
        return true
    }

    private fun repeat(press: Press, at: Long, count: Int, send: (KeyEvent) -> Boolean) {
        after(press, at) {
            val now = SystemClock.uptimeMillis()
            // The release goes to another window if one opened, or is lost.
            if (now - press.since < REPEAT_END_MS && press.window.hasWindowFocus()) {
                // Before sending: that may end the press. Late, it goes on from now: no burst of the ones missed.
                repeat(press, maxOf(now, at + REPEAT_MS), count + 1, send)
                own(KeyEvent.changeTimeRepeat(press.down, now, count), send)
            }
        }
    }

    private fun after(press: Press, at: Long, act: () -> Unit) {
        press.next = Runnable(act).also { handler.postAtTime(it, at) }
    }

    private fun forget(code: Int): Press? = presses.remove(code)?.also { p -> p.next?.let(handler::removeCallbacks) }

    private fun own(event: KeyEvent, send: (KeyEvent) -> Boolean) {
        sending = true
        try { send(event) } finally { sending = false }
    }
}

/** On what a dialog or a menu holds: it is a window of its own, whose keys never pass through the activity. */
fun Modifier.heldKeys(): Modifier = composed {
    val view = LocalView.current
    onPreviewKeyEvent { e ->
        val window = view.rootView
        // Its own events start from the window's top; what the system sent is on its way already.
        !HeldKeys.sending && HeldKeys.dispatch(e.nativeKeyEvent, window) { HeldKeys.sending && window.dispatchKeyEvent(it) }
    }
}
