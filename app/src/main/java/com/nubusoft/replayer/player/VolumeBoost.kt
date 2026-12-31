// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** Volume boost levels in percent; 100 is off. */
val BOOST_LEVELS = listOf(100, 125, 150)

/** The level after [current] in [BOOST_LEVELS], wrapping; an unknown level starts over at off. */
fun nextBoost(current: Int): Int = BOOST_LEVELS[(BOOST_LEVELS.indexOf(current) + 1) % BOOST_LEVELS.size]

/**
 * Target gain in millibels for a level. "150 %" is read as 1.5× as loud, not 1.5× the amplitude: perceived loudness
 * roughly doubles every +10 dB, so gain = 10·log2(level/100) dB (125 % → +3.2 dB, 150 % → +5.8 dB). Amplitude
 * (20·log10) would give only +1.9 / +3.5 dB, barely audible. LoudnessEnhancer's own compressor/limiter keeps peaks
 * from clipping hard at these gains.
 */
fun boostGainMb(level: Int): Int = if (level <= 100) 0 else (1000 * log2(level / 100.0)).roundToInt()

/** The same as a factor of the samples, for the sound that the app encodes ([SurroundConverter]). */
fun boostGain(level: Int): Float = 10.0.pow(boostGainMb(level) / 2000.0).toFloat()

/** mpv's `audio-out-params/format`: `spdif-<codec>` when mpv sends the track out encoded, null before audio starts. */
fun mpvOutputBitstream(format: String?): Boolean? = if (format.isNullOrEmpty()) null else format.startsWith("spdif")

/**
 * Whether the boost can act on the current audio. It works only on PCM the app hands to the output; a track sent
 * out untouched (Dolby/DTS bitstream to the TV or receiver) can't be changed. [bitstream] is the output's own
 * configuration ([AudioRoute.bitstream]), null before the first configure; [effect] is false when the device
 * refused to create the effect, which what the app encodes itself doesn't need.
 */
fun boostAvailable(bitstream: Boolean?, effect: Boolean): Boolean = effect && bitstream == false

/** Whether the speed can be chosen (standard B651): not while the sound goes out untouched. [bitstream] as in [boostAvailable]. */
fun speedOffered(bitstream: Boolean?): Boolean = bitstream != true

/**
 * Keeps [player] at the speed that was [picked] while it is offered, and at 1 while it isn't (standard B651). ExoPlayer drops it by itself
 * when the sound goes out untouched and doesn't take it up again: that can also come and go between two frames, so it is heard from the player too.
 */
@Composable
internal fun HoldSpeed(player: Player, picked: Float, bitstream: () -> Boolean?) {
    val now by rememberUpdatedState(picked)
    fun speed() = if (speedOffered(bitstream())) now else 1f
    LaunchedEffect(player, speed()) { player.setPlaybackSpeed(speed()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackParametersChanged(p: PlaybackParameters) { if (p.speed != speed()) player.setPlaybackSpeed(speed()) }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
}

/** A [LoudnessEnhancer] on the player's audio session; re-created when the session changes. Main thread only. */
class VolumeBooster {
    private var enhancer: LoudnessEnhancer? = null
    private var session = 0
    private var level = 100

    /** False once the device refused the effect for the current session; Compose state. */
    var working by mutableStateOf(true)
        private set

    fun attach(sessionId: Int) {
        if (sessionId == session && enhancer != null) return
        enhancer?.release()
        enhancer = null
        session = sessionId
        if (sessionId == 0) return
        enhancer = runCatching { LoudnessEnhancer(sessionId) }
            .onFailure { Log.w("replayer.audio", "LoudnessEnhancer unavailable: $it") }.getOrNull()
        working = enhancer != null
        apply()
    }

    fun setLevel(percent: Int) {
        level = percent
        apply()
    }

    private fun apply() {
        val e = enhancer ?: return
        runCatching {
            e.setTargetGain(boostGainMb(level))
            e.enabled = level > 100
        }.onFailure { Log.w("replayer.audio", "LoudnessEnhancer failed: $it") }
    }

    fun release() {
        enhancer?.release()
        enhancer = null
        session = 0
    }
}
