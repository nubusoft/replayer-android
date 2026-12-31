// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioFocusRequestCompat
import androidx.media3.common.audio.AudioManagerCompat
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.Playback
import kotlin.concurrent.thread

/** What sounds while the logo lights up (ui/Intro.kt). [id]: as it is saved, and the name of its file; the same as Replayer for LG's. */
enum class Opening(val id: String, @StringRes val label: Int) {
    /** Any of them, another draw each time. */
    RANDOM("random", R.string.opening_random),
    SOFT("soft", R.string.opening_soft),
    CINEMA("cinema", R.string.opening_cinema),
    HORIZON("horizon", R.string.opening_horizon),
    HEARTBEAT("heartbeat", R.string.opening_heartbeat),
    NEON("neon", R.string.opening_neon),
    WOOD("wood", R.string.opening_wood),
    TITAN("titan", R.string.opening_titan),
    SILENT("silent", R.string.opening_silent);

    /** The one that sounds this time. */
    fun draw(): Opening = if (this == RANDOM) SOUNDS.random() else this

    companion object {
        val SOUNDS = entries - setOf(RANDOM, SILENT)
        fun of(id: String?): Opening = entries.firstOrNull { it.id == id } ?: SOFT
    }
}

/** A cue, not a fanfare. The surround files are made that soft already. */
private const val VOLUME = 0.2f

/** The files are in 7.1: for an output of 5.1, what is behind joins the sides at -3 dB, as in [stereoMix]. */
@OptIn(UnstableApi::class)
internal fun fiveMix(): ChannelMixingMatrix {
    // From left, right, centre, bass, behind left and right, and side left and right, to the place each has in 5.1 and how much of it.
    val to = listOf(0 to 1f, 1 to 1f, 2 to 1f, 3 to 1f, 4 to 0.7071f, 5 to 0.7071f, 4 to 1f, 5 to 1f)
    return ChannelMixingMatrix(8, 6, to.flatMap { (place, much) -> List(6) { if (it == place) much else 0f } }.toFloatArray())
}

/** Plays the opening sounds, one at a time. It is decoration: whatever fails, the app goes on without it. Main thread. */
@OptIn(UnstableApi::class)
object Chime {
    private var player: ExoPlayer? = null
    private var release: () -> Unit = {}
    private var log: OpeningLog? = null

    /** It sounds, or nothing will. */
    val begun get() = player?.isPlaying != false
    /** Whether any of the last one was played. */
    var sounded = false
        private set
    /** The last one was over before any of it was played. */
    val missed get() = player == null && !sounded

    fun play(context: Context, opening: Opening) {
        prepare(context, opening)
        start()
    }

    /** Stops the one before. */
    fun prepare(context: Context, opening: Opening) {
        stop("replaced")
        sounded = false
        val sound = opening.draw()
        if (sound == Opening.SILENT) return
        runCatching { open(context.applicationContext, sound, surround = true) }.onFailure { stop("failed ${it.javaClass.simpleName}") }
    }

    fun start() {
        val now = player ?: return
        log?.step("start")
        now.play()
    }

    fun stop() = stop("stopped")

    private fun stop(why: String) {
        val played = player?.currentPosition ?: 0
        if (played > 0) sounded = true
        log?.close(why, played)
        log = null
        player?.release()
        player = null
        release()
        release = {}
    }

    /** [surround]: if the output takes it; stereo otherwise (B165). */
    private fun open(context: Context, sound: Opening, surround: Boolean) {
        val says = OpeningLog(context, sound).also { log = it }
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SONIFICATION).build()
        /** Known once it is asked, and nothing is made to sound before that. */
        var channels = 2
        val mix = ChannelMixingAudioProcessor().apply { putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(2, 2)) }
        val sink = DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(mix)).build()
        val now = ExoPlayer.Builder(context, RenderersFactory { handler, _, audio, _, _ -> arrayOf(MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, handler, audio, sink)) }).build()
        player = now
        // Asked for here: the player's own way would end the music of another app, and this only lowers it for a moment.
        val manager = context.getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes)
            // A film or its preview begins: this gives way.
            .setOnAudioFocusChangeListener { if (it < 0) stop("focus lost $it") }.build()
        release = { AudioManagerCompat.abandonAudioFocusRequest(manager, focus) }
        if (AudioManagerCompat.requestAudioFocus(manager, focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return stop("focus refused")
        says.step("focus granted")
        now.addAnalyticsListener(says)
        now.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) stop("ended") }
            override fun onPlayerError(error: PlaybackException) {
                val again = channels > 2 && now.currentPosition == 0L
                val playing = now.playWhenReady
                stop("error ${error.errorCodeName}")
                // The output said it takes surround and then didn't.
                if (again) { open(context, sound, surround = false); if (playing) start() }
            }
        })
        now.setAudioAttributes(attributes, false)
        fun load(takes: Int) {
            if (player !== now) return
            channels = takes
            mix.putChannelMixingMatrix(if (takes == 6) fiveMix() else ChannelMixingMatrix(8, 8, FloatArray(64) { if (it % 9 == 0) 1f else 0f }))
            now.volume = if (takes > 2) 1f else VOLUME
            now.setMediaItem(MediaItem.fromUri("asset:///openings/${sound.id}${if (takes > 2) "-surround" else ""}.mka"))
            now.prepare()
        }
        val answers = Playback.device.sound
        val known = answers.known
        when {
            !surround -> load(2)
            known != null -> load(known.pcmChannels)
            // The first time it takes the system a while: not on this thread.
            else -> thread(name = "replayer.opening") {
                val takes = runCatching { answers.get().pcmChannels }.getOrDefault(2)
                Handler(Looper.getMainLooper()).post { load(takes) }
            }
        }
    }
}
