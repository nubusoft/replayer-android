// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.content.Context
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import java.util.concurrent.Executors

/**
 * One line ("replayer.opening") for each opening sound, to find out why one wasn't heard: what the device could sound through when it was
 * asked for and when it was over, and when each step came, in ms from asking. It changes nothing of how it plays.
 */
@OptIn(UnstableApi::class)
internal class OpeningLog(private val context: Context, private val sound: Opening) : AnalyticsListener {
    private val from = SystemClock.elapsedRealtime()
    private val steps = mutableListOf<String>()
    /** Written and read by [worker] alone. */
    private var before = "?"

    init { worker.execute { before = outputs() } }

    fun step(what: String) { steps += "$what +${SystemClock.elapsedRealtime() - from}" }

    /** The sound is over, or won't be: [why]. */
    fun close(why: String, playedMs: Long) {
        step(why)
        val said = steps.joinToString(", ")
        worker.execute { Log.i(TAG, "${sound.id} | before: $before | $said, played $playedMs ms | after: ${outputs()}") }
    }

    override fun onIsPlayingChanged(e: AnalyticsListener.EventTime, isPlaying: Boolean) { if (isPlaying) step("playing") }
    override fun onAudioTrackInitialized(e: AnalyticsListener.EventTime, c: AudioSink.AudioTrackConfig) =
        step("track encoding ${c.encoding} ${Integer.bitCount(c.channelConfig)}ch ${c.sampleRate} Hz")
    /** The device says that sound is going out: what is beyond the cable isn't known. */
    override fun onAudioPositionAdvancing(e: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) = step("sounding")
    override fun onAudioUnderrun(e: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) = step("dropout")
    override fun onAudioSinkError(e: AnalyticsListener.EventTime, audioSinkError: Exception) = step("sink error ${audioSinkError.javaClass.simpleName}")
    override fun onPlaybackStateChanged(e: AnalyticsListener.EventTime, state: Int) { if (state == Player.STATE_READY) step("ready") }

    /** Asking takes the system a while: never on the main thread. */
    private fun outputs(): String = runCatching {
        val manager = context.getSystemService(AudioManager::class.java)
        val volume = "volume ${manager.getStreamVolume(AudioManager.STREAM_MUSIC)}/${manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}" +
            if (manager.isStreamMute(AudioManager.STREAM_MUSIC)) " muted" else ""
        // The last one the system sent: nothing is registered without a receiver.
        val plug = ContextCompat.registerReceiver(context, null, IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG), ContextCompat.RECEIVER_EXPORTED)
        val hdmi = plug?.let { "hdmi ${it.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, -1)} ${it.getIntExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, -1)}ch" } ?: "hdmi ?"
        val all = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString(" ", transform = ::named)
        val to = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) "?" else manager.getAudioDevicesForAttributes(MEDIA).joinToString(" ", transform = ::named)
        "$volume, $hdmi, to [$to] of [$all]"
    }.getOrElse { "unknown (${it.javaClass.simpleName})" }

    /** Its kind and the channels it takes; never its name, which may be somebody's. */
    private fun named(d: AudioDeviceInfo): String {
        val kind = when (d.type) {
            AudioDeviceInfo.TYPE_HDMI -> "hdmi"
            AudioDeviceInfo.TYPE_HDMI_ARC -> "arc"
            AudioDeviceInfo.TYPE_HDMI_EARC -> "earc"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth"
            else -> "type ${d.type}"
        }
        val raw = d.encodings.any { it != AudioFormat.ENCODING_PCM_16BIT && it != AudioFormat.ENCODING_PCM_FLOAT }
        return "$kind(${d.channelCounts.joinToString("/").ifEmpty { "any" }}ch${if (raw) " +formats" else ""})"
    }

    private companion object {
        const val TAG = "replayer.opening"
        val MEDIA: android.media.AudioAttributes = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val worker = Executors.newSingleThreadExecutor { Thread(it, TAG).apply { isDaemon = true } }
    }
}
